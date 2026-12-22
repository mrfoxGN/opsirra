package com.opsirra.collectors.internal;

import com.opsirra.database.DatabaseCatalog;
import com.opsirra.database.DatabaseCatalog.*;
import com.opsirra.database.DatabaseDiagnostics;
import com.opsirra.database.DatabaseOperations;
import com.opsirra.investigation.EvidencePolicy;
import com.opsirra.database.DatabaseDiagnostics.*;
import com.opsirra.database.ProviderId;
import com.opsirra.integration.Observability.Verification;
import com.opsirra.investigation.Execution;
import com.opsirra.investigation.Execution.Failure;
import com.opsirra.investigation.Investigation;
import com.opsirra.registry.Mapping;
import com.opsirra.registry.RegistryService;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static com.opsirra.database.DatabaseDiagnostics.Capability.*;
import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DatabaseCollectorTest {
    final RegistryService registry = mock(RegistryService.class);
    final DatabaseCatalog catalog = mock(DatabaseCatalog.class);
    final DatabaseDiagnostics diagnostics = mock(DatabaseDiagnostics.class);
    final DatabaseCollector collector = new DatabaseCollector(registry, catalog, diagnostics);
    final ProviderId pg = new ProviderId("postgresql"), mysql = new ProviderId("mysql");
    final Instant now = Instant.now();
    final Investigation context = new Investigation(new Investigation.Id(randomUUID()), randomUUID(), randomUUID(),
            randomUUID(), "test", now.minusSeconds(360), now.minusSeconds(60), now.plusSeconds(120));
    final Execution.Attempt attempt = new Execution.Attempt(randomUUID(), context.id(), collector.metadata(),
            collector.metadata().capabilities().iterator().next());
    long nextId;
    final Target first = target(pg, "test", true), second = target(mysql, "test", true);
    final List<Request> queries = new ArrayList<>();

    DatabaseCollectorTest() {
        when(registry.get(context.serviceId())).thenReturn(service(context.serviceId(), "test", Verification.VERIFIED));
        when(diagnostics.providers()).thenReturn(List.of(
                new Descriptor(pg, Set.of(Category.RELATIONAL), EnumSet.allOf(Capability.class)),
                new Descriptor(mysql, Set.of(Category.RELATIONAL), Set.of(CONNECTIVITY, DEADLOCKS, ENGINE_METRICS))));
        when(diagnostics.diagnose(any())).thenAnswer(call -> {
            Request query = call.getArgument(0);
            queries.add(query);
            return response(query, query.targetId().equals(second.id()) ? mysql : pg, Status.SUCCESS);
        });
    }

    Mapping service(UUID id, String environment, Verification verification) {
        return new Mapping(id,"service",environment,null,null,null,null,verification);
    }

    Target target(ProviderId provider, String environment, boolean enabled) {
        return new Target(new UUID(0, ++nextId), "private-address", environment, provider, enabled, 2);
    }

    Binding binding(Target target) { return new Binding(target, Relationship.PRIMARY_STORE, true); }

    void bind(Target... targets) {
        when(catalog.forService(context.serviceId())).thenReturn(Arrays.stream(targets).map(this::binding).toList());
    }

    Execution.Request request(int limit, Instant deadline) {
        return new Execution.Request(context, attempt, new Execution.Budget(deadline, limit), Map.of());
    }

    Execution.Result execute() {
        return collector.execute(request(40, context.deadline()), () -> false);
    }

    Result response(Request q, ProviderId provider, Status status) {
        var findings = new ArrayList<Finding>();
        if (status == Status.SUCCESS || status == Status.PARTIAL) {
            for (var check : EnumSet.copyOf(q.capabilities())) {
                var p = new Provenance(randomUUID(), q.requestId(), q.targetId(), provider, 2, check, "db.check",
                        Scope.INSTANCE, now, now.minusSeconds(1), check == DEADLOCKS ? now.minusSeconds(20) : null, "1");
                Observation observation = check == CONNECTIVITY ? new State(StateCode.REACHABLE)
                        : new Measurement("db.total", BigDecimal.TEN, Kind.COUNTER, Unit.COUNT);
                if (status == Status.PARTIAL && check == DEADLOCKS)
                    findings.add(new Finding(new Assessment(check, Status.PERMISSION_DENIED, Reason.PRIVILEGE, now), List.of()));
                else findings.add(new Finding(new Assessment(check, Status.SUCCESS, Reason.NONE, now),
                        List.of(new Evidence(p, observation))));
            }
        }
        return new Result(q.requestId(), q.correlationId(), q.serviceId(), q.targetId(), provider, status,
                Reason.NONE, now, now, Duration.ZERO, findings);
    }

    @Test void selectsSupportedChecksAndPreservesDiagnosticProvenance() {
        bind(first, second);
        var result = execute();
        assertEquals(Execution.Status.SUCCESS, result.status());
        assertEquals(Set.of(CONNECTIVITY, AVAILABILITY, ACTIVE_CONNECTIONS, CONNECTION_SATURATION,
                SLOW_OPERATIONS, LOCK_CONTENTION, DEADLOCKS, LONG_RUNNING_TRANSACTIONS), queries.getFirst().capabilities());
        assertEquals(Set.of(CONNECTIVITY, DEADLOCKS), queries.getLast().capabilities());
        for (var query : queries) {
            assertEquals(context.serviceId(), query.serviceId());
            assertEquals(context.correlationId(), query.correlationId());
            assertEquals(context.deadline(), query.deadline());
        }
        var outputs = result.outputs().stream().map(com.opsirra.investigation.Evidence.class::cast).toList();
        assertEquals(12, outputs.size());
        for (var item : outputs) {
            var p = item.provenance();
            assertEquals(attempt, p.producer());
            assertEquals(now, p.collectedAt());
            assertEquals(now.minusSeconds(1), p.observedAt());
            var target = p.sourceId().equals(first.id()) ? first : second;
            assertEquals(target.id(), p.sourceId());
            assertTrue(p.operation().startsWith(target.provider().value() + "."));
            assertTrue(p.operation().endsWith(".INSTANCE.db.check.r2"));
        }
        assertEquals(new com.opsirra.investigation.Evidence.State("REACHABLE"), outputs.getFirst().value());
        assertEquals(new com.opsirra.investigation.Evidence.Measurement(BigDecimal.TEN, "COUNTER.COUNT"),
                outputs.get(1).value());
        assertEquals("database.stats_reset", outputs.getLast().key());
        assertFalse(result.toString().contains("private-address"));
    }

    @Test void rejectsWrongServiceEnvironmentAndUnverifiedMappings() {
        for (var invalid : List.of(service(randomUUID(),"test",Verification.VERIFIED),
                service(context.serviceId(),"prod",Verification.VERIFIED),
                service(context.serviceId(),"test",Verification.UNVERIFIED))) {
            when(registry.get(context.serviceId())).thenReturn(invalid);
            assertEquals(Failure.PERMISSION_DENIED, execute().failure());
        }
        verifyNoInteractions(catalog);
        verify(diagnostics, never()).diagnose(any());
    }

    @Test void noEligibleBindingsNeverProbe() {
        assertEquals(Failure.UNAVAILABLE, execute().failure());
        when(catalog.forService(context.serviceId())).thenReturn(List.of(
                new Binding(first, Relationship.PRIMARY_STORE, false), binding(target(pg,"test",false)),
                binding(target(mysql,"prod",true))));
        assertEquals(Failure.PERMISSION_DENIED, execute().failure());
        verify(diagnostics, never()).diagnose(any());
        verify(catalog, never()).testConnection(any());
    }

    @Test void distinctTargetLimitAndOutputLimit() {
        var third = target(pg,"test",true);
        bind(target(pg,"test",true), second, third, first, first);
        assertEquals(Failure.LIMIT, execute().failure());
        assertEquals(List.of(first.id(), second.id(), third.id()), queries.stream().map(Request::targetId).toList());
        var limited = collector.execute(request(1, context.deadline()), () -> false);
        assertEquals(Execution.Status.PARTIAL, limited.status());
        assertEquals(Failure.LIMIT, limited.failure());
        assertEquals(1, limited.outputs().size());
        assertEquals(4, queries.size());
    }

    @Test void disabledOrUnauthorizedDiagnosticsReturnNoEvidence() {
        bind(first);
        for (var status : List.of(Status.DISABLED, Status.PERMISSION_DENIED, Status.UNAVAILABLE, Status.TIMEOUT)) {
            doAnswer(call -> response(call.getArgument(0), null, status)).when(diagnostics).diagnose(any());
            var result = execute();
            assertTrue(result.outputs().isEmpty());
            assertEquals(status == Status.TIMEOUT ? Execution.Status.TIMEOUT : Execution.Status.FAILED, result.status());
        }
    }

    @Test void isolatesProviderExceptionsAndKeepsPartialFindings() {
        bind(first, second);
        doThrow(new IllegalStateException("secret SQL")).doAnswer(call ->
                response(call.getArgument(0), mysql, Status.PARTIAL)).when(diagnostics).diagnose(any());
        var result = execute();
        assertEquals(Execution.Status.PARTIAL, result.status());
        assertEquals(Failure.PERMISSION_DENIED, result.failure());
        assertEquals(1, result.outputs().size());
        assertFalse(result.toString().contains("secret"));
    }

    @Test void rejectsMismatchedProvider() {
        bind(first);
        doAnswer(call -> response(call.getArgument(0), mysql, Status.SUCCESS)).when(diagnostics).diagnose(any());
        assertEquals(Failure.INVALID_OUTPUT, execute().failure());
    }

    @Test void foreignEvidenceInvalidatesTheWholeTarget() {
        bind(second);
        doAnswer(call -> {
            Request q = call.getArgument(0);
            var valid = response(q, mysql, Status.SUCCESS);
            var foreign = new Request(randomUUID(), q.correlationId(), q.serviceId(), first.id(),
                    q.capabilities(), q.deadline());
            return new Result(q.requestId(), q.correlationId(), q.serviceId(), q.targetId(), mysql,
                    Status.SUCCESS, Reason.NONE, now, now, Duration.ZERO, List.of(valid.findings().getFirst(),
                    response(foreign, mysql, Status.SUCCESS).findings().getLast()));
        }).when(diagnostics).diagnose(any());
        var result = execute();
        assertEquals(Failure.INVALID_OUTPUT, result.failure());
        assertTrue(result.outputs().isEmpty());
    }

    @Test void deadlineAndCancellationFenceCalls() {
        bind(first, second);
        assertEquals(Execution.Status.TIMEOUT, collector.execute(request(10, now), () -> false).status());
        var cancelled = new AtomicBoolean();
        doAnswer(call -> {
            cancelled.set(true);
            return response(call.getArgument(0), pg, Status.SUCCESS);
        }).when(diagnostics).diagnose(any());
        var result = collector.execute(request(10, context.deadline()), cancelled::get);
        assertEquals(Execution.Status.CANCELLED, result.status());
        assertTrue(result.outputs().isEmpty());
        verify(diagnostics).diagnose(any());
    }

    @Test void discoversDescriptorsAndBoundsLongOperationIdentities() {
        var provider = new ProviderId("p".repeat(40));
        bind(target(provider,"test",true));
        when(diagnostics.providers()).thenReturn(List.of(new Descriptor(provider, Set.of(Category.RELATIONAL),
                Set.of(CONNECTIVITY, LONG_RUNNING_TRANSACTIONS))));
        doAnswer(call -> response(call.getArgument(0), provider, Status.SUCCESS)).when(diagnostics).diagnose(any());
        var result = execute();
        assertEquals(Execution.Status.SUCCESS, result.status());
        var operation = ((com.opsirra.investigation.Evidence) result.outputs().getLast()).provenance().operation();
        assertTrue(operation.startsWith(provider.value() + ".h"));
        assertTrue(operation.endsWith(".r2"));
        var prefix = "x".repeat(63);
        var one = longOperation(provider, prefix + "a", Long.MAX_VALUE);
        assertEquals(80, one.length());
        assertEquals(one, longOperation(provider, prefix + "a", Long.MAX_VALUE));
        assertNotEquals(one, longOperation(provider, prefix + "b", Long.MAX_VALUE));
        assertNotEquals(one, longOperation(provider, prefix + "a", Long.MAX_VALUE - 1));
    }

    String longOperation(ProviderId provider, String operation, long revision) {
        return DatabaseCollector.operation(new Provenance(randomUUID(), randomUUID(), first.id(), provider,
                revision, LONG_RUNNING_TRANSACTIONS, operation, Scope.DATABASE, now, null, null, "1"));
    }

    @Test void targetTimeoutRetainsSiblingEvidenceButCancellationDiscardsIt() {
        bind(second, first);
        for (var status : List.of(Status.TIMEOUT, Status.CANCELLED)) {
            doAnswer(call -> {
                Request q = call.getArgument(0);
                return first.id().equals(q.targetId()) ? response(q, pg, Status.SUCCESS) : response(q, null, status);
            }).when(diagnostics).diagnose(any());
            var result = execute();
            if (status == Status.TIMEOUT) {
                assertEquals(Execution.Status.PARTIAL, result.status());
                assertEquals(Failure.DEADLINE, result.failure());
                assertEquals(9, result.outputs().size());
            } else {
                assertEquals(Execution.Status.CANCELLED, result.status());
                assertTrue(result.outputs().isEmpty());
            }
        }
    }

    @Test void partialFindingTimeoutKeepsValidObservationsAndCancellationClearsThem() {
        bind(second);
        for (var status : List.of(Status.TIMEOUT, Status.CANCELLED)) {
            doAnswer(call -> {
                Request q = call.getArgument(0);
                var success = response(q, mysql, Status.SUCCESS).findings().getFirst();
                var issue = new Finding(new Assessment(DEADLOCKS, status, Reason.DEADLINE, now), List.of());
                return new Result(q.requestId(), q.correlationId(), q.serviceId(), second.id(), mysql,
                        Status.PARTIAL, Reason.DEADLINE, now, now, Duration.ZERO, List.of(success, issue));
            }).when(diagnostics).diagnose(any());
            var result = execute();
            assertEquals(status == Status.TIMEOUT ? Execution.Status.PARTIAL : Execution.Status.CANCELLED,
                    result.status());
            assertEquals(status == Status.TIMEOUT ? Failure.DEADLINE : Failure.CANCELLED, result.failure());
            assertEquals(status == Status.TIMEOUT ? 1 : 0, result.outputs().size());
        }
    }

    @Test void compactOperationsRequireAnExactRegisteredDefinition() {
        var provider = new ProviderId("p".repeat(40));
        var adapter = mock(DatabaseOperations.class);
        when(adapter.descriptor()).thenReturn(new Descriptor(provider, Set.of(Category.RELATIONAL),
                Set.of(CONNECTIVITY, LONG_RUNNING_TRANSACTIONS)));
        var operation = "x".repeat(64);
        when(adapter.definitions()).thenReturn(List.of(new DatabaseOperations.Definition(
                LONG_RUNNING_TRANSACTIONS, operation, Scope.DATABASE,
                List.of(new DatabaseOperations.Column("duration",Kind.DURATION,Unit.MILLISECONDS)), Set.of(), false)));
        EvidencePolicy policy = new CollectorEvidencePolicy(new MetricsAgent(registry,null), new LogsAgent(registry,null),
                collector, List.of(adapter));
        for (long revision : List.of(1L, Long.MAX_VALUE)) {
            var approved = longOperation(provider,operation,revision);
            assertTrue(policy.permits(duration(approved)));
            assertFalse(policy.permits(duration(longOperation(provider,"x".repeat(63)+"y",revision))));
            assertFalse(policy.permits(duration(approved.substring(0,approved.lastIndexOf(".r")))));
        }
    }

    private com.opsirra.investigation.Evidence duration(String operation) {
        var p = new com.opsirra.investigation.Evidence.Provenance(attempt,first.id(),operation,now,now);
        var value = new com.opsirra.investigation.Evidence.Measurement(BigDecimal.ONE,"DURATION.MILLISECONDS");
        return new com.opsirra.investigation.Evidence(randomUUID(),p,"duration",value);
    }

    @Test void eligibilityDoesNotReplaceExecutionAuthorization() {
        assertFalse(collector.eligible(context));
        when(catalog.eligible(context.serviceId(),"test")).thenReturn(true);
        assertTrue(collector.eligible(context));
        when(registry.get(context.serviceId())).thenReturn(service(context.serviceId(),"prod",Verification.VERIFIED));
        assertFalse(collector.eligible(context));
        assertEquals(Failure.PERMISSION_DENIED,execute().failure());
        assertTrue(queries.isEmpty());
    }
}
