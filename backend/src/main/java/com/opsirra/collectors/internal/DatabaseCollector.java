package com.opsirra.collectors.internal;

import com.opsirra.database.DatabaseCatalog;
import com.opsirra.database.DatabaseCatalog.Target;
import com.opsirra.database.DatabaseDiagnostics;
import com.opsirra.database.DatabaseDiagnostics.Status;
import com.opsirra.database.ProviderId;
import com.opsirra.integration.Observability.Verification;
import com.opsirra.investigation.Evidence;
import com.opsirra.investigation.Execution;
import com.opsirra.investigation.Execution.Failure;
import com.opsirra.investigation.Investigation;
import com.opsirra.investigation.InvestigationAgent;
import com.opsirra.registry.RegistryService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
final class DatabaseCollector implements InvestigationAgent {
    private static final Metadata METADATA = new Metadata(new Id("database"), "1", Role.COLLECTOR,
            Set.of(new Capability("database")));
    static final Set<DatabaseDiagnostics.Capability> CHECKS = Set.of(
            DatabaseDiagnostics.Capability.CONNECTIVITY, DatabaseDiagnostics.Capability.AVAILABILITY,
            DatabaseDiagnostics.Capability.ACTIVE_CONNECTIONS, DatabaseDiagnostics.Capability.CONNECTION_SATURATION,
            DatabaseDiagnostics.Capability.SLOW_OPERATIONS, DatabaseDiagnostics.Capability.LOCK_CONTENTION,
            DatabaseDiagnostics.Capability.DEADLOCKS, DatabaseDiagnostics.Capability.LONG_RUNNING_TRANSACTIONS);

    private final RegistryService registry;
    private final DatabaseCatalog catalog;
    private final DatabaseDiagnostics diagnostics;

    DatabaseCollector(RegistryService registry, DatabaseCatalog catalog, DatabaseDiagnostics diagnostics) {
        this.registry = registry;
        this.catalog = catalog;
        this.diagnostics = diagnostics;
    }

    public Metadata metadata() { return METADATA; }

    private boolean authorized(Investigation context) {
        var service = registry.get(context.serviceId());
        return service != null && context.serviceId().equals(service.id())
                && context.environment().equals(service.environment())
                && service.verification() == Verification.VERIFIED;
    }

