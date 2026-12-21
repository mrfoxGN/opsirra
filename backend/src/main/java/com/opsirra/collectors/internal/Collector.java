package com.opsirra.collectors.internal;

import com.opsirra.integration.Observability;
import com.opsirra.integration.Observability.Verification;
import com.opsirra.integration.TelemetryFailure;
import com.opsirra.investigation.*;
import com.opsirra.investigation.Execution.*;
import com.opsirra.registry.Mapping;
import com.opsirra.registry.RegistryService;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

abstract class Collector implements InvestigationAgent {
    private final RegistryService registry;
    final Observability hub;
    private final Metadata metadata;

    Collector(RegistryService registry, Observability hub, String name) {
        this.registry = registry;
        this.hub = hub;
        metadata = new Metadata(new Id(name), "1", Role.COLLECTOR, Set.of(new Capability(name)));
    }

    public Metadata metadata() { return metadata; }

    abstract Failure collect(Run run, Mapping mapping);

    public Result execute(Request request, Cancellation cancellation) {
        var run = new Run(request, cancellation);
        var context = request.context();
        Failure failure = run.stop();
        if (failure == Failure.NONE) {
            try {
                if (!metadata.equals(request.attempt().agent()) || context.windowEnd().isAfter(Instant.now()))
                    return run.finish(Failure.INVALID_INPUT);
                var mapping = registry.get(context.serviceId());
                if (mapping == null || !context.serviceId().equals(mapping.id())
                        || mapping.verification() != Verification.VERIFIED
                        || !context.environment().equals(mapping.environment()))
                    return run.finish(Failure.INVALID_INPUT);
                failure = run.stop();
                if (failure == Failure.NONE) failure = collect(run, mapping);
            } catch (RuntimeException unavailable) {
                failure = sanitize(unavailable);
            }
        }
        return run.finish(failure);
    }

    static Failure sanitize(RuntimeException error) {
        return switch (TelemetryFailure.classify(error)) {
            case DENIED -> Failure.PERMISSION_DENIED;
            case TIMEOUT -> Failure.DEADLINE;
            case INVALID_QUERY -> Failure.INVALID_INPUT;
            case INVALID_RESPONSE -> Failure.INVALID_OUTPUT;
            case UNAVAILABLE -> Failure.UNAVAILABLE;
        };
    }

    static final class Run {
        private final long started = System.nanoTime();
        final Request request;
        private final Cancellation cancellation;
        private final List<Output> outputs = new ArrayList<>();
        private boolean limited;

        Run(Request request, Cancellation cancellation) {
            this.request = request;
            this.cancellation = cancellation;
        }

        Failure stop() {
            if (Thread.currentThread().isInterrupted() || cancellation.requested()) return Failure.CANCELLED;
            if (!Instant.now().isBefore(request.budget().deadline())) return Failure.DEADLINE;
            return outputs.size() >= request.budget().maxOutputs() ? Failure.LIMIT : Failure.NONE;
        }

        Evidence.Provenance provenance(UUID source, String operation) {
            return new Evidence.Provenance(request.attempt(), source, operation,
                    request.context().windowEnd(), Instant.now());
        }

        void count(Evidence.Provenance origin, String key, long value) {
            add(origin, key, new Evidence.Measurement(BigDecimal.valueOf(value), "count"));
        }

        void add(Evidence.Provenance origin, String key, Evidence.Value value) {
            add(new Evidence(UUID.randomUUID(), origin, key, value));
        }

        void add(Evidence evidence) {
            if (outputs.size() < request.budget().maxOutputs())
                outputs.add(evidence);
            else limited = true;
        }

        Result finish(Failure failure) {
            var stop = stop();
            if (failure == Failure.CANCELLED || stop == Failure.CANCELLED || stop == Failure.DEADLINE) {
                outputs.clear();
                if (failure != Failure.CANCELLED) failure = stop;
            } else if (limited) failure = Failure.LIMIT;
            var status = failure == Failure.NONE ? Status.SUCCESS : !outputs.isEmpty() ? Status.PARTIAL
                    : failure == Failure.CANCELLED ? Status.CANCELLED
                    : failure == Failure.DEADLINE ? Status.TIMEOUT : Status.FAILED;
            return new Result(request, status, failure, Duration.ofNanos(System.nanoTime() - started), outputs);
        }
    }
}
