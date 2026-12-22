package com.opsirra.database.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsirra.database.*;
import com.opsirra.database.DatabaseCatalog.Target;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import static com.opsirra.database.DatabaseDiagnostics.*;
import static com.opsirra.database.DatabaseDiagnostics.Status.*;
import static com.opsirra.database.internal.DiagnosticsPort.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DatabaseHubTest {
    final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    final DatabaseExecution execution = new DatabaseExecution(mapper);
    final UUID target = UUID.randomUUID();
    final UUID service = UUID.randomUUID();

    @AfterEach void stop() { execution.close(); }

    @Test void providerDiscoveryAndRequestBounds() {
        var provider = new SyntheticKeyValue();
        assertThrows(IllegalStateException.class, () -> new DatabaseProviderRegistry(List.of(provider, provider)));
        assertThrows(IllegalArgumentException.class, () -> new ProviderId("jdbc:postgresql://bad"));
        assertThrows(IllegalArgumentException.class, () -> request(EnumSet.allOf(Capability.class), null));
        assertThrows(IllegalArgumentException.class, () -> request(Set.of(), null));
        var hub = hub(provider);
        assertEquals(TIMEOUT,hub.diagnose(request(Set.of(Capability.CONNECTIVITY),Instant.EPOCH)).status());
        assertEquals(UNSUPPORTED,hub.assess(request(Set.of(Capability.DEADLOCKS),null)).getFirst().status());
        assertEquals(SUCCESS,hub.testConnection(target).status());
    }

    private Request request(Set<Capability> capabilities, Instant deadline) {
        return new Request(UUID.randomUUID(),UUID.randomUUID(),service,target,capabilities,deadline);
    }

    private DatabaseHub hub(DiagnosticsPort provider) {
        var targets = mock(Targets.class);
        var row = new Target(target,"cache","lab",provider.descriptor().id(),true,1);
        when(targets.lookup(eq(target),nullable(UUID.class))).thenReturn(Optional.of(new Targets.Entry(row,"cache-0")));
        return new DatabaseHub(true,targets,null,new DatabaseProviderRegistry(List.of(provider)),execution);
    }

    @Test void sizeLimitsAndSanitizedFailure() {
        var port = mock(DiagnosticsPort.class);
        when(port.descriptor()).thenReturn(new Descriptor(new ProviderId("synthetic"),Set.of(Category.DOCUMENT),
                EnumSet.allOf(Capability.class)));
        when(port.approves(any(),any())).thenReturn(true);
        var hub = hub(port);
        var fact = new Fact("a".repeat(64),Scope.CLUSTER,Instant.now(),Instant.now(),
                new Measurement("b".repeat(80),new BigDecimal("9".repeat(38)),Kind.GAUGE,Unit.COUNT));
        when(port.collect(any(),any(),any())).thenAnswer(invocation -> {
            Set<Capability> requested = invocation.getArgument(1);
            int count = requested.size()==1 ? 26 : 25;
            return requested.stream().map(c -> new Reading(c,SUCCESS,Reason.NONE,Instant.now(),
                    Collections.nCopies(count,fact))).toList();
        });
        for (int n : List.of(1,4,5)) {
            var caps = EnumSet.range(Capability.CONNECTIVITY,Capability.values()[n-1]);
            assertEquals(RESULT_TOO_LARGE,hub.diagnose(request(caps,null)).status());
        }
        doThrow(new IllegalStateException("SELECT secret password")).when(port).collect(any(),any(),any());
        var result = hub.testConnection(target);
        assertEquals(INTERNAL_ERROR,result.status());
        assertFalse(result.toString().contains("secret"));
    }

    @Test void cancelledWorkerRetainsCapacityUntilCleanup() throws Exception {
        for (boolean interrupt : List.of(false,true)) {
            var startedCollect = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var aborted = new CountDownLatch(1);
            var hub = hub(new SyntheticKeyValue() {
                @Override public List<Reading> collect(String ref, Set<Capability> caps, Budget budget) {
                    if (release.getCount()==0) return super.collect(ref,caps,budget);
                    budget.onAbort(aborted::countDown);
                    startedCollect.countDown();
                    while (release.getCount()!=0) {
                        try { release.await(); } catch (InterruptedException ignored) { }
                    }
                    budget.check();
                    return List.of();
                }
            });
            var result = new CompletableFuture<Result>();
            var caller = Thread.startVirtualThread(() -> result.complete(hub.diagnose(request(
                    Set.of(Capability.CONNECTIVITY),Instant.now().plusMillis(interrupt ? 5000 : 500)))));
            try {
                assertTrue(startedCollect.await(2,TimeUnit.SECONDS));
                if (interrupt) caller.interrupt();
                assertEquals(interrupt ? CANCELLED : TIMEOUT,result.get(2,TimeUnit.SECONDS).status());
                assertTrue(aborted.await(1,TimeUnit.SECONDS));
                assertEquals(BUSY,hub.testConnection(target).status());
            } finally {
                release.countDown();
            }
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(2))
                    .until(() -> hub.testConnection(target).status()==SUCCESS);
        }
    }

    @Test void eligibilityRequiresEnabledApprovedBindingInScope() {
        var targets = mock(Targets.class);
        var port = new SyntheticKeyValue();
        var providers = new DatabaseProviderRegistry(List.of(port));
        var row = new Target(target,"cache","lab",port.descriptor().id(),true,1);
        var off = new Target(target,"cache","lab",row.provider(),false,1);
        var relation = DatabaseCatalog.Relationship.CACHE;
        var hub = new DatabaseHub(true,targets,null,providers,execution);
        when(targets.lookup(target,service)).thenReturn(Optional.of(new Targets.Entry(row,"cache-0")));
        when(targets.list(service)).thenReturn(List.of(new DatabaseCatalog.Binding(row,relation,false)));
        assertFalse(hub.eligible(service,"lab"));
        when(targets.list(service)).thenReturn(List.of(new DatabaseCatalog.Binding(off,relation,true)));
        assertFalse(hub.eligible(service,"lab"));
        when(targets.list(service)).thenReturn(List.of(new DatabaseCatalog.Binding(row,relation,true)));
        assertFalse(new DatabaseHub(false,targets,null,providers,execution).eligible(service,"lab"));
        assertFalse(hub.eligible(service,"prod"));
        assertTrue(hub.eligible(service,"lab"));
        when(targets.lookup(target,service)).thenReturn(Optional.of(new Targets.Entry(row,"remote")));
        assertFalse(hub.eligible(service,"lab"));
    }
}
