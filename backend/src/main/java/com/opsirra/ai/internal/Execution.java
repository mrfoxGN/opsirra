package com.opsirra.ai.internal;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.cfg.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.opsirra.ai.Agent.*;
import com.opsirra.ai.StructuredModel;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.time.*;
import java.util.Map;
import java.util.concurrent.*;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.web.client.RestClientException;
import static com.opsirra.ai.Agent.Status.*;

final class Execution implements StructuredModel, AutoCloseable {
    interface Chat {
        String call(String instructions, String evidence, Map<String, Object> schema);
    }

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .withCoercionConfig(LogicalType.Textual, c -> {
                for (var shape : new CoercionInputShape[]{CoercionInputShape.Integer,
                        CoercionInputShape.Float, CoercionInputShape.Boolean})
                    c.setCoercion(shape, CoercionAction.Fail);
            }).build();

    private final AiConfiguration.Settings settings;
    private final Chat chat;
    private final ThreadPoolExecutor pool;

    Execution(AiConfiguration.Settings settings, Chat chat) {
        this.settings = settings;
        this.chat = chat;
        pool = new ThreadPoolExecutor(0, chat == null ? 1 : settings.concurrency(),
                30, TimeUnit.SECONDS, new SynchronousQueue<>(),
                Thread.ofPlatform().daemon().name("ai-", 0).factory());
    }

    public <O extends Record> Result<O> generate(Context context, String instructions, String evidence,
                                               Class<O> type, Predicate<O> valid, BooleanSupplier cancelled) {
        return generate(context,instructions,evidence,type,valid,cancelled,null);
    }

    public <O extends Record> Result<O> generate(Context context, String instructions, String evidence,
                                               Class<O> type, Predicate<O> valid, BooleanSupplier cancelled, Profile profile) {
        long start = System.nanoTime();
        if (cancelled.getAsBoolean()) return result(CANCELLED, null, start);
        if (chat == null) return result(settings.enabled() ? MISCONFIGURED : AI_DISABLED, null, start);
        if ((long) instructions.length() + evidence.length() > settings.inputChars())
            return result(INPUT_TOO_LARGE, null, start);
        Instant limit = Instant.now().plusMillis(settings.deadlineMs());
        Instant end = context.deadline().isBefore(limit) ? context.deadline() : limit;
        if (!end.isAfter(Instant.now())) return result(TIMEOUT, null, start);
        Future<Result<O>> task;
        try {
            task = pool.submit(() -> {
                var schema = new BeanOutputConverter<>(type).getJsonSchemaMap();
                if (profile != null) {
                    var specialized = profile.specialize(JSON.valueToTree(schema));
                    schema = JSON.convertValue(specialized, new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {});
                }
                if (!end.isAfter(Instant.now())) return result(TIMEOUT, null, start);
                if (Thread.currentThread().isInterrupted()) return result(CANCELLED, null, start);
                String text = chat.call(instructions, evidence, schema);
                if (text == null) return result(INVALID_OUTPUT, null, start);
                if (text.length() > settings.outputChars()) return result(OUTPUT_TOO_LARGE, null, start);
                try {
                    var tree = JSON.readTree(text);
                    O output = JSON.treeToValue(tree, type);
                    if (output != null && tree.equals(JSON.valueToTree(output)) && valid.test(output))
                        return result(SUCCESS, output, start);
                } catch (IOException | IllegalArgumentException ignored) {
                    // Never log model content or parser diagnostics.
                }
                return result(INVALID_OUTPUT, null, start);
            });
        } catch (RejectedExecutionException e) {
            return result(BUSY, null, start);
        }
        try {
            while (true) {
                if (cancelled.getAsBoolean()) {
                    task.cancel(true);
                    return result(CANCELLED, null, start);
                }
                long left = Duration.between(Instant.now(), end).toNanos();
                if (left <= 0) throw new TimeoutException();
                try {
                    var completed = task.get(Math.min(left, TimeUnit.MILLISECONDS.toNanos(50)), TimeUnit.NANOSECONDS);
                    if (cancelled.getAsBoolean()) return result(CANCELLED, null, start);
                    if (!Instant.now().isBefore(end)) return result(TIMEOUT, null, start);
                    return completed;
                } catch (TimeoutException poll) {
                    // Recheck cancellation without starting another inference.
                }
            }
        } catch (TimeoutException | InterruptedException e) {
            task.cancel(true);
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return result(TIMEOUT, null, start);
        } catch (ExecutionException e) {
            Status status = INTERNAL_ERROR;
            for (Throwable t = e.getCause(); t != null; t = t.getCause()) {
                if (t instanceof LocalChat.Busy) return result(BUSY, null, start);
                if (t instanceof LocalChat.Oversize) return result(OUTPUT_TOO_LARGE, null, start);
                if (t instanceof TimeoutException || t instanceof HttpTimeoutException || t instanceof java.net.SocketTimeoutException)
                    return result(TIMEOUT, null, start);
                if (t instanceof IOException || t instanceof RestClientException) status = UNAVAILABLE;
            }
            return result(status, null, start);
        }
    }

    private <O> Result<O> result(Status status, O value, long start) {
        return new Result<>(status, value, chat == null ? null : settings.model(),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
    }

    public void close() throws Exception {
        pool.shutdownNow();
        if (chat instanceof AutoCloseable resource) resource.close();
    }
}
