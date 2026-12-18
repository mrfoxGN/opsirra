package com.opsirra.integration.api;

import com.opsirra.integration.application.Hub;
import com.opsirra.integration.ports.UpstreamFailure;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class IntegrationErrorsTest {
    @Test void exposesOnlySanitizedCodes() throws Exception {
        var hub = mock(Hub.class);
        var mvc = MockMvcBuilders.standaloneSetup(new DataSources(hub))
                .setControllerAdvice(new IntegrationErrors()).build();
        for (var reason : UpstreamFailure.Reason.values()) {
            UUID id = UUID.randomUUID();
            when(hub.targets(id)).thenThrow(new UpstreamFailure(reason));
            int expected = switch (reason) {
                case REQUEST_TIMEOUT -> 504;
                case PROVIDER_UNAVAILABLE -> 503;
                case INVALID_QUERY -> 400;
                case MISSING_TELEMETRY -> 404;
                default -> 502;
            };
            mvc.perform(get("/api/v1/data-sources/" + id + "/targets"))
                    .andExpect(status().is(expected))
                    .andExpect(content().string("{\"code\":\"" + reason.name() + "\"}"));
        }
    }
}
