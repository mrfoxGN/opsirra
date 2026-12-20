package com.opsirra.database.internal;

import com.opsirra.database.DatabaseDiagnostics.*;
import com.opsirra.database.ProviderId;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import static com.opsirra.database.DatabaseDiagnostics.Status.*;
import static java.util.concurrent.TimeUnit.*;

@Component
final class DatabaseExecution implements AutoCloseable {
    private final Set<UUID> targets = ConcurrentHashMap.newKeySet();
    private final Semaphore slots = new Semaphore(4);
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("database-deadlines").factory());
    private final ObjectMapper json;

    DatabaseExecution(ObjectMapper json) {
        this.json = json;
        timer.setRemoveOnCancelPolicy(true);
    }

    record Call(UUID id, UUID correlation, UUID service, UUID target, Instant start, long tick) {
        Result result(ProviderId provider, Status status, Reason reason, List<Finding> findings) {
            return new Result(id, correlation, service, target, provider, status, reason,
                    start, Instant.now(), Duration.ofNanos(System.nanoTime() - tick), findings);
        }
        Result failure(Status status, Reason reason) { return result(null, status, reason, List.of()); }
    }

    Result run(Call call, Instant deadline, Function<Budget, Result> work) {
        var maximum = call.start().plusSeconds(30);
        var until = deadline == null ? call.start().plusSeconds(10) :
                (deadline.isBefore(maximum) ? deadline : maximum);
        if (!until.isAfter(call.start())) return call.failure(TIMEOUT, Reason.DEADLINE);
        var budget = new Budget(Duration.between(call.start(), until).toNanos()
                - (System.nanoTime() - call.tick()), timer);
        if (!slots.tryAcquire()) return call.failure(BUSY, Reason.LIMIT);
        if (!targets.add(call.target())) {
            slots.release();
            return call.failure(BUSY, Reason.LIMIT);
        }
        CompletableFuture<Result> completed = new CompletableFuture<>();
        try {
            workers.execute(() -> {
                Result result;
                try (budget) {
                    budget.start();
                    result = work.apply(budget);
                    if (json.writeValueAsBytes(result).length > 65536)
                        result = call.failure(RESULT_TOO_LARGE, Reason.LIMIT);
                    budget.check();
                } catch (DiagnosticsPort.Failure e) {
                    result = call.failure(e.status, e.reason);
                } catch (Exception e) {
                    result = call.failure(INTERNAL_ERROR, Reason.EXECUTION);
                } finally {
                    // Never release in the waiting caller: interruption is not proof of cleanup.
                    release(call.target());
                }
                completed.complete(budget.expired() ? call.failure(TIMEOUT, Reason.DEADLINE) : result);
            });
        } catch (RejectedExecutionException e) {
            release(call.target());
            return call.failure(BUSY, Reason.LIMIT);
        }
        try {
            return completed.get(budget.remaining(), NANOSECONDS);
        } catch (TimeoutException e) {
            budget.cancel();
            return call.failure(TIMEOUT, Reason.DEADLINE);
        } catch (InterruptedException e) {
            budget.cancel();
            Thread.currentThread().interrupt();
            return call.failure(CANCELLED, Reason.EXECUTION);
        } catch (ExecutionException e) {
            return call.failure(INTERNAL_ERROR, Reason.EXECUTION);
        }
    }

    private void release(UUID id) { targets.remove(id); slots.release(); }

    @Override public void close() {
        workers.shutdownNow();
        timer.shutdown();
    }
}
