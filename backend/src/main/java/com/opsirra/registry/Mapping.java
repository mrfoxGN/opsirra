package com.opsirra.registry;

import com.opsirra.integration.Observability.Selection;
import com.opsirra.integration.Observability.Verification;
import java.util.UUID;

record Mapping(UUID id, String name, String environment, UUID metricsId, UUID logsId,
               Selection metricsSelector, Selection logsSelector, Verification verification) {}
