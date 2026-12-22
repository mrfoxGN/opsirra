package com.opsirra.database.internal;

import com.opsirra.database.*;
import com.opsirra.registry.RegistryService;
import com.opsirra.shared.Identifier;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import static com.opsirra.database.DatabaseDiagnostics.Status.*;
import static com.opsirra.database.internal.DiagnosticsPort.*;

@Service
final class DatabaseHub implements DatabaseCatalog, DatabaseDiagnostics {
    private final boolean enabled;
    private final Targets targets;
    private final RegistryService services;
    private final DatabaseProviderRegistry providers;
    private final DatabaseExecution execution;

    DatabaseHub(@Value("${opsirra.database.enabled:false}") boolean enabled, Targets targets,
                RegistryService services, DatabaseProviderRegistry providers, DatabaseExecution execution) {
        this.enabled = enabled;
        this.targets = targets;
        this.services = services;
        this.providers = providers;
        this.execution = execution;
    }

    public List<Descriptor> providers() { return providers.descriptors(); }

    public Target register(Registration r) {
        var port = providers.find(r.provider());
        if (port == null || !r.name().matches(Identifier.VALID) || !r.environment().matches(Identifier.VALID)
                || !r.profileRef().matches("[a-z][a-z0-9-]{0,63}") || !port.approves(r.profileRef(), r.environment()))
            throw new IllegalArgumentException("Unapproved database profile");
        return targets.insert(r);
    }

    public Target enabled(UUID id, boolean active) { return targets.enabled(id, active); }

    public void bind(UUID service, UUID id, Relationship relationship, boolean active) {
        var environment = services.get(service).environment();
        if (!targets.lookup(id, null).orElseThrow().target().environment().equals(environment))
            throw new IllegalArgumentException("Environment mismatch");
        targets.bind(service, environment, id, relationship, active);
    }

    public List<Binding> forService(UUID service) { return targets.list(service); }

    public boolean eligible(UUID serviceId, String environment) {
        if (!enabled) return false;
        for (var binding : targets.list(serviceId)) {
            var target = binding.target();
            if (!binding.enabled() || !target.enabled() || !environment.equals(target.environment())) continue;
            var entry = targets.lookup(target.id(), serviceId).orElse(null);
            if (entry == null || !target.equals(entry.target())) continue;
            var port = providers.find(target.provider());
            if (port != null && port.approves(entry.profile(), environment)) return true;
        }
        return false;
    }

    public Result testConnection(UUID id) {
        var call = new DatabaseExecution.Call(UUID.randomUUID(), UUID.randomUUID(), null,
                Objects.requireNonNull(id), Instant.now(), System.nanoTime());
        return run(call, Set.of(Capability.CONNECTIVITY), null);
    }

    public Result diagnose(Request r) {
        return run(new DatabaseExecution.Call(r.requestId(), r.correlationId(), r.serviceId(), r.targetId(),
                Instant.now(), System.nanoTime()), r.capabilities(), r.deadline());
    }

    private Result run(DatabaseExecution.Call call, Set<Capability> requested, Instant deadline) {
        return run(call, requested, deadline, null);
    }

    Result probe(DatabaseProbe.Fixture fixture) {
        var call = new DatabaseExecution.Call(UUID.randomUUID(), UUID.randomUUID(), null,
                fixture.id, Instant.now(), System.nanoTime());
        return run(call, DatabaseProbe.CHECKS, null, fixture);
    }

    private Result run(DatabaseExecution.Call call, Set<Capability> requested, Instant deadline,
                       DatabaseProbe.Fixture fixture) {
        if (!enabled) return call.failure(DISABLED, Reason.NONE);
        return execution.run(call, deadline, budget -> {
            // One metadata read, on an independent worker. No Core transaction spans external I/O.
            var entry = targets.lookup(call.target(), call.service()).orElse(null);
            if (entry == null) return call.failure(PERMISSION_DENIED, Reason.UNBOUND);
            var target = entry.target();
            if (!target.enabled()) return call.failure(DISABLED, Reason.NONE);
            if (fixture != null && !fixture.matches(entry))
                return call.failure(INVALID_CONFIGURATION, Reason.PROFILE);
            var port = providers.find(target.provider());
            if (port == null || !port.approves(entry.profile(), target.environment()))
                return call.failure(INVALID_CONFIGURATION, Reason.PROFILE);
            budget.check();
            return collect(call, entry, port, EnumSet.copyOf(requested), budget);
        });
    }

    private Result collect(DatabaseExecution.Call call, Targets.Entry entry, DiagnosticsPort port,
                           Set<Capability> requested, Budget budget) {
        var target = entry.target();
        var supported = EnumSet.copyOf(requested);
        supported.retainAll(port.descriptor().capabilities());
        var readings = new EnumMap<Capability, Reading>(Capability.class);
        if (!supported.isEmpty()) {
            try {
                for (var row : port.collect(entry.profile(), Set.copyOf(supported), budget)) {
                    if (!supported.contains(row.capability()) || readings.put(row.capability(), row) != null)
                        return call.failure(INVALID_RESPONSE, Reason.ADAPTER);
                }
            } catch (Failure e) {
                for (var c : supported) readings.put(c, Reading.failure(c, e.status, e.reason));
            }
        }
        var results = new ArrayList<Finding>();
        int total = 0;
        for (var c : requested) {
            var row = supported.contains(c) ? readings.get(c) : Reading.failure(c, UNSUPPORTED, Reason.ADAPTER);
            if (row == null) return call.failure(INVALID_RESPONSE, Reason.ADAPTER);
            total += row.facts().size();
            if (row.facts().size() > 25 || total > 100)
                return call.failure(RESULT_TOO_LARGE, Reason.LIMIT);
            var evidence = row.facts().stream().map(f -> new Evidence(new Provenance(UUID.randomUUID(),
                    call.id(), target.id(), target.provider(), target.revision(), c, f.operation(),
                    f.scope(), row.at(), f.sourceTimestamp(), f.resetAt(), "1"), f.value())).toList();
            results.add(new Finding(new Assessment(c, row.status(), row.reason(), row.at()), evidence));
        }
        // Mixed failures retain their per-capability reasons. Prefer an actionable failure over unsupported.
        var issue = results.stream().map(Finding::assessment).filter(a -> a.status() != SUCCESS)
                .min(Comparator.comparing(a -> a.status() == UNSUPPORTED)).orElse(null);
        var status = issue == null ? SUCCESS : total > 0 ? PARTIAL : issue.status();
        return call.result(target.provider(), status, issue == null ? Reason.NONE : issue.reason(), results);
    }
}
