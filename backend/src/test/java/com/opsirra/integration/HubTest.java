package com.opsirra.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsirra.integration.api.DataSources;
import com.opsirra.integration.application.Hub;
import com.opsirra.integration.domain.Source;
import com.opsirra.integration.infrastructure.ExternalApi;
import com.opsirra.integration.ports.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class HubTest {
    final Sources sources = mock(Sources.class);
    final MetricsPort metrics = mock(MetricsPort.class);
    final Hub hub = new Hub(sources, mock(Destinations.class), metrics, mock(LogsPort.class));

    @Test void failedProbeIsSaved() {
        var source = new Source("test", Source.Type.PROMETHEUS, "http://example", null);
        when(sources.findById(source.getId())).thenReturn(Optional.of(source));
        when(metrics.labels(source)).thenThrow(new UpstreamFailure());
        hub.test(source.getId());
        assertEquals(Source.Status.FAILED, source.getConnectionStatus());
        verify(sources).save(source);
    }

    @Test void rejectsExpressionInjection() {
        var selection = new Observability.Selection("shop", "lab");
        assertThrows(IllegalArgumentException.class, () ->
                hub.metrics(UUID.randomUUID(), selection, "up{} or up", null, null));
        verifyNoInteractions(metrics);
    }

    @Test void bindsSecretsToExactDestination() {
        var api = new ExternalApi("LOKI=https://logs|LAB", new ObjectMapper());
        api.validate(new Source("ok", Source.Type.LOKI, "https://logs", "LAB"));
        for (String address : List.of("https://logs.evil", "https://logs@evil", "http://logs"))
            assertThrows(IllegalArgumentException.class, () ->
                    api.validate(new Source("bad", Source.Type.LOKI, address, "LAB")));
        assertThrows(IllegalArgumentException.class, () ->
                api.validate(new Source("bad", Source.Type.LOKI, "https://logs", "OTHER")));
    }

    @Test void invalidRegistrationIsBadRequest() throws Exception {
        MockMvcBuilders.standaloneSetup(new DataSources(hub)).build()
                .perform(post("/api/v1/data-sources").contentType("application/json")
                        .content("{\"name\":\"invalid name\",\"integrationType\":\"LOKI\",\"endpoint\":\"http://logs\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(sources);
    }
}
