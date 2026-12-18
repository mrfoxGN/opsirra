package com.opsirra.registry;

import com.opsirra.integration.Observability;
import com.opsirra.integration.Observability.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RegistryHttpTest {
    private final MappingRepository db = mock(MappingRepository.class);
    private final Observability hub = mock(Observability.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new Registry(new RegistryService(db, hub))).build();
    private final UUID metrics = UUID.randomUUID();
    private final UUID logs = UUID.randomUUID();
    private final Selection prom = new Selection("billing", "lab", "app", "env");
    private final Selection loki = new Selection("pay", "test");
    private final String path = "/api/v1/services";

    @Test void bindsExplicitAliases() throws Exception {
        when(hub.inspect(metrics, prom, logs, loki)).thenReturn(Verification.VERIFIED);
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"shop","environment":"test","metricsId":"%s","logsId":"%s",
                 "metricsSelector":{"service":"billing","environment":"lab","serviceLabel":"app","environmentLabel":"env"},
                 "logsSelector":{"service":"pay","environment":"test"}}
                """.formatted(metrics, logs))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.verification").value("VERIFIED"))
                .andExpect(jsonPath("$.metricsSelector.serviceLabel").value("app"));
        verify(db).insert(any());
    }

    @Test void rejectsUnsafeLabelKeys() throws Exception {
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"shop","environment":"test","metricsId":"%s","logsId":"%s",
                 "metricsSelector":{"service":"billing","environment":"lab","serviceLabel":"__name__"}}
                """.formatted(metrics, logs))).andExpect(status().isBadRequest());
        verifyNoInteractions(hub, db);
    }

    @Test void preservesFieldsAndRoutesByProvider() throws Exception {
        UUID id = UUID.randomUUID();
        when(db.get(id)).thenReturn(new Mapping(id, "shop", "test", metrics, logs, prom, loki, Verification.VERIFIED));
        when(hub.metrics(metrics, prom, "up", null, null))
                .thenReturn(List.of(new Sample(Map.of("app","billing"), Instant.EPOCH, "1", metrics, prom)));
        mvc.perform(get(path + "/" + id + "/metrics?metric=up")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].serviceId").value(id.toString()))
                .andExpect(jsonPath("$[0].sourceId").value(metrics.toString()))
                .andExpect(jsonPath("$[0].labels.app").value("billing"))
                .andExpect(jsonPath("$[0].value").value("1"));
        Instant end = Instant.EPOCH.plusSeconds(10);
        when(hub.logs(logs, loki, Instant.EPOCH, end)).thenReturn(List.of());
        mvc.perform(get(path + "/" + id + "/logs").param("start", Instant.EPOCH.toString()).param("end", end.toString()))
                .andExpect(status().isOk()).andExpect(header().string("X-Telemetry-Status", "MISSING_TELEMETRY"))
                .andExpect(content().json("[]"));
        verify(hub).logs(logs, loki, Instant.EPOCH, end);
    }
}
