package com.opsirra.integration.infrastructure.loki;

import com.fasterxml.jackson.databind.JsonNode;
import com.opsirra.integration.Observability.*;
import com.opsirra.integration.domain.Source;
import com.opsirra.integration.infrastructure.ExternalApi;
import com.opsirra.integration.ports.LogsPort;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Component;
import static com.opsirra.integration.infrastructure.ExternalApi.*;

@Component
public class Loki implements LogsPort {
    private final ExternalApi api;

    public Loki(ExternalApi api) { this.api = api; }

    public List<String> labels(Source source) {
        return api.labels(source, "/loki/api/v1/labels");
    }

    public boolean matchesStream(Source source, Selection selection, Instant start, Instant end) {
        // Only stream labels are read here. Log lines always require both matchers.
        String matcher = "{" + selection.serviceLabel() + "=\"" + selection.service() + "\"}";
        var streams = api.get(source, "/loki/api/v1/series", Map.of("match[]", matcher,
                "start", start.toString(), "end", end.toString()));
        require(streams.isArray());
        boolean exact = false;
        boolean conflicting = false;
        for (var labels : streams) {
            require(selection.service().equals(text(labels.path(selection.serviceLabel()))));
            var environment = labels.path(selection.environmentLabel());
            if (environment.isMissingNode()) continue;
            if (selection.environment().equals(text(environment))) exact = true;
            else conflicting = true;
        }
        if (!exact && conflicting) throw new IllegalArgumentException("Conflicting stream environment");
        return exact;
    }

    public List<Entry> search(Source source, Selection selection, Instant start, Instant end) {
        var data = api.get(source, "/loki/api/v1/query_range", Map.of("query", "{" + selection.selector() + "}",
                "start", start.toString(), "end", end.toString(), "limit", "100"));
        return parse(data, source.getId(), selection, start, end);
    }

    static List<Entry> parse(JsonNode data, UUID sourceId, Selection selection, Instant start, Instant end) {
        require("streams".equals(text(data.path("resultType"))) && data.path("result").isArray());
        List<Entry> entries = new ArrayList<>();
        for (var stream : data.path("result")) {
            require(selection.service().equals(text(stream.path("stream").path(selection.serviceLabel())))
                    && selection.environment().equals(text(stream.path("stream").path(selection.environmentLabel())))
                    && stream.path("values").isArray());
            for (var pair : stream.path("values")) {
                require(pair.isArray() && entries.size() < 100);
                String nanos = text(pair.path(0));
                require(nanos.matches("[0-9]{1,19}"));
                try {
                    Instant time = Instant.ofEpochSecond(0, Long.parseLong(nanos));
                    require(!time.isBefore(start) && time.isBefore(end));
                    entries.add(new Entry(time, text(pair.path(1)), sourceId, selection));
                } catch (NumberFormatException invalid) {
                    throw new com.opsirra.integration.ports.UpstreamFailure();
                }
            }
        }
        entries.sort(Comparator.comparing(Entry::time).reversed());
        return entries;
    }
}
