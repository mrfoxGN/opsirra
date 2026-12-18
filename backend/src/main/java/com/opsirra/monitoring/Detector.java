package com.opsirra.monitoring;

import com.opsirra.incident.Evidence;
import com.opsirra.integration.Observability;
import com.opsirra.integration.Observability.*;
import com.opsirra.registry.Mapping;
import com.opsirra.monitoring.Rule.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import static com.opsirra.monitoring.Rule.Outcome.*;

@Component
record Detector(Observability hub) {
    Reading read(Config config, Mapping mapping, Instant at) {
        if (!config.enabled()) return new Reading(PAUSED, "DISABLED", null);
        if (mapping == null || mapping.verification() != Verification.VERIFIED)
            return new Reading(PAUSED, "INELIGIBLE", null);
        boolean http = config.type() == Type.HTTP_5XX_RATE;
        List<Sample> samples;
        try {
            samples = hub.raw(mapping.metricsId(), mapping.metricsSelector(),
                    http ? Signal.HTTP : Signal.UP, config.windowSeconds(), at);
        } catch (RuntimeException unavailable) {
            return Reading.unknown("PROVIDER_FAILURE");
        }
        try {
            return classify(config, mapping, at, samples);
        } catch (IllegalArgumentException | ArithmeticException malformed) {
            return Reading.unknown("INVALID_SAMPLE");
        }
    }

    static Reading classify(Config c, Mapping mapping, Instant at, List<Sample> samples) {
        if (samples.isEmpty()) return Reading.unknown("NO_SERIES");
        var series = samples.stream().collect(Collectors.groupingBy(Sample::labels));
        var start = at.minusSeconds(c.windowSeconds());
        boolean http = c.type() == Type.HTTP_5XX_RATE;
        long total = 0, errors = 0;
        int up = 0;
        var targets = new HashSet<List<String>>();
        var coverage = new HashMap<List<String>, List<Instant>>();
        for (var entry : series.entrySet()) {
            var labels = entry.getKey();
            var points = entry.getValue();
            var selector = mapping.metricsSelector();
            String status = labels.getOrDefault("status", "");
            String instance = labels.getOrDefault("instance", "");
            String job = labels.getOrDefault("job", "");
            if (job.isBlank() || instance.isBlank() || http && !status.matches("[1-5][0-9]{2}")
                    || !selector.service().equals(labels.get(selector.serviceLabel()))
                    || !selector.environment().equals(labels.get(selector.environmentLabel()))
                    || !(http ? "http_server_requests_seconds_count" : "up").equals(labels.get("__name__")))
                return Reading.unknown("INVALID_LABELS");
            if (!targets.add(List.of(job, instance)) && !http) return Reading.unknown("DUPLICATE_TARGET");
            if (http) {
                var times = points.stream().map(Sample::time).toList();
                var other = coverage.putIfAbsent(List.of(job, instance), times);
                if (other != null && !other.equals(times)) return Reading.unknown("INCOMPLETE_SERIES");
            }
            Instant previous = null;
            long last = 0;
            for (var point : points) {
                if (!mapping.metricsId().equals(point.sourceId()) || !selector.equals(point.selection()))
                    return Reading.unknown("IDENTITY_MISMATCH");
                Instant time = point.time();
                if (time.isBefore(start) || time.isAfter(at) || previous != null && !time.isAfter(previous))
                    return Reading.unknown("INVALID_TIME");
                if (http && time.isAfter((previous == null ? start : previous).plusSeconds(16)))
                    return Reading.unknown("SPARSE");
                if (point.value().endsWith("Inf")) return Reading.unknown("INVALID_VALUE");
                double value = Double.parseDouble(point.value());
                if (!(value >= 0 && value <= (http ? 9007199254740991L : 1)) || value != Math.rint(value))
                    return Reading.unknown("INVALID_VALUE");
                long count = (long)value;
                if (previous != null && http) {
                    long delta = count >= last ? count-last : count;
                    total = Math.addExact(total, delta);
                    if (status.startsWith("5")) errors = Math.addExact(errors, delta);
                }
                previous = time;
                last = count;
            }
            if (previous.isBefore(at.minusSeconds(16))) return Reading.unknown("STALE");
            if (http && (points.size() < 3 || previous.isBefore(points.getFirst().time().plusSeconds(c.windowSeconds()/2))))
                return Reading.unknown("SPARSE");
            if (!http) up += (int)last;
        }
        Double rate = total == 0 ? null : (double)errors/total;
        var evidence = new Evidence(mapping.metricsId(), start, at, c.windowSeconds(), total, errors,
                rate, c.openingThreshold(), c.recoveryThreshold(), targets.size(), up);
        if (!http) {
            if (up == 0) return new Reading(VIOLATING, "ALL_DOWN", evidence);
            if (up < targets.size()) return new Reading(NEUTRAL, "PARTIAL_LOSS", evidence);
            return new Reading(HEALTHY, "ALL_UP", evidence);
        }
        if (total < c.minimumRequests()) return new Reading(UNKNOWN, "LOW_TRAFFIC", evidence);
        if (rate >= c.openingThreshold()) return new Reading(VIOLATING, "HIGH_RATE", evidence);
        if (rate <= c.recoveryThreshold()) return new Reading(HEALTHY, "LOW_RATE", evidence);
        return new Reading(NEUTRAL, "HYSTERESIS", evidence);
    }
}
