package com.opsirra.ai;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** One bounded inference. Only trusted Java agents supply instructions and validation. */
public interface StructuredModel {
    default <O extends Record> Agent.Result<O> generate(Agent.Context context, String instructions,
            String evidence, Class<O> type, Predicate<O> valid) {
        return generate(context, instructions, evidence, type, valid, () -> false);
    }

    <O extends Record> Agent.Result<O> generate(Agent.Context context, String instructions,
            String evidence, Class<O> type, Predicate<O> valid, BooleanSupplier cancelled);

    /** Trusted Java code specializes a fresh record schema. No wire schema is accepted from the model. */
    @FunctionalInterface
    interface Profile {
        ObjectNode specialize(ObjectNode base);
    }

    default <O extends Record> Agent.Result<O> generate(Agent.Context context, String instructions,
            String evidence, Class<O> type, Predicate<O> valid, BooleanSupplier cancelled, Profile profile) {
        // Scripted models can ignore generation hints. The same Java validation still applies.
        return generate(context, instructions, evidence, type, valid, cancelled);
    }
}
