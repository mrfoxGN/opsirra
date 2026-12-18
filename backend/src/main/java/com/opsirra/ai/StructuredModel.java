package com.opsirra.ai;

import java.util.function.Predicate;

/** One bounded inference. Only trusted Java agents supply instructions and validation. */
public interface StructuredModel {
    <O extends Record> Agent.Result<O> generate(Agent.Context context, String instructions,
            String evidence, Class<O> type, Predicate<O> valid);
}
