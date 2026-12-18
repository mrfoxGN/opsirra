package com.opsirra.monitoring;

import com.opsirra.incident.Evidence;
import com.opsirra.incident.Incidents.Severity;
import java.time.Instant;
import java.util.UUID;

record Rule(UUID id, UUID serviceId, Config config, long revision, State state) {
    enum Type { SERVICE_AVAILABILITY, HTTP_5XX_RATE }
    enum Outcome { HEALTHY, VIOLATING, UNKNOWN, PAUSED, NEUTRAL }
    record Config(Type type, Boolean enabled, Severity severity, Integer windowSeconds,
                  Double openingThreshold, Double recoveryThreshold, Integer minimumRequests,
                  Integer violations, Integer recoveries) {
        Config {
            if (type == null || enabled == null) throw new IllegalArgumentException();
            boolean http = type == Type.HTTP_5XX_RATE;
            if (severity == null) severity = http ? Severity.HIGH : Severity.CRITICAL;
            if (windowSeconds == null) windowSeconds = http ? 120 : 30;
            if (openingThreshold == null) openingThreshold = .20;
            if (recoveryThreshold == null) recoveryThreshold = .05;
            if (minimumRequests == null) minimumRequests = 10;
            if (violations == null) violations = 2;
            if (recoveries == null) recoveries = 2;
            if (windowSeconds < 30 || windowSeconds > 600 || minimumRequests < 1 || minimumRequests > 1000000
                    || !(0 <= recoveryThreshold && recoveryThreshold < openingThreshold && openingThreshold <= 1)
                    || violations < 2 || violations > 20 || recoveries < 2 || recoveries > 20
                    || (!http && (openingThreshold != .20 || recoveryThreshold != .05 || minimumRequests != 10)))
                throw new IllegalArgumentException();
        }
    }
    record Reading(Outcome outcome, String reason, Evidence evidence) {
        static Reading unknown(String reason) { return new Reading(Outcome.UNKNOWN, reason, null); }
    }
    record State(Instant evaluatedAt, Reading reading, int failing, int healthy) {
        static State paused(String reason) {
            return new State(null, new Reading(Outcome.PAUSED, reason, null), 0, 0);
        }
        State next(Instant at, Reading result, int period) {
            boolean continuous = evaluatedAt != null && !at.isAfter(evaluatedAt.plusSeconds(2L * period));
            return new State(at, result,
                    result.outcome == Outcome.VIOLATING ? (continuous ? Math.min(20, failing+1) : 1) : 0,
                    result.outcome == Outcome.HEALTHY ? (continuous ? Math.min(20, healthy+1) : 1) : 0);
        }
    }
}
