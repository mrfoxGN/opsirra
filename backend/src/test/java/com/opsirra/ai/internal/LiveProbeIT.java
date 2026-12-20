package com.opsirra.ai.internal;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.junit.jupiter.api.Assertions.*;
import static com.opsirra.ai.Agent.Status.*;

class LiveProbeIT {
    @Test void syntheticOnly() {
        new ApplicationContextRunner().withUserConfiguration(AiConfiguration.class).run(ctx -> {
            var result = new FoundationProbe(ctx.getBean(Execution.class)).run();
            System.out.printf("Local probe %s in %d ms%n", result.status(), result.elapsedMillis());
            assertEquals(SUCCESS, result.status());
            assertEquals(System.getenv("OPSIRRA_AI_MODEL"), result.model());
            assertEquals(java.util.List.of("demo"), result.value().evidenceIds());
            assertEquals(FoundationProbe.Kind.HEALTHY, result.value().signalType());
        });
    }
}
