package com.opsirra.investigation;

import com.opsirra.shared.Identifier;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record Evidence(UUID id, Provenance provenance, String key, Value value) implements Execution.Output {
    public Evidence {
        Objects.requireNonNull(id);
        Objects.requireNonNull(provenance);
        validate(key);
        Objects.requireNonNull(value);
    }

    public record Provenance(Execution.Attempt producer, UUID sourceId, String operation,
                             Instant observedAt, Instant collectedAt) {
        public Provenance {
            Objects.requireNonNull(producer);
            Objects.requireNonNull(sourceId);
            validate(operation);
            if (producer.agent().role() != InvestigationAgent.Role.COLLECTOR || collectedAt.isBefore(observedAt))
                throw new IllegalArgumentException("Invalid observation provenance");
        }
    }

    public sealed interface Value permits Measurement, State {}

    public record Measurement(BigDecimal amount, String unit) implements Value {
        public Measurement {
            Objects.requireNonNull(amount);
            validate(unit);
        }
    }

    public record State(String code) implements Value {
        public State { validate(code); }
    }

    private static void validate(String value) {
        if (value == null || !value.matches(Identifier.VALID))
            throw new IllegalArgumentException("Invalid evidence identifier");
    }
}
