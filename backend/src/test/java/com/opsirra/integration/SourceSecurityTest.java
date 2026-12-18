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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SourceSecurityTest {
    @Test void probePreservesStatusAndNeverSerializesSecretReference() throws Exception {
        var sources = mock(Sources.class);
        var logs = mock(LogsPort.class);
        var source = new Source("logs", Source.Type.LOKI, "https://logs", "PRIVATE_REF");
        when(sources.findById(source.getId())).thenReturn(Optional.of(source));
        when(sources.save(source)).thenReturn(source);
        when(logs.labels(source)).thenThrow(new UpstreamFailure(UpstreamFailure.Reason.AUTHENTICATION_FAILURE));
        var hub = new Hub(sources, mock(Destinations.class), mock(MetricsPort.class), logs);
        var response = MockMvcBuilders.standaloneSetup(new DataSources(hub)).build()
                .perform(post("/api/v1/data-sources/" + source.getId() + "/test-connection"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connectionStatus").value("FAILED"))
                .andExpect(jsonPath("$.error").value("AUTHENTICATION_FAILURE"))
                .andExpect(jsonPath("$.authenticationReference").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertFalse(response.contains("PRIVATE_REF"));
    }

    @Test void rejectsUnsafeUrlsEvenIfMisconfiguredAndRechecksStoredPolicy() {
        for (var url : List.of("https://user@logs", "https://logs:0", "https://logs:65536",
                "https://logs/path?secret=x", "https://logs#fragment", "https://logs/../secret", "ftp://logs")) {
            var api = new ExternalApi("LOKI=" + url, new ObjectMapper());
            var source = new Source("logs", Source.Type.LOKI, url, null);
            assertThrows(IllegalArgumentException.class, () -> api.validate(source));
        }
        var removed = new Source("logs", Source.Type.LOKI, "https://logs", null);
        var api = new ExternalApi("", new ObjectMapper());
        assertEquals(UpstreamFailure.Reason.DESTINATION_DENIED,
                assertThrows(UpstreamFailure.class, () -> api.labels(removed, "/labels")).reason());
    }
}
