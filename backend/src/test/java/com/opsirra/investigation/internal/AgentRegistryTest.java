package com.opsirra.investigation.internal;

import com.opsirra.investigation.*;
import com.opsirra.investigation.InvestigationAgent.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.junit.jupiter.api.Assertions.*;

class AgentRegistryTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(AgentRegistry.class);
    private final Capability observe = new Capability("observe");

    private InvestigationAgent agent(String id, Role role) {
        return new InvestigationAgent() {
            public Metadata metadata() { return new Metadata(new Id(id),"1",role,Set.of(observe)); }
            public Execution.Result execute(Execution.Request request, Cancellation cancellation) {
                throw new AssertionError("Discovery must not execute");
            }
        };
    }

    @Test void emptySpringRegistry() {
        context.run(c -> assertTrue(c.getBean(AgentRegistry.class).matching(Role.COLLECTOR,observe).isEmpty()));
    }

    @Test void discoversByRoleAndCapabilityInStableOrder() {
        context.withBean("last",InvestigationAgent.class,()->agent("z",Role.COLLECTOR))
                .withBean("first",InvestigationAgent.class,()->agent("a",Role.COLLECTOR))
                .withBean("reason",InvestigationAgent.class,()->agent("r",Role.REASONER))
                .run(c -> {
                    var registry = c.getBean(AgentRegistry.class);
                    assertEquals(List.of("a","z"),registry.matching(Role.COLLECTOR,observe).stream()
                            .map(e->e.metadata().id().value()).toList());
                    assertEquals("r",registry.matching(Role.REASONER,observe).getFirst().metadata().id().value());
                    assertTrue(registry.matching(Role.COLLECTOR,new Capability("other")).isEmpty());
                });
    }

    @Test void duplicateIdAcrossRolesFailsStartup() {
        context.withBean("one",InvestigationAgent.class,()->agent("same",Role.COLLECTOR))
                .withBean("two",InvestigationAgent.class,()->agent("same",Role.REASONER))
                .run(c -> assertNotNull(c.getStartupFailure()));
    }
}
