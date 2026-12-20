package com.opsirra.database.internal;

import com.opsirra.database.DatabaseDiagnostics.*;
import java.time.Instant;
import java.util.*;

/** Each implementation owns its typed profiles, credentials, commands and transport. */
public interface DiagnosticsPort {
    Descriptor descriptor();
    boolean approves(String profileRef, String environment);
    List<Reading> collect(String profileRef, Set<Capability> capabilities, Budget budget);

    record Fact(String operation, Scope scope, Instant sourceTimestamp, Instant resetAt, Observation value) {
        public Fact {
            if (!operation.matches("[a-z][a-z0-9_.]{0,63}") || scope == null || value == null)
                throw new IllegalArgumentException("Invalid evidence");
        }
    }
    record Reading(Capability capability, Status status, Reason reason, Instant at, List<Fact> facts) {
        public Reading {
            facts = List.copyOf(facts);
            Objects.requireNonNull(at);
            Objects.requireNonNull(reason);
            Objects.requireNonNull(status);
            if ((status == Status.SUCCESS || status == Status.PARTIAL) == facts.isEmpty())
                throw new IllegalArgumentException("Inconsistent evidence");
        }
        public static Reading failure(Capability c, Status s, Reason r) {
            return new Reading(c, s, r, Instant.now(), List.of());
        }
    }

    final class Failure extends RuntimeException {
        public final Status status;
        public final Reason reason;
        public Failure(Status status, Reason reason) {
            super(status.name(), null, false, false);
            this.status = status;
            this.reason = reason;
        }
    }
}
