package com.opsirra.database;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Deterministic observations. No provider commands, addresses or credentials cross this boundary. */
public interface DatabaseDiagnostics {
    enum Category { RELATIONAL, DOCUMENT, KEY_VALUE, DISTRIBUTED, WIDE_COLUMN, SEARCH_ANALYTICS }
    enum Capability {
        CONNECTIVITY, AVAILABILITY, ACTIVE_CONNECTIONS, CONNECTION_SATURATION, SLOW_OPERATIONS,
        LOCK_CONTENTION, DEADLOCKS, LONG_RUNNING_TRANSACTIONS, RESOURCE_UTILIZATION,
        MEMORY_STATISTICS, STORAGE_STATISTICS, REPLICATION_HEALTH, INDEX_DIAGNOSTICS, ENGINE_METRICS
    }
    enum Status {
        SUCCESS, PARTIAL, UNSUPPORTED, NOT_CONFIGURED, PERMISSION_DENIED, AUTHENTICATION_FAILED,
        UNAVAILABLE, TIMEOUT, BUSY, CANCELLED, INVALID_CONFIGURATION, INVALID_RESPONSE,
        RESULT_TOO_LARGE, DISABLED, INTERNAL_ERROR
    }
    enum Scope { SERVICE, DATABASE, INSTANCE, NODE, CLUSTER }
    enum Kind { GAUGE, COUNTER, DURATION, RATIO }
    enum Unit { COUNT, BYTES, MILLISECONDS, FRACTION }
    enum Reason {
        NONE, UNBOUND, PROFILE, ADAPTER, VERSION, PRIVILEGE, VISIBILITY, EXTENSION,
        INSTRUMENTATION, LIMIT, TLS, LOGIN, CONNECTION, DEADLINE, EXECUTION, NOT_APPLICABLE
    }

    record Descriptor(ProviderId id, Set<Category> categories, Set<Capability> capabilities) {
        public Descriptor {
            Objects.requireNonNull(id);
            categories = Set.copyOf(categories);
            capabilities = Set.copyOf(capabilities);
            if (categories.isEmpty() || !capabilities.contains(Capability.CONNECTIVITY))
                throw new IllegalArgumentException("Incomplete descriptor");
        }
    }

    record Request(UUID requestId, UUID correlationId, UUID serviceId, UUID targetId,
                   Set<Capability> capabilities, Instant deadline) {
        public Request {
            Objects.requireNonNull(requestId);
            Objects.requireNonNull(correlationId);
            Objects.requireNonNull(serviceId);
            Objects.requireNonNull(targetId);
            capabilities = Set.copyOf(capabilities);
            if (capabilities.isEmpty() || capabilities.size() > 8)
                throw new IllegalArgumentException("Expected 1 to 8 capabilities");
        }
    }

    sealed interface Observation permits Measurement, State {}
    record Measurement(String key, BigDecimal value, Kind kind, Unit unit) implements Observation {
        public Measurement {
            if (!key.matches("[a-z][a-z0-9_.]{0,79}") || value.precision() > 38 ||
                    value.scale() < -12 || value.scale() > 12 || kind == null || unit == null)
                throw new IllegalArgumentException("Invalid measurement");
        }
    }
    enum StateCode { REACHABLE, PRIMARY, STANDBY, STREAMING, NOT_STREAMING }
    record State(StateCode value) implements Observation {
        public State { Objects.requireNonNull(value); }
    }
    record Provenance(UUID evidenceId, UUID requestId, UUID targetId, ProviderId provider, long revision,
                      Capability capability, String operationId, Scope scope, Instant collectedAt,
                      Instant sourceTimestamp, Instant statsResetAt, String contractVersion) {}
    record Evidence(Provenance provenance, Observation observation) {}
    record Assessment(Capability capability, Status status, Reason reason, Instant assessedAt) {}
    record Finding(Assessment assessment, List<Evidence> evidence) {
        public Finding { evidence = List.copyOf(evidence); }
    }
    record Result(UUID requestId, UUID correlationId, UUID serviceId, UUID targetId, ProviderId provider,
                  Status status, Reason reason, Instant startedAt, Instant completedAt, Duration elapsed,
                  List<Finding> findings) {
        public Result { findings = List.copyOf(findings); }
    }

    List<Descriptor> providers();
    Result diagnose(Request request);
    /** Live assessment uses the same authorized, capped operation as collection. */
    default List<Assessment> assess(Request request) {
        Result result = diagnose(request);
        if (!result.findings().isEmpty()) return result.findings().stream().map(Finding::assessment).toList();
        return request.capabilities().stream().map(c -> new Assessment(c, result.status(), result.reason(), result.completedAt())).toList();
    }
}
