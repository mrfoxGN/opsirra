package com.opsirra.database.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsirra.database.*;
import com.opsirra.database.DatabaseCatalog.Target;
import com.opsirra.database.DatabaseDiagnostics.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.*;
import static com.opsirra.database.internal.DatabaseProbe.Fixture.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class DatabaseProbeTest {
    @Test void requiresExplicitOptIn() {
        var context = new ApplicationContextRunner().withUserConfiguration(DatabaseProbe.class)
                .withBean(DatabaseHub.class, () -> mock(DatabaseHub.class));
        context.run(c -> assertTrue(c.getBeansOfType(DatabaseProbe.class).isEmpty()));
        context.withPropertyValues("opsirra.database.probe=true")
                .run(c -> assertTrue(c.getBeansOfType(DatabaseProbe.class).isEmpty()));
        context.withPropertyValues("opsirra.database.probe=true","opsirra.database.enabled=true")
                .run(c -> assertEquals(1,c.getBeansOfType(DatabaseProbe.class).size()));
    }

    private Targets.Entry entry(DatabaseProbe.Fixture fixture, String profile, boolean enabled) {
        return new Targets.Entry(new Target(fixture.id,"fixture","lab",new ProviderId(fixture.provider),enabled,2),profile);
    }

    @Test void blocksSubstitutionAndContinuesAfterOutage(CapturedOutput output) {
        var targets = mock(Targets.class);
        when(targets.lookup(POSTGRES.id,null)).thenReturn(Optional.of(entry(POSTGRES,"other",true)),
                Optional.of(entry(POSTGRES,POSTGRES.profile,false)),Optional.of(entry(POSTGRES,POSTGRES.profile,true)));
        when(targets.lookup(MYSQL.id,null)).thenReturn(Optional.of(entry(MYSQL,MYSQL.profile,true)));
        var pg = port(POSTGRES);
        var my = port(MYSQL);
        when(pg.collect(any(),any(),any())).thenThrow(new IllegalStateException("secret-string"));
        when(my.collect(any(),any(),any())).thenReturn(DatabaseProbe.CHECKS.stream().map(c ->
                new DiagnosticsPort.Reading(c,Status.SUCCESS,Reason.NONE,Instant.now(),List.of(
                        new DiagnosticsPort.Fact("test",Scope.INSTANCE,null,null,new State(StateCode.REACHABLE))))).toList());
        try (var execution = new DatabaseExecution(new ObjectMapper().findAndRegisterModules())) {
            var hub = new DatabaseHub(true,targets,null,new DatabaseProviderRegistry(List.of(pg,my)),execution);
            assertEquals(Status.INVALID_CONFIGURATION,hub.probe(POSTGRES).status());
            assertEquals(Status.DISABLED,hub.probe(POSTGRES).status());
            verify(pg,never()).collect(any(),any(),any());
            new DatabaseProbe(hub).run();
            verify(my).collect(eq(MYSQL.profile),eq(DatabaseProbe.CHECKS),any());
            assertTrue(output.getAll().contains("provider=postgresql passed=false status=INTERNAL_ERROR"));
            assertTrue(output.getAll().contains("provider=mysql passed=true status=SUCCESS"));
            assertFalse(output.getAll().contains("secret-string"));
        }
    }

    private DiagnosticsPort port(DatabaseProbe.Fixture fixture) {
        var port = mock(DiagnosticsPort.class);
        when(port.descriptor()).thenReturn(new Descriptor(new ProviderId(fixture.provider),
                Set.of(Category.RELATIONAL),DatabaseProbe.CHECKS));
        when(port.approves(fixture.profile,"lab")).thenReturn(true);
        return port;
    }
}
