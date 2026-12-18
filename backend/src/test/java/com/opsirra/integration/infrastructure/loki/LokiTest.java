package com.opsirra.integration.infrastructure.loki;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsirra.integration.Observability.Selection;
import com.opsirra.integration.ports.UpstreamFailure;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class LokiTest {
    @Test void scopesLogsAndPreservesOpaqueText() throws Exception {
        var data = new ObjectMapper().readTree("""
                {"resultType":"streams","result":[{"stream":{"service":"pay","environment":"lab"},
                    "values":[["123","<script>"]]}]}
                """);
        UUID id = UUID.randomUUID();
        var entry = Loki.parse(data, id, new Selection("pay","lab"), Instant.EPOCH, Instant.ofEpochSecond(1)).getFirst();
        assertEquals(id, entry.sourceId());
        assertEquals(123, entry.time().getNano());
        assertEquals("<script>", entry.message());
        for (Selection wrong : java.util.List.of(new Selection("other","lab"), new Selection("pay","prod")))
            assertThrows(UpstreamFailure.class, () -> Loki.parse(data, id, wrong, Instant.EPOCH, Instant.ofEpochSecond(1)));
        assertThrows(UpstreamFailure.class, () -> Loki.parse(data, id, new Selection("pay","lab"),
                Instant.ofEpochSecond(1), Instant.ofEpochSecond(2)));
    }
}
