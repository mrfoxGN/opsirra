package com.opsirra.collectors.internal;

import com.opsirra.integration.Observability;
import com.opsirra.investigation.Evidence;
import com.opsirra.investigation.Execution.Failure;
import com.opsirra.registry.Mapping;
import com.opsirra.registry.RegistryService;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
final class LogsAgent extends Collector {
    private static final Pattern ERROR = Pattern.compile("(?i)\\b(error|fatal|panic)\\b");
    private static final Pattern WARNING = Pattern.compile("(?i)\\bwarn(ing)?\\b");
    private static final Pattern TIMEOUT = Pattern.compile("(?i)\\b(timeout|timed out|deadline exceeded)\\b");
    private static final Pattern CONNECTION = Pattern.compile(
            "(?i)\\b(connection (refused|reset|failed|lost|aborted)|broken pipe|econnrefused|econnreset)\\b");

    LogsAgent(RegistryService registry, Observability hub) {
        super(registry, hub, "logs");
    }

    @Override Failure collect(Run run, Mapping mapping) {
        var context = run.request.context();
        var start = context.windowStart();
        var end = context.windowEnd();
        if (Duration.between(start, end).compareTo(Duration.ofHours(1)) > 0) return Failure.UNSUPPORTED;
        if (mapping.logsId() == null || mapping.logsSelector() == null) return Failure.INVALID_INPUT;
        var entries = hub.logs(mapping.logsId(), mapping.logsSelector(), start, end);
        if (entries == null || entries.size() > 100) return Failure.INVALID_OUTPUT;
        if (entries.isEmpty()) return Failure.UNAVAILABLE;
        int errors = 0, warnings = 0, timeouts = 0, connections = 0;
        for (var entry : entries) {
            var stop = run.stop();
            if (stop != Failure.NONE) return stop;
            if (entry == null || !mapping.logsId().equals(entry.sourceId())
                    || !mapping.logsSelector().equals(entry.selection()) || entry.time() == null
                    || entry.time().isBefore(start) || !entry.time().isBefore(end) || entry.message() == null)
                return Failure.INVALID_OUTPUT;
            var message = entry.message();
            if (ERROR.matcher(message).find()) errors++;
            if (WARNING.matcher(message).find()) warnings++;
            if (TIMEOUT.matcher(message).find()) timeouts++;
            if (CONNECTION.matcher(message).find()) connections++;
        }
        var origin = run.provenance(mapping.logsId(), "logs");
        run.count(origin, "sampled_logs", entries.size());
        if (entries.size() == 100)
            run.add(origin, "log_sample", new Evidence.State("POSSIBLY_TRUNCATED"));
        run.count(origin, "error_indicators", errors);
        run.count(origin, "warning_indicators", warnings);
        run.count(origin, "timeout_indicators", timeouts);
        run.count(origin, "connection_indicators", connections);
        return entries.size() == 100 ? Failure.LIMIT : Failure.NONE;
    }
}
