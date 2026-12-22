package com.opsirra.reasoning;

import com.opsirra.investigation.Evidence;
import com.opsirra.investigation.EvidenceSnapshot;
import com.opsirra.reasoning.Reasoning.Cause;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;

/** Direction of a measured symptom for one hypothesis. No inference from absent observations. */
enum EvidenceRelation {
    SUPPORTING, OPPOSING, NEUTRAL;

    // Collectors emit zero counts even for a window with no requests or sampled logs.
    static Optional<BigDecimal> sampleSize(Evidence item, EvidenceSnapshot snapshot) {
        String key = switch (item.key()) {
            case "error_indicators", "connection_indicators", "timeout_indicators" -> "sampled_logs";
            case "http_5xx_count", "error_ratio" -> "request_count";
            case "observed_http_5xx_count" -> "observed_request_count";
            case "available_targets", "availability_ratio" -> "target_count";
            default -> null;
        };
        if (key == null) return Optional.empty();
        return snapshot.items().values().stream()
                .filter(e -> e.key().equals(key) && e.provenance().sourceId().equals(item.provenance().sourceId())
                        && e.provenance().producer().id().equals(item.provenance().producer().id())
                        && e.value() instanceof Evidence.Measurement m && m.unit().equals("count"))
                .map(e -> ((Evidence.Measurement) e.value()).amount()).min(BigDecimal::compareTo);
    }

    static EvidenceRelation classify(Cause cause, Evidence item, EvidenceSnapshot snapshot) {
        if (item == null || !(item.value() instanceof Evidence.Measurement m) || m.amount().signum() < 0
                || sampleSize(item,snapshot).filter(size -> size.signum() <= 0).isPresent())
            return NEUTRAL;
        var key = item.key();
        var value = m.amount();
        boolean positive = value.signum() > 0;
        boolean ratio = Set.of("ratio","RATIO.FRACTION").contains(m.unit()) && value.compareTo(BigDecimal.ONE) <= 0;
        boolean count = Set.of("count","GAUGE.COUNT").contains(m.unit()) && value.stripTrailingZeros().scale() <= 0;
        return switch (cause) {
            case SERVICE_UNAVAILABLE -> {
                if (ratio && key.equals("availability_ratio")) yield direction(value.compareTo(BigDecimal.ONE) < 0);
                // A positive target count alone cannot establish full availability.
                yield count && key.equals("available_targets") && !positive ? SUPPORTING : NEUTRAL;
            }
            case HTTP_ERRORS -> {
                // Observed partial counts can support errors. Zero observed counts cannot oppose them.
                if (count && key.equals("observed_http_5xx_count")) yield positive ? SUPPORTING : NEUTRAL;
                yield (ratio && key.equals("error_ratio") ||
                        count && Set.of("http_5xx_count","error_indicators").contains(key)) ? direction(positive) : NEUTRAL;
            }
            case DATABASE_UNAVAILABLE -> count && Set.of("timeout_indicators","connection_indicators").contains(key)
                    ? direction(positive) : NEUTRAL;
            case CONNECTION_PRESSURE -> ratio && Set.of("connections.utilization","mysql.utilization").contains(key)
                    ? direction(value.compareTo(new BigDecimal("0.8")) >= 0) : NEUTRAL;
            case LOCK_CONTENTION -> count && Set.of("postgresql.locks.waiting_requests",
                    "mysql.innodb_row_lock_current_waits").contains(key) ? direction(positive) : NEUTRAL;
            case SLOW_OPERATIONS -> count && Set.of("transactions.over_30s","timeout_indicators").contains(key)
                    ? direction(positive) : NEUTRAL;
        };
    }

    private static EvidenceRelation direction(boolean supports) {
        return supports ? SUPPORTING : OPPOSING;
    }
}
