package com.opsirra.integration.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsirra.integration.Observability.*;
import com.opsirra.integration.application.Hub;
import com.opsirra.integration.domain.Source;
import com.opsirra.integration.infrastructure.loki.Loki;
import com.opsirra.integration.infrastructure.prometheus.Prometheus;
import com.opsirra.integration.ports.*;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static com.opsirra.integration.ports.UpstreamFailure.Reason.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class ProviderContractTest {
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final ExternalApi api = new ExternalApi("PROMETHEUS=http://metrics,LOKI=http://logs",
            new ObjectMapper(), builder.build());
    private final Source metrics = new Source("m", Source.Type.PROMETHEUS, "http://metrics", null);
    private final Source logs = new Source("l", Source.Type.LOKI, "http://logs", null);
    private final Sources sources = mock(Sources.class);
    private final Hub hub = new Hub(sources, api, new Prometheus(api), new Loki(api));
    private final Selection prom = new Selection("pay", "test", "app", "env");
    private final Selection loki = new Selection("billing", "qa", "component", "stage");

    ProviderContractTest() {
        when(sources.findById(metrics.getId())).thenReturn(Optional.of(metrics));
        when(sources.findById(logs.getId())).thenReturn(Optional.of(logs));
    }

    private void reply(String host, String path, String selector, String data) {
        server.expect(request -> {
            assertEquals(host, request.getURI().getHost());
            assertEquals(path, request.getURI().getPath());
            assertTrue(request.getURI().getQuery().contains(selector));
        }).andRespond(withSuccess("{\"status\":\"success\",\"data\":" + data + "}", MediaType.APPLICATION_JSON));
    }

    private void target(String env) {
        reply("metrics", "/api/v1/targets", "state=active",
                """
                {"activeTargets":[{"labels":{"app":"pay","env":"%s"},"health":"up"}]}
                """.formatted(env));
    }

    private void sample(String name) {
        reply("metrics", "/api/v1/query", "up{" + prom.selector() + "}",
                """
                {"resultType":"vector","result":[{"metric":{"__name__":"up","app":"%s","env":"test"},
                  "value":[%d,"1"]}]}
                """.formatted(name, Instant.now().getEpochSecond()));
    }

    private void metadata(String stage) {
        reply("logs", "/loki/api/v1/series", "match[]={component=\"billing\"}",
                """
                [{"component":"billing","stage":"%s"}]
                """.formatted(stage));
    }

    private void stream(String stage) {
        metadata("qa");
        reply("logs", "/loki/api/v1/query_range", "{" + loki.selector() + "}",
                """
                {"resultType":"streams","result":[{"stream":{"component":"billing","stage":"%s"},
                  "values":[["%d","ok"]]}]}
                """.formatted(stage, (System.currentTimeMillis() - 1000) * 1000000));
    }

    private Verification inspect() {
        return hub.inspect(metrics.getId(), prom, logs.getId(), loki);
    }

    @Test void verifiesIndependentSelectors() {
        target("test");
        sample("pay");
        stream("qa");
        assertEquals(Verification.VERIFIED, inspect());
        server.verify();
    }

    @Test void rejectsContradictoryMetadataBeforeReadingTelemetry() {
        target("production");
        assertThrows(IllegalArgumentException.class, this::inspect);
        server.verify();
    }

    @Test void rejectsOtherMetricsService() {
        target("test");
        sample("other");
        assertEquals(INVALID_EXTERNAL_RESPONSE, assertThrows(UpstreamFailure.class, this::inspect).reason());
        server.verify();
    }

    @Test void rejectsOtherLogEnvironment() {
        target("test");
        sample("pay");
        stream("prod");
        assertEquals(INVALID_EXTERNAL_RESPONSE, assertThrows(UpstreamFailure.class, this::inspect).reason());
        server.verify();
    }

    @Test void rejectsContradictoryStreamMetadata() {
        target("test");
        sample("pay");
        metadata("production");
        assertThrows(IllegalArgumentException.class, this::inspect);
        server.verify();
    }

    @Test void quietLogsAreUnverified() {
        target("test");
        sample("pay");
        metadata("qa");
        reply("logs", "/loki/api/v1/query_range", loki.selector(), "{\"resultType\":\"streams\",\"result\":[]}");
        assertEquals(Verification.UNVERIFIED, inspect());
        server.verify();
    }

    @Test void routesIndependentProvidersOfTheSameType() {
        var alternate = new Source("second", Source.Type.PROMETHEUS, "http://secondary", null);
        when(sources.findById(alternate.getId())).thenReturn(Optional.of(alternate));
        var transport = new ExternalApi("PROMETHEUS=http://metrics,PROMETHEUS=http://secondary",
                new ObjectMapper(), builder.build());
        var router = new Hub(sources, transport, new Prometheus(transport), new Loki(transport));
        reply("secondary", "/api/v1/targets", "state=active", "{\"activeTargets\":[]}");
        reply("metrics", "/api/v1/targets", "state=active", "{\"activeTargets\":[]}");
        assertTrue(router.targets(alternate.getId()).isEmpty());
        assertTrue(router.targets(metrics.getId()).isEmpty());
        server.verify();
    }

    @Test void staleEvaluationIsNotCurrentEvidence() {
        reply("metrics", "/api/v1/query", prom.selector(),
                """
                {"resultType":"vector","result":[{"metric":{"__name__":"up","app":"pay","env":"test"},
                  "value":[1,"1"]}]}
                """);
        assertEquals(MISSING_TELEMETRY, assertThrows(UpstreamFailure.class,
                () -> hub.metrics(metrics.getId(), prom, "up", null, null)).reason());
        server.verify();
    }

    @Test void intermittentOutageDoesNotCertifyMapping() {
        server.expect(request -> {}).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        sample("pay");
        stream("qa");
        assertEquals(Verification.UNVERIFIED, inspect());
        server.verify();
    }

    @Test void distinguishesProviderFailuresWithoutLeakingContent() {
        for (int code : new int[]{401, 503, 504, 422})
            server.expect(request -> {}).andRespond(withStatus(HttpStatus.valueOf(code)).body("private"));
        server.expect(request -> {}).andRespond(withException(new ConnectException("private")));
        server.expect(request -> {}).andRespond(withException(new HttpTimeoutException("private")));
        server.expect(request -> {}).andRespond(withSuccess("private", MediaType.APPLICATION_JSON));
        server.expect(request -> {}).andRespond(withSuccess(new byte[4194305], MediaType.APPLICATION_JSON));
        for (var reason : new UpstreamFailure.Reason[]{AUTHENTICATION_FAILURE, PROVIDER_UNAVAILABLE,
                REQUEST_TIMEOUT, INVALID_QUERY, CONNECTION_FAILURE, REQUEST_TIMEOUT,
                INVALID_EXTERNAL_RESPONSE, INVALID_EXTERNAL_RESPONSE}) {
            var failure = assertThrows(UpstreamFailure.class, () -> hub.labels(metrics));
            assertEquals(reason, failure.reason());
            assertFalse(failure.toString().contains("private"));
        }
        server.verify();
    }

    @Test void rawScrapesUseControlledRangeAndRequireCompleteTargets() {
        var end = Instant.ofEpochSecond(60);
        assertThrows(IllegalArgumentException.class, () -> hub.raw(metrics.getId(),prom,Signal.UP,601,end));
        for (String instance : java.util.List.of("a","b")) {
            reply("metrics", "/api/v1/query", "up{" + prom.selector() + "}[30s]", """
                    {"resultType":"matrix","result":[{"metric":{"__name__":"up","app":"pay","env":"test",
                      "job":"shop","instance":"a"},"values":[[58.123,"0"]]}]}
                    """);
            reply("metrics", "/api/v1/targets", "state=active", """
                    {"activeTargets":[{"labels":{"app":"pay","env":"test","job":"shop","instance":"%s"}}]}
                    """.formatted(instance));
        }
        assertEquals(58123,hub.raw(metrics.getId(),prom,Signal.UP,30,end).getFirst().time().toEpochMilli());
        assertEquals(MISSING_TELEMETRY,assertThrows(UpstreamFailure.class,
                () -> hub.raw(metrics.getId(),prom,Signal.UP,30,end)).reason());
        server.verify();
    }
}
