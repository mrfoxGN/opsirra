package com.opsirra.collectors.internal;

import com.opsirra.integration.MetricSummary;
import com.opsirra.integration.Observability;
import com.opsirra.integration.Observability.*;
import com.opsirra.investigation.Evidence;
import com.opsirra.investigation.Execution.Failure;
import com.opsirra.registry.Mapping;
import com.opsirra.registry.RegistryService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
final class MetricsAgent extends Collector {
    MetricsAgent(RegistryService registry, Observability hub) {
        super(registry, hub, "metrics");
    }

    @Override Failure collect(Run run, Mapping mapping) {
        var context = run.request.context();
        var window = Duration.between(context.windowStart(), context.windowEnd());
        if (window.getNano() != 0 || window.getSeconds() < 30 || window.getSeconds() > 600)
            return Failure.UNSUPPORTED;
        if (mapping.metricsId() == null || mapping.metricsSelector() == null) return Failure.INVALID_INPUT;
        int seconds = (int) window.getSeconds();
        var up = read(run, mapping, Signal.UP, seconds);
        var stop = run.stop();
        if (stop != Failure.NONE) return stop;
        var http = read(run, mapping, Signal.HTTP, seconds);
        if (http == Failure.NONE) return up;
        if (up == Failure.NONE || up == Failure.UNAVAILABLE) return http;
        return up;
    }

    private Failure read(Run run, Mapping mapping, Signal signal, int seconds) {
        var end = run.request.context().windowEnd();
        List<Sample> samples;
        try {
            samples = hub.raw(mapping.metricsId(), mapping.metricsSelector(), signal, seconds, end);
        } catch (RuntimeException error) {
            return sanitize(error);
        }
        var stop = run.stop();
        if (stop != Failure.NONE) return stop;
        if (samples == null) return Failure.INVALID_OUTPUT;
        if (samples.isEmpty()) return Failure.UNAVAILABLE;
        MetricSummary summary;
        try {
            summary = MetricSummary.calculate(mapping.metricsId(), mapping.metricsSelector(), signal, seconds, end, samples);
        } catch (IllegalArgumentException | ArithmeticException | NullPointerException malformed) {
            return Failure.INVALID_OUTPUT;
        }
        if (summary.problem() != null) return Failure.INVALID_OUTPUT;
        var origin = run.provenance(mapping.metricsId(), signal.name());
        if (signal == Signal.UP) {
            run.count(origin, "target_count", summary.targets());
            run.count(origin, "available_targets", summary.available());
            run.add(origin, "availability_ratio", ratio(summary.available(), summary.targets()));
        } else {
            String prefix = summary.partial() ? "observed_" : "";
            run.count(origin, prefix + "request_count", summary.requests());
            run.count(origin, prefix + "http_5xx_count", summary.errors());
            if (summary.errorRatio() != null)
                run.add(origin, "error_ratio", ratio(summary.errors(), summary.requests()));
        }
        return Failure.NONE;
    }

    private Evidence.Measurement ratio(long numerator, long denominator) {
        var value = BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator), 12, RoundingMode.HALF_UP);
        return new Evidence.Measurement(value, "ratio");
    }
}
