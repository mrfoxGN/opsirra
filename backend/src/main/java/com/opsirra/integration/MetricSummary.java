package com.opsirra.integration;

import com.opsirra.integration.Observability.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

public record MetricSummary(String problem, int targets, int available, long requests, long errors, Double errorRatio, boolean partial) {
    private static MetricSummary invalid(String problem) {
        return new MetricSummary(problem, 0, 0, 0, 0, null, false);
    }

    public static MetricSummary calculate(UUID source, Selection selector, Signal signal, int seconds,
                                          Instant at, List<Sample> samples) {
        if (samples.isEmpty()) return invalid("NO_SERIES");
        var series = samples.stream().collect(Collectors.groupingBy(Sample::labels));
        var start = at.minusSeconds(seconds);
        boolean http = signal == Signal.HTTP;
        long total = 0, errors = 0;
        int up = 0;
        var targets = new HashSet<List<String>>();
        var coverage = new HashMap<List<String>, List<Instant>>();
        boolean partial = false;
        // Longest first so each target has an independent reference scrape timeline.
        for (var entry : series.entrySet().stream()
                .sorted(Comparator.comparingInt(e -> -e.getValue().size())).toList()) {
            var labels = entry.getKey();
            var points = entry.getValue();
            String status = labels.getOrDefault("status", "");
            String instance = labels.getOrDefault("instance", "");
            String job = labels.getOrDefault("job", "");
            if (job.isBlank() || instance.isBlank() || http && !status.matches("[1-5][0-9]{2}")
                    || !selector.service().equals(labels.get(selector.serviceLabel()))
                    || !selector.environment().equals(labels.get(selector.environmentLabel()))
                    || !(http ? "http_server_requests_seconds_count" : "up").equals(labels.get("__name__")))
                return invalid("INVALID_LABELS");
            if (!targets.add(List.of(job, instance)) && !http) return invalid("DUPLICATE_TARGET");
            if (http) {
                var times = points.stream().map(Sample::time).toList();
                var other = coverage.putIfAbsent(List.of(job, instance), times);
                if (other == null) {
                    if (times.getFirst().isAfter(start.plusSeconds(16))) return invalid("SPARSE");
                } else {
                    int offset = other.size() - times.size();
                    if (!other.subList(offset, other.size()).equals(times)) return invalid("INCOMPLETE_SERIES");
                    partial |= offset > 0;
                }
            }
            Instant previous = null;
            long last = 0;
            for (var point : points) {
                if (!source.equals(point.sourceId()) || !selector.equals(point.selection()))
                    return invalid("IDENTITY_MISMATCH");
                Instant time = point.time();
                if (time.isBefore(start) || time.isAfter(at) || previous != null && !time.isAfter(previous))
                    return invalid("INVALID_TIME");
                if (http && previous != null && time.isAfter(previous.plusSeconds(16)))
                    return invalid("SPARSE");
                if (point.value().endsWith("Inf")) return invalid("INVALID_VALUE");
                double value = Double.parseDouble(point.value());
                if (!(value >= 0 && value <= (http ? 9007199254740991L : 1)) || value != Math.rint(value))
                    return invalid("INVALID_VALUE");
                long count = (long)value;
                if (previous != null && http) {
                    long delta = count >= last ? count-last : count;
                    total = Math.addExact(total, delta);
                    if (status.startsWith("5")) errors = Math.addExact(errors, delta);
                }
                previous = time;
                last = count;
            }
            if (previous.isBefore(at.minusSeconds(16))) return invalid("STALE");
            if (http && (points.size() < 3 || previous.isBefore(points.getFirst().time().plusSeconds(seconds/2))))
                return invalid("SPARSE");
            if (!http) up += (int)last;
        }
        Double rate = partial || total == 0 ? null : (double)errors/total;
        return new MetricSummary(null, targets.size(), up, total, errors, rate, partial);
    }
}
