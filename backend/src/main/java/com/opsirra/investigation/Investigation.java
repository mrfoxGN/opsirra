package com.opsirra.investigation;

import com.opsirra.shared.Identifier;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Shared, immutable scope for sibling executions. */
public record Investigation(Id id, UUID correlationId, UUID incidentId, UUID serviceId,
                            String environment, Instant windowStart, Instant windowEnd, Instant deadline) {
    public record Id(UUID value) {
        public Id { Objects.requireNonNull(value); }
    }

    public Investigation {
        Objects.requireNonNull(id);
        Objects.requireNonNull(correlationId);
        Objects.requireNonNull(incidentId);
        Objects.requireNonNull(serviceId);
        if (environment == null || !environment.matches(Identifier.VALID)
                || !windowStart.isBefore(windowEnd) || deadline.isBefore(windowEnd))
            throw new IllegalArgumentException("Invalid investigation scope");
    }
}
