package com.opsirra.monitoring;

import com.opsirra.incident.Evidence;
import com.opsirra.integration.MetricSummary;
import com.opsirra.integration.Observability;
import com.opsirra.integration.Observability.*;
import com.opsirra.registry.Mapping;
import com.opsirra.monitoring.Rule.*;
import java.time.Instant;
import java.util.List;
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
        boolean http = c.type() == Type.HTTP_5XX_RATE;
        var summary = MetricSummary.calculate(mapping.metricsId(), mapping.metricsSelector(),
                http ? Signal.HTTP : Signal.UP, c.windowSeconds(), at, samples);
        if (summary.problem() != null) return Reading.unknown(summary.problem());
        if (summary.partial()) return Reading.unknown("PARTIAL_COVERAGE");
        var start = at.minusSeconds(c.windowSeconds());
        long total = summary.requests(), errors = summary.errors();
        int up = summary.available();
        Double rate = summary.errorRatio();
        var evidence = new Evidence(mapping.metricsId(), start, at, c.windowSeconds(), total, errors,
                rate, c.openingThreshold(), c.recoveryThreshold(), summary.targets(), up);
        if (!http) {
            if (up == 0) return new Reading(VIOLATING, "ALL_DOWN", evidence);
            if (up < summary.targets()) return new Reading(NEUTRAL, "PARTIAL_LOSS", evidence);
            return new Reading(HEALTHY, "ALL_UP", evidence);
        }
        if (total < c.minimumRequests()) return new Reading(UNKNOWN, "LOW_TRAFFIC", evidence);
        if (rate >= c.openingThreshold()) return new Reading(VIOLATING, "HIGH_RATE", evidence);
        if (rate <= c.recoveryThreshold()) return new Reading(HEALTHY, "LOW_RATE", evidence);
        return new Reading(NEUTRAL, "HYSTERESIS", evidence);
    }
}
