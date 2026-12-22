package com.opsirra.ai.internal;

import com.opsirra.ai.Agent;
import com.opsirra.ai.StructuredModel;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Exercises the real converter, parser and deadline with either scripted or explicit benchmark transport. */
public final class InferenceFixture implements StructuredModel, AutoCloseable {
    private final Execution execution;
    public volatile Map<String,Object> schema;
    public volatile String input;
    public volatile String response;
    private final AtomicBoolean parsed = new AtomicBoolean();

    public InferenceFixture() {
        execution = new Execution(settings("fixture:1"),(instructions,data,format) -> {
            input = data;
            schema = format;
            return response;
        });
    }

    public InferenceFixture(String model) {
        if (!model.equals(System.getProperty("benchmark.model"))
                || !java.util.Set.of("qwen2.5:0.5b","qwen2.5:3b","qwen2.5:7b").contains(model))
            throw new IllegalArgumentException("Explicit local benchmark model required");
        execution = new AiConfiguration().execution(settings(model));
    }

    private static AiConfiguration.Settings settings(String model) {
        return new AiConfiguration.Settings(true,"ollama",model,"http://127.0.0.1:11434",1000,30000,
                4096,2048,1,0,"http");
    }

    public boolean parsed() { return parsed.get(); }

    public <T extends Record> Agent.Result<T> generate(Agent.Context context, String instructions, String evidence,
            Class<T> type, Predicate<T> valid, BooleanSupplier cancelled) {
        return generate(context,instructions,evidence,type,valid,cancelled,null);
    }

    public <T extends Record> Agent.Result<T> generate(Agent.Context context, String instructions, String evidence,
            Class<T> type, Predicate<T> valid, BooleanSupplier cancelled, Profile profile) {
        parsed.set(false);
        return execution.generate(context,instructions,evidence,type, value -> {
            parsed.set(true);
            return valid.test(value);
        },cancelled,profile);
    }

    public void close() throws Exception { execution.close(); }
}
