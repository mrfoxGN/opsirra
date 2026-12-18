package com.opsirra.integration.application;

import com.opsirra.integration.Observability;
import com.opsirra.integration.domain.Source;
import com.opsirra.integration.ports.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static com.opsirra.integration.domain.Source.Type.*;

@Service
public class Hub implements Observability {
    private final Sources sources;
    private final Destinations destinations;
    private final MetricsPort metrics;
    private final LogsPort logs;

    public Hub(Sources sources, Destinations destinations, MetricsPort metrics, LogsPort logs) {
        this.sources = sources;
        this.destinations = destinations;
        this.metrics = metrics;
        this.logs = logs;
    }

    public Source add(Source source) {
        destinations.validate(source);
        return sources.save(source);
    }

    public List<Source> list() { return sources.findAll(); }

    public Source get(UUID id) { return sources.findById(id).orElseThrow(); }

    private Source requireType(UUID id, Source.Type type) {
        Source source = get(id);
        if (source.getIntegrationType() != type) throw new IllegalArgumentException();
        return source;
    }

    public record Probe(Source source, UpstreamFailure.Reason error) {}

    public Probe test(UUID id) {
        UpstreamFailure.Reason error = null;
        Source source = get(id);
        try {
            labels(source);
            source.record(Source.Status.CONNECTED);
        } catch (UpstreamFailure failure) {
            error = failure.reason();
            source.record(Source.Status.FAILED);
        }
        return new Probe(sources.save(source), error);
    }

    public List<String> labels(Source source) {
        return source.getIntegrationType() == PROMETHEUS ? metrics.labels(source) : logs.labels(source);
    }

    public List<Candidate> targets(UUID id) {
        return metrics.targets(requireType(id, PROMETHEUS));
    }

    public List<Sample> raw(UUID id, Selection selection, Signal signal, int seconds, Instant end) {
        if (seconds < 30 || seconds > 600) throw new IllegalArgumentException();
        Source source = requireType(id, PROMETHEUS);
        destinations.validate(source);
        return metrics.raw(source, selection, signal, seconds, end);
    }

    public void verifyMapping(UUID metricsId, UUID logsId) {
        requireType(metricsId, PROMETHEUS);
        requireType(logsId, LOKI);
    }

    public Verification inspect(UUID metricsId, Selection metricSelection, UUID logsId, Selection logSelection) {
        Source prometheus = requireType(metricsId, PROMETHEUS);
        Source loki = requireType(logsId, LOKI);
        destinations.validate(prometheus);
        destinations.validate(loki);
        Instant end = Instant.now();
        boolean target = evidence(() -> metrics.matchesTarget(prometheus, metricSelection));
        boolean samples = evidence(() -> !metrics.query(prometheus, metricSelection, "up", null, null).isEmpty());
        Instant start = end.minusSeconds(3600);
        boolean stream = evidence(() -> logs.matchesStream(loki, logSelection, start, end));
        boolean entries = evidence(() -> !logs.search(loki, logSelection, start, end).isEmpty());
        return target && samples && stream && entries ? Verification.VERIFIED : Verification.UNVERIFIED;
    }

    private boolean evidence(java.util.function.BooleanSupplier check) {
        try {
            return check.getAsBoolean();
        } catch (UpstreamFailure failure) {
            return switch (failure.reason()) {
                case MISSING_TELEMETRY, CONNECTION_FAILURE, REQUEST_TIMEOUT, PROVIDER_UNAVAILABLE -> false;
                default -> throw failure;
            };
        }
    }

    private void checkRange(Instant start, Instant end) {
        if (start == null || end == null || !start.isBefore(end)
                || Duration.between(start, end).compareTo(Duration.ofHours(1)) > 0)
            throw new IllegalArgumentException();
    }

    public List<Sample> metrics(UUID id, Selection selection, String metric, Instant start, Instant end) {
        if (!metric.matches("[a-zA-Z_][a-zA-Z0-9_]{0,127}")) throw new IllegalArgumentException();
        if (start != null || end != null) checkRange(start, end);
        return metrics.query(requireType(id, PROMETHEUS), selection, metric, start, end);
    }

    public List<Entry> logs(UUID id, Selection selection, Instant start, Instant end) {
        checkRange(start, end);
        return logs.search(requireType(id, LOKI), selection, start, end);
    }
}
