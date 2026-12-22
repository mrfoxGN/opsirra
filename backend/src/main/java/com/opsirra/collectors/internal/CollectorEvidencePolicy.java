package com.opsirra.collectors.internal;

import com.opsirra.database.DatabaseOperations;
import com.opsirra.database.DatabaseOperations.Definition;
import com.opsirra.investigation.Evidence;
import com.opsirra.investigation.EvidencePolicy;
import com.opsirra.investigation.InvestigationAgent.Metadata;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
final class CollectorEvidencePolicy implements EvidencePolicy {
    private final Metadata metrics;
    private final Metadata logs;
    private final Metadata database;
    private final Map<String, Definition> operations;

    CollectorEvidencePolicy(MetricsAgent metrics, LogsAgent logs, DatabaseCollector database,
                            List<DatabaseOperations> providers) {
        this.metrics = metrics.metadata();
        this.logs = logs.metadata();
        this.database = database.metadata();
        var index = new HashMap<String, Definition>();
        for (var provider : providers) {
            var descriptor = provider.descriptor();
            for (var definition : provider.definitions()) {
                var capability = definition.capability();
                if (!DatabaseCollector.CHECKS.contains(capability) || !descriptor.capabilities().contains(capability))
                    continue;
                var base = DatabaseCollector.operationBase(descriptor.id(), capability,
                        definition.scope(), definition.operation());
                if (index.putIfAbsent(base, definition) != null)
                    throw new IllegalArgumentException("Ambiguous database operation");
            }
        }
        operations = Map.copyOf(index);
    }

    public Set<Metadata> producers() { return Set.of(metrics, logs, database); }

    public boolean permits(Evidence evidence) {
        var producer = evidence.provenance().producer().agent();
        var operation = evidence.provenance().operation();
        var key = evidence.key();
        if (producer.equals(metrics)) {
            return switch (operation) {
                case "UP" -> switch (key) {
                    case "target_count", "available_targets" -> measurement(evidence, "count");
                    case "availability_ratio" -> measurement(evidence, "ratio");
                    default -> false;
                };
                case "HTTP" -> switch (key) {
                    case "request_count", "http_5xx_count", "observed_request_count", "observed_http_5xx_count" -> measurement(evidence, "count");
                    case "error_ratio" -> measurement(evidence, "ratio");
                    default -> false;
                };
                default -> false;
            };
        }
        if (producer.equals(logs) && operation.equals("logs")) {
            return switch (key) {
                case "sampled_logs", "error_indicators", "warning_indicators", "timeout_indicators",
                        "connection_indicators" -> measurement(evidence, "count");
                case "log_sample" -> evidence.value().equals(new Evidence.State("POSSIBLY_TRUNCATED"));
                default -> false;
            };
        }
        if (!producer.equals(database)) return false;
        var definition = definition(operation);
        if (definition == null) return false;
        if (evidence.value() instanceof Evidence.State state)
            return key.equals("database.state") && definition.states().stream().anyMatch(s -> s.name().equals(state.code()));
        if (key.equals("database.stats_reset"))
            return definition.statsReset() && measurement(evidence, "epoch_seconds");
        return definition.columns().stream().anyMatch(column -> key.equals(column.key())
                && measurement(evidence, column.kind() + "." + column.unit()));
    }

    private Definition definition(String operation) {
        int split = operation.lastIndexOf(".r");
        if (split < 1) return null;
        var suffix = operation.substring(split + 2);
        try {
            long revision = Long.parseLong(suffix, 36);
            if (revision <= 0 || !Long.toString(revision, 36).equals(suffix)) return null;
        } catch (NumberFormatException invalid) {
            return null;
        }
        // Compact identifiers are accepted only if derived from a registered definition.
        return operations.get(operation.substring(0, split));
    }

    private static boolean measurement(Evidence evidence, String unit) {
        return evidence.value() instanceof Evidence.Measurement m && unit.equals(m.unit());
    }
}