    @Override public boolean eligible(Investigation context) {
        try {
            return authorized(context) && catalog.eligible(context.serviceId(), context.environment());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public Execution.Result execute(Execution.Request request, Cancellation cancellation) {
        var run = new Collector.Run(request, cancellation);
        var failure = run.stop();
        if (failure != Failure.NONE) return run.finish(failure);
        if (!METADATA.equals(request.attempt().agent())) return run.finish(Failure.INVALID_INPUT);
        try {
            failure = collect(run);
        } catch (SecurityException denied) {
            failure = Failure.PERMISSION_DENIED;
        } catch (RuntimeException unavailable) {
            failure = Failure.UNAVAILABLE;
        }
        return run.finish(failure);
    }

    private Failure collect(Collector.Run run) {
        var context = run.request.context();
        if (!authorized(context)) return Failure.PERMISSION_DENIED;
        var stop = run.stop();
        if (stop != Failure.NONE) return stop;
        var bindings = catalog.forService(context.serviceId()).stream()
                .sorted(Comparator.comparing(binding -> binding.target().id()))
                .toList();
        if (bindings.isEmpty()) return Failure.UNAVAILABLE;
        stop = run.stop();
        if (stop != Failure.NONE) return stop;
        var providers = diagnostics.providers();
        var seen = new HashSet<UUID>();
        var ids = new HashSet<>(run.request.inputs().keySet());
        var failure = Failure.NONE;
        boolean timedOut = false;
        int calls = 0;
        for (var binding : bindings) {
            var target = binding.target();
            if (!binding.enabled() || !target.enabled()) continue;
            if (!context.environment().equals(target.environment())) {
                failure = Failure.PERMISSION_DENIED;
                continue;
            }
            if (!seen.add(target.id())) continue;
            var descriptor = providers.stream().filter(d -> d.id().equals(target.provider())).findFirst();
            if (descriptor.isEmpty()) {
                failure = Failure.UNSUPPORTED;
                continue;
            }
            stop = run.stop();
            if (stop != Failure.NONE) return stop;
            if (calls == 3) return Failure.LIMIT;
            var checks = EnumSet.copyOf(CHECKS);
            checks.retainAll(descriptor.get().capabilities());
            var query = new DatabaseDiagnostics.Request(UUID.randomUUID(), context.correlationId(),
                    context.serviceId(), target.id(), checks, run.request.budget().deadline());
            calls++;
            DatabaseDiagnostics.Result result;
            try {
                result = diagnostics.diagnose(query);
            } catch (SecurityException denied) {
                failure = Failure.PERMISSION_DENIED;
                continue;
            } catch (RuntimeException unavailable) {
                failure = Failure.UNAVAILABLE;
                continue;
            }
            stop = run.stop();
            if (stop != Failure.NONE) return stop;
            Failure issue;
            try {
                issue = accept(run, target, query, result, ids);
            } catch (IllegalArgumentException | NullPointerException invalid) {
                issue = Failure.INVALID_OUTPUT;
            }
            if (issue == Failure.CANCELLED || issue == Failure.LIMIT) return issue;
            if (issue == Failure.DEADLINE) timedOut = true;
            else if (issue != Failure.NONE) failure = issue;
        }
        // A provider timeout can coexist with useful results from another target.
        // Run.finish separately fences expiry of the attempt itself.
        if (timedOut) return Failure.DEADLINE;
        return calls == 0 && failure == Failure.NONE ? Failure.UNAVAILABLE : failure;
    }

    private Failure accept(Collector.Run run, Target target, DatabaseDiagnostics.Request query,
                           DatabaseDiagnostics.Result result, Set<UUID> ids) {
        if (result == null || !query.requestId().equals(result.requestId())
                || !query.serviceId().equals(result.serviceId()) || !query.targetId().equals(result.targetId())
                || !query.correlationId().equals(result.correlationId())
                || result.provider() != null && !target.provider().equals(result.provider()))
            return Failure.INVALID_OUTPUT;
        if (result.status() != Status.SUCCESS && result.status() != Status.PARTIAL)
            return failure(result.status());
        if (!target.provider().equals(result.provider()) || result.findings().isEmpty())
            return Failure.INVALID_OUTPUT;

        var remaining = EnumSet.copyOf(query.capabilities());
        var issue = failure(result.status());
        var observations = new ArrayList<Evidence>();
        var localIds = new HashSet<UUID>();
        for (var finding : result.findings()) {
            var assessment = finding.assessment();
            if (!remaining.remove(assessment.capability())) return Failure.INVALID_OUTPUT;
            if (assessment.status() == Status.CANCELLED) return Failure.CANCELLED;
            if (assessment.status() != Status.SUCCESS && issue != Failure.DEADLINE)
                issue = failure(assessment.status());
            if (assessment.status() != Status.SUCCESS && assessment.status() != Status.PARTIAL) continue;
            if (finding.evidence().isEmpty()) return Failure.INVALID_OUTPUT;
            for (var fact : finding.evidence()) {
                var stop = run.stop();
                if (stop != Failure.NONE) return stop;
                var p = fact.provenance();
                if (p == null || !query.requestId().equals(p.requestId()) || !target.id().equals(p.targetId())
                        || !target.provider().equals(p.provider()) || p.revision() != target.revision()
                        || p.capability() != assessment.capability() || p.scope() == null
                        || !assessment.assessedAt().equals(p.collectedAt()) || !"1".equals(p.contractVersion())
                        || !p.operationId().matches("[a-z][a-z0-9_.]{0,63}")
                        || p.evidenceId() == null || ids.contains(p.evidenceId()) || !localIds.add(p.evidenceId()))
                    return Failure.INVALID_OUTPUT;
                var observation = convert(run.request.attempt(), fact);
                observations.add(observation);
                if (p.statsResetAt() != null) {
                    var reset = p.statsResetAt();
                    var seconds = BigDecimal.valueOf(reset.getEpochSecond()).add(BigDecimal.valueOf(reset.getNano(), 9));
                    observations.add(new Evidence(UUID.randomUUID(), observation.provenance(), "database.stats_reset",
                            new Evidence.Measurement(seconds, "epoch_seconds")));
                }
            }
        }
        if (!remaining.isEmpty() || observations.isEmpty()) return Failure.INVALID_OUTPUT;
        ids.addAll(localIds);
        for (var observation : observations) {
            var stop = run.stop();
            if (stop != Failure.NONE) return stop;
            run.add(observation);
        }
        return issue;
    }

    private Evidence convert(Execution.Attempt attempt, DatabaseDiagnostics.Evidence fact) {
        var p = fact.provenance();
        var observed = p.sourceTimestamp() == null ? p.collectedAt() : p.sourceTimestamp();
        var origin = new Evidence.Provenance(attempt, p.targetId(), operation(p), observed, p.collectedAt());
        return switch (fact.observation()) {
            case DatabaseDiagnostics.State state -> new Evidence(p.evidenceId(), origin, "database.state",
                    new Evidence.State(state.value().name()));
            case DatabaseDiagnostics.Measurement m -> new Evidence(p.evidenceId(), origin, m.key(),
                    new Evidence.Measurement(m.value(), m.kind() + "." + m.unit()));
        };
    }

    static String operation(DatabaseDiagnostics.Provenance p) {
        if (p.revision() <= 0) throw new IllegalArgumentException("Invalid target revision");
        return operationBase(p.provider(), p.capability(), p.scope(), p.operationId())
                + ".r" + Long.toString(p.revision(), 36);
    }

    static String operationBase(ProviderId provider, DatabaseDiagnostics.Capability capability,
                                DatabaseDiagnostics.Scope scope, String operationId) {
        var base = provider.value() + "." + capability + "." + scope + "." + operationId;
        // Reserve ".r" and 13 base-36 digits even when the current revision is small.
        if (base.length() <= 65) return base;
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(base.getBytes(StandardCharsets.UTF_8));
            return provider.value() + ".h" + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(digest).substring(0, 23);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }

    private Failure failure(Status status) {
        return switch (status) {
            case SUCCESS -> Failure.NONE;
            case PARTIAL, DISABLED, NOT_CONFIGURED, UNAVAILABLE -> Failure.UNAVAILABLE;
            case UNSUPPORTED -> Failure.UNSUPPORTED;
            case PERMISSION_DENIED, AUTHENTICATION_FAILED -> Failure.PERMISSION_DENIED;
            case TIMEOUT -> Failure.DEADLINE;
            case BUSY -> Failure.BUSY;
            case CANCELLED -> Failure.CANCELLED;
            case INVALID_CONFIGURATION -> Failure.INVALID_INPUT;
            case INVALID_RESPONSE -> Failure.INVALID_OUTPUT;
            case RESULT_TOO_LARGE -> Failure.LIMIT;
            case INTERNAL_ERROR -> Failure.INTERNAL_ERROR;
        };
    }
}
