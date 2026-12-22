package com.opsirra.investigation;

import com.opsirra.shared.Identifier;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Future registration key is metadata().id(). No execution or discovery policy lives here. */
public interface InvestigationAgent {
    Metadata metadata();
    default boolean eligible(Investigation context) { return true; }
    Execution.Result execute(Execution.Request request, Cancellation cancellation);

    @FunctionalInterface
    interface Cancellation {
        boolean requested();
    }

    record Id(String value) {
        public Id { validate(value); }
    }

    record Capability(String value) {
        public Capability { validate(value); }
    }

    enum Role { COLLECTOR, REASONER }

    record Metadata(Id id, String version, Role role, Set<Capability> capabilities) {
        public Metadata {
            Objects.requireNonNull(id);
            validate(version);
            Objects.requireNonNull(role);
            capabilities = Collections.unmodifiableSet(new LinkedHashSet<>(capabilities.stream()
                    .sorted(Comparator.comparing(Capability::value)).toList()));
            if (capabilities.isEmpty()) throw new IllegalArgumentException("Missing capabilities");
        }
    }

    private static void validate(String value) {
        if (value == null || !value.matches(Identifier.VALID))
            throw new IllegalArgumentException("Invalid agent identifier");
    }
}
