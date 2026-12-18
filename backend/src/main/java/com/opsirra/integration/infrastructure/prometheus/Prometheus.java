package com.opsirra.integration.infrastructure.prometheus;

import com.fasterxml.jackson.databind.JsonNode;
import com.opsirra.integration.Observability.*;
import com.opsirra.integration.domain.Source;
import com.opsirra.integration.infrastructure.ExternalApi;
import com.opsirra.integration.ports.MetricsPort;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import com.opsirra.integration.ports.UpstreamFailure;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Component;

import static com.opsirra.integration.infrastructure.ExternalApi.*;

@Component
public class Prometheus implements MetricsPort {
    public List<Sample> raw(Source source, Selection selection, Signal signal, int seconds, Instant end) {
        String name = signal == Signal.UP ? "up" : "http_server_requests_seconds_count";
        String expression = name + "{" + selection.selector() + "}[" + seconds + "s]";
        var data = api.get(source, "/api/v1/query", Map.of("query", expression, "time", end.toString()));
        require(data.path("result").size() <= 256);
        for (var series : data.path("result"))
            require(!series.path("values").isEmpty() && series.path("values").size() <= 610);
        var samples = parse(data, source.getId(), selection, name, end.minusSeconds(seconds), end);
        require(samples.size() <= 20000);
        // A missing scrape for one of the selected targets cannot establish service health.
        var expected = new java.util.HashSet<List<String>>();
        for (var target : activeTargets(source)) {
            var labels = target.path("labels");
            require(labels.isObject());
            if (selection.service().equals(labels.path(selection.serviceLabel()).textValue())
                    && selection.environment().equals(labels.path(selection.environmentLabel()).textValue())) {
                require(expected.add(List.of(text(labels.path("job")), text(labels.path("instance")))));
            }
        }
        var observed = new java.util.HashSet<List<String>>();
        for (var sample : samples) {
            var labels = sample.labels();
            require(labels.containsKey("job") && labels.containsKey("instance"));
            observed.add(List.of(labels.get("job"), labels.get("instance")));
        }
        if (!observed.equals(expected)) throw new UpstreamFailure(UpstreamFailure.Reason.MISSING_TELEMETRY);
        return samples;
    }


    private final ExternalApi api;

    public Prometheus(ExternalApi api) {
        this.api = api;
    }

    public List<String> labels(Source source) {
        return api.labels(
                source,
                "/api/v1/label/job/values"
        );
    }

    private JsonNode activeTargets(Source source) {
        JsonNode targets = api.get(source, "/api/v1/targets", Map.of("state", "active"))
                .path("activeTargets");
        require(targets.isArray());
        return targets;
    }

    public boolean matchesTarget(Source source, Selection selection) {
        boolean conflictingEnvironment = false;
        for (JsonNode target : activeTargets(source)) {
            JsonNode labels = target.path("labels");
            require(labels.isObject());
            if (selection.service().equals(labels.path(selection.serviceLabel()).textValue())) {
                JsonNode environment = labels.path(selection.environmentLabel());
                if (selection.environment().equals(environment.textValue())) return true;
                if (environment.isTextual()) conflictingEnvironment = true;
            }
        }
        if (conflictingEnvironment) throw new IllegalArgumentException("Conflicting target environment");
        return false;
    }

    public List<Candidate> targets(Source source) {
        JsonNode targets = activeTargets(source);
        List<Candidate> result = new ArrayList<>();

        for (JsonNode target : targets) {

            JsonNode labels = target.path("labels");

            require(labels.isObject());

            result.add(new Candidate(
                    labels.path("job").asText(null),
                    labels.path("instance").asText(null),
                    labels.path("service").asText(null),
                    labels.path("environment").asText(null),
                    text(target.path("health"))
            ));
        }

        return result;
    }

    public List<Sample> query(
            Source source,
            Selection selection,
            String metric,
            Instant start,
            Instant end
    ) {

        String expression =
                metric + "{" + selection.selector() + "}";

        boolean range = start != null;

        JsonNode data;

        if (range) {

            data = api.get(
                    source,
                    "/api/v1/query_range",
                    Map.of(
                            "query", expression,
                            "start", start.toString(),
                            "end", end.toString(),
                            "step", "15"
                    )
            );

        } else {

            data = api.get(
                    source,
                    "/api/v1/query",
                    Map.of("query", expression)
            );
        }

        var result = parse(data, source.getId(), selection, metric, start, end);
        if (!range) {
            Instant now = Instant.now();
            for (Sample sample : result) {
                require(!sample.time().isAfter(now.plusSeconds(30)));
                if (sample.time().isBefore(now.minusSeconds(300)))
                    throw new UpstreamFailure(UpstreamFailure.Reason.MISSING_TELEMETRY);
            }
        }
        return result;
    }

    static List<Sample> parse(JsonNode data, UUID sourceId, Selection selection,
                              String name, Instant start, Instant end) {
        boolean range = start != null;

        String expectedResultType = range ? "matrix" : "vector";

        require(expectedResultType.equals(
                text(data.path("resultType"))
        ));

        JsonNode results = data.path("result");

        require(results.isArray());

        List<Sample> samples = new ArrayList<>();

        for (JsonNode series : results) {

            Map<String, String> labels = new TreeMap<>();

            JsonNode metric = series.path("metric");

            require(metric.isObject());

            metric.properties().forEach(
                    entry -> labels.put(
                            entry.getKey(),
                            text(entry.getValue())
                    )
            );

            require(name.equals(labels.get("__name__"))
                    && selection.service().equals(labels.get(selection.serviceLabel()))
                    && selection.environment().equals(labels.get(selection.environmentLabel())));

            if (range) {

                JsonNode values = series.path("values");

                require(values.isArray());

                for (JsonNode pair : values) {
                    Sample sample = sample(labels, pair, sourceId, selection);
                    require(!sample.time().isBefore(start.truncatedTo(ChronoUnit.MILLIS))
                            && !sample.time().isAfter(end));
                    samples.add(sample);
                }

            } else {

                JsonNode value = series.path("value");

                samples.add(sample(labels, value, sourceId, selection));
            }
        }

        return samples;
    }

    private static Sample sample(
            Map<String, String> labels,
            JsonNode pair, UUID sourceId, Selection selection
    ) {

        require(
                pair.isArray()
                        && pair.size() == 2
                        && pair.path(0).isNumber()
        );

        double seconds = pair.get(0).doubleValue();

        require(seconds >= 0 && seconds < 253402300800L);

        String value = text(pair.path(1));

        require(
                value.length() <= 64
                        && value.matches(
                                "NaN|[+-]?(Inf|[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]+)?)"
                        )
        );

        return new Sample(
                labels,
                Instant.ofEpochMilli(Math.round(seconds * 1000)),
                value, sourceId, selection
        );
    }
}
