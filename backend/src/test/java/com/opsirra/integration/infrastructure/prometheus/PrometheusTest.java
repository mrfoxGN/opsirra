package com.opsirra.integration.infrastructure.prometheus;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsirra.integration.Observability.Selection;
import com.opsirra.integration.ports.UpstreamFailure;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PrometheusTest {
    final ObjectMapper json = new ObjectMapper();
    final UUID source = UUID.randomUUID();
    final Selection selection = new Selection("pay", "lab");

    @Test void matrix() throws Exception {
        var data = json.readTree("""
                {"resultType":"matrix","result":[{"metric":{"job":"shop","__name__":"up",
                  "service":"pay","environment":"lab"},"values":[[1,"2"],[2.5,"3"]]}]}
                """);
        var samples = Prometheus.parse(data, source, selection, "up", Instant.EPOCH, Instant.ofEpochSecond(3));
        assertEquals(2500, samples.getLast().time().toEpochMilli());
        assertEquals("shop", samples.getFirst().labels().get("job"));
        assertEquals(source, samples.getFirst().sourceId());
        assertThrows(UpstreamFailure.class, () ->
                Prometheus.parse(data, source, selection, "up", Instant.EPOCH, Instant.ofEpochSecond(2)));
    }

    @Test void vector() throws Exception {
        var data = json.readTree("""
                {"resultType":"vector","result":[{"metric":{"__name__":"up","service":"pay","environment":"lab"},
                  "value":[1,"1"]}]}
                """);
        assertEquals("1", Prometheus.parse(data, source, selection, "up", null, null).getFirst().value());
        assertThrows(UpstreamFailure.class, () -> Prometheus.parse(json.readTree("{}"), source, selection, "up", null, null));
        for (var wrong : java.util.List.of(new Selection("other","lab"), new Selection("pay","prod")))
            assertThrows(UpstreamFailure.class, () -> Prometheus.parse(data, source, wrong, "up", null, null));
        assertThrows(UpstreamFailure.class, () -> Prometheus.parse(data, source, selection, "cpu", null, null));
    }
}
