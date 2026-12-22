package com.opsirra.collectors.internal;

import com.opsirra.integration.Observability;
import com.opsirra.integration.Observability.*;
import com.opsirra.investigation.*;
import com.opsirra.investigation.Execution.*;
import com.opsirra.registry.Mapping;
import com.opsirra.registry.RegistryService;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CollectorsTest {
    final RegistryService registry = mock(RegistryService.class);
    final Observability hub = mock(Observability.class);
    final MetricsAgent metrics = new MetricsAgent(registry, hub);
    final LogsAgent logs = new LogsAgent(registry, hub);
    final Instant end = Instant.now().minusSeconds(60);
    final Selection prom = new Selection("checkout", "test", "app", "env");
    final Selection loki = new Selection("shop", "test");
    final UUID service = randomUUID(), source = randomUUID(), streams = randomUUID();

    CollectorsTest() {
        when(registry.get(service)).thenReturn(mapping("test", Verification.VERIFIED));
    }

    Mapping mapping(String environment, Verification verification) {
        return new Mapping(service, "shop", environment, source, streams, prom, loki, verification);
    }

    Request request(InvestigationAgent agent, int seconds, int limit) {
        var context = new Investigation(new Investigation.Id(randomUUID()), randomUUID(), randomUUID(),
                service, "test", end.minusSeconds(seconds), end, end.plusSeconds(3600));
        var metadata = agent.metadata();
        var attempt = new Attempt(randomUUID(), context.id(), metadata, metadata.capabilities().iterator().next());
        return new Request(context, attempt, new Budget(context.deadline(), limit), Map.of());
    }

    Result execute(InvestigationAgent agent) {
        return agent.execute(request(agent, 30, 6), () -> false);
    }

    Sample point(String instance, String status, int age, String value) {
        return new Sample(Map.of("app", "checkout", "env", "test", "instance", instance, "job", "shop",
                "status", status, "__name__", status.isEmpty() ? "up" : "http_server_requests_seconds_count"),
                end.minusSeconds(age), value, source, prom);
    }

    List<Sample> up() {
        return hub.raw(source, prom, Signal.UP, 30, end);
    }

    List<Sample> http() {
        return hub.raw(source, prom, Signal.HTTP, 30, end);
    }

    List<Entry> entries() {
        return hub.logs(streams, loki, end.minusSeconds(30), end);
    }

    Entry entry(String message) {
        return new Entry(end.minusSeconds(1), message, streams, loki);
    }

    Map<String,Double> amounts(Result result, UUID provider) {
        var values = new HashMap<String,Double>();
        for (var output : result.outputs()) {
            var evidence = assertInstanceOf(Evidence.class, output);
            assertEquals(provider, evidence.provenance().sourceId());
            assertEquals(end, evidence.provenance().observedAt());
            if (evidence.value() instanceof Evidence.Measurement measurement)
                values.put(evidence.key(), measurement.amount().doubleValue());
        }
        return values;
    }

    @Test void metricsUseLastAvailabilityAndCounterDeltasAcrossResets() {
        when(up()).thenReturn(List.of(point("a","",1,"1"), point("b","",1,"0")));
        when(http()).thenReturn(List.of(point("a","500",29,"20"), point("a","500",15,"1"),
                point("a","500",1,"2"), point("a","200",29,"0"), point("a","200",15,"5"),
                point("a","200",1,"8")));
        var result = execute(metrics);
        assertEquals(Status.SUCCESS, result.status());
        assertEquals(Map.of("target_count",2d,"available_targets",1d,"availability_ratio",.5,
                "request_count",10d,"http_5xx_count",2d,"error_ratio",.2), amounts(result, source));
    }

    @Test void missingSeriesAndZeroTrafficDoNotProduceRatios() {
        assertEquals(Status.FAILED, execute(metrics).status());
        when(http()).thenReturn(List.of(point("a","200",29,"2"), point("a","200",15,"2"), point("a","200",1,"2")));
        var result = execute(metrics);
        assertEquals(Status.PARTIAL, result.status());
        assertEquals(Map.of("request_count",0d,"http_5xx_count",0d), amounts(result, source));
    }

    @Test void providerFailureRetainsOnlyValidSignal() {
        when(up()).thenReturn(List.of(point("a","",1,"1")));
        when(http()).thenThrow(new RuntimeException("secret"));
        var result = execute(metrics);
        assertEquals(Status.PARTIAL, result.status());
        assertEquals(Failure.UNAVAILABLE, result.failure());
        assertEquals(3, result.outputs().size());
        assertFalse(result.toString().contains("secret"));
    }

    @Test void logsCountEachIndicatorOncePerEntry() {
        when(entries()).thenReturn(List.of(entry("ERROR error connection refused secret"),
                entry("warning: timed out"), entry("connection established warnings errorless")));
        var result = execute(logs);
        assertEquals(Status.SUCCESS, result.status());
        assertEquals(Map.of("sampled_logs",3d,"error_indicators",1d,"warning_indicators",1d,
                "timeout_indicators",1d,"connection_indicators",1d), amounts(result, streams));
        assertFalse(result.toString().contains("secret"));
    }

    @Test void emptyAndCappedLogsAreIncomplete() {
        assertEquals(Status.FAILED, execute(logs).status());
        when(entries()).thenReturn(Collections.nCopies(100, entry("info")));
        var result = execute(logs);
        assertEquals(Status.PARTIAL, result.status());
        assertEquals(Failure.LIMIT, result.failure());
        assertTrue(result.outputs().stream().anyMatch(o -> ((Evidence)o).value()
                .equals(new Evidence.State("POSSIBLY_TRUNCATED"))));
    }

    @Test void rejectsForeignAndOutOfRangeData() {
        for (var bad : List.of(new Entry(end.minusSeconds(1),"x",source,loki),
                new Entry(end.minusSeconds(1),"x",streams,prom), new Entry(end,"x",streams,loki))) {
            when(entries()).thenReturn(List.of(entry("info"), bad));
            assertEquals(Failure.INVALID_OUTPUT, execute(logs).failure());
        }
        when(up()).thenReturn(List.of(new Sample(point("a","",1,"1").labels(), end,"1",streams,prom)));
        assertEquals(Failure.INVALID_OUTPUT, execute(metrics).failure());
    }

    @Test void rejectsIneligibleMappingsBeforeTelemetry() {
        for (var bad : List.of(mapping("prod", Verification.VERIFIED), mapping("test", Verification.UNVERIFIED))) {
            when(registry.get(service)).thenReturn(bad);
            assertEquals(Failure.INVALID_INPUT, execute(metrics).failure());
            assertEquals(Failure.INVALID_INPUT, execute(logs).failure());
        }
        verifyNoInteractions(hub);
    }

    @Test void unsupportedWindowsAndStoppedAttemptsSkipTelemetry() {
        for (int seconds : List.of(29,601))
            assertEquals(Failure.UNSUPPORTED, metrics.execute(request(metrics,seconds,6), () -> false).failure());
        for (var agent : List.of(metrics, logs)) {
            var req = request(agent,30,6);
            assertEquals(Status.CANCELLED, agent.execute(req, () -> true).status());
            var expired = new Request(req.context(), req.attempt(), new Budget(end,6), Map.of());
            assertEquals(Status.TIMEOUT, agent.execute(expired, () -> false).status());
        }
        verifyNoInteractions(hub);
    }

    @Test void cancellationBetweenSignalsAndOutputLimitsPreventFurtherReads() {
        var cancelled = new AtomicBoolean();
        when(up()).thenAnswer(call -> {
            cancelled.set(true);
            return List.of(point("a","",1,"1"));
        });
        assertEquals(Status.CANCELLED, metrics.execute(request(metrics,30,6), cancelled::get).status());
        when(entries()).thenReturn(List.of(entry("info")));
        for (var agent : List.of(metrics, logs)) {
            var result = agent.execute(request(agent,30,1), () -> false);
            assertEquals(Failure.LIMIT, result.failure());
            assertEquals(1, result.outputs().size());
        }
        verify(hub, never()).raw(source, prom, Signal.HTTP, 30, end);
    }

    @Test void lateHttpCounterOnlyReportsObservedDeltas() {
        var samples = new ArrayList<Sample>();
        for (int i = 0; i < 24; i++) {
            for (String status : i < 9 ? List.of("200") : List.of("500","200")) {
                var point = point("a", status, 120 - 5*i, "" + (status.equals("200") ? i : 100+i));
                samples.add(new Sample(point.labels(), point.time().plusMillis(100), point.value(), source, prom));
            }
        }
        when(hub.raw(source,prom,Signal.UP,120,end)).thenReturn(List.of(point("a","",5,"1")));
        when(hub.raw(source,prom,Signal.HTTP,120,end)).thenReturn(samples);
        var result = metrics.execute(request(metrics,120,6), () -> false);
        assertEquals(Status.SUCCESS, result.status());
        assertEquals(Map.of("target_count",1d,"available_targets",1d,"availability_ratio",1d,
                "observed_request_count",37d,"observed_http_5xx_count",14d), amounts(result,source));
        samples.remove(15);
        assertEquals(Failure.INVALID_OUTPUT, metrics.execute(request(metrics,120,6), () -> false).failure());
    }
}
