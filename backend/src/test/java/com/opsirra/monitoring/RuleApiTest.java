package com.opsirra.monitoring;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RuleApiTest {
    @Test void rejectsBadIdsAndBounds() throws Exception {
        var rules = mock(Rules.class);
        var mvc = MockMvcBuilders.standaloneSetup(new RuleApi(rules)).build();
        mvc.perform(get("/api/v1/monitoring/rules/nope")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/services/"+UUID.randomUUID()+"/monitoring/rules")
                .contentType("application/json").content("""
                {"enabled":true,"type":"HTTP_5XX_RATE","violations":1}
                """)).andExpect(status().isBadRequest());
        verifyNoInteractions(rules);
    }
}
