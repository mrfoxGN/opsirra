package com.opsirra.ai;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public interface Agent<I, O extends Record> {
    String id();
    Result<O> execute(Context context, I input);

    // The caller authorizes evidence before constructing this snapshot.
    record Context(UUID correlationId, UUID incidentId, UUID investigationId,
                   Instant deadline, Set<String> evidenceIds) {
        public Context {
            if (correlationId == null || deadline == null || evidenceIds.size() > 16 ||
                    evidenceIds.stream().anyMatch(id -> !id.matches("[A-Za-z0-9_-]{1,64}")))
                throw new IllegalArgumentException("Invalid agent context");
            evidenceIds = Set.copyOf(evidenceIds);
        }
    }

    enum Status {
        SUCCESS, AI_DISABLED, MISCONFIGURED, BUSY, TIMEOUT, UNAVAILABLE,
        INPUT_TOO_LARGE, OUTPUT_TOO_LARGE, INVALID_OUTPUT, INTERNAL_ERROR, CANCELLED, BUDGET_EXHAUSTED
    }

    record Result<O>(Status status, O value, String model, long elapsedMillis) {}
}
