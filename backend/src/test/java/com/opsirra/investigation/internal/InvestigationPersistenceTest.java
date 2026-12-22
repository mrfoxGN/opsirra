package com.opsirra.investigation.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsirra.database.DatabaseCatalog;
import com.opsirra.database.DatabaseDiagnostics;
import com.opsirra.database.DatabaseOperations;
import com.opsirra.database.ProviderId;
import com.opsirra.integration.Observability;
import com.opsirra.reasoning.Orchestrator;
import com.opsirra.reasoning.InvestigationReport;
import com.opsirra.reasoning.Reasoning;
import com.opsirra.reasoning.ReasoningService;
import com.opsirra.registry.Mapping;
import com.opsirra.registry.RegistryService;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.core.type.filter.AssignableTypeFilter;
import static org.mockito.Mockito.*;

import com.opsirra.investigation.*;
import com.opsirra.investigation.Execution.*;
import com.opsirra.investigation.Investigation.Id;
import com.opsirra.investigation.InvestigationAgent.*;
import com.opsirra.shared.Snapshots;
import com.opsirra.investigation.InvestigationEngine.*;
import java.util.concurrent.atomic.*;
import java.util.function.BiFunction;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.utility.MountableFile;
import static com.opsirra.investigation.Investigations.Status.*;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
class InvestigationPersistenceTest {
    static final String password = UUID.randomUUID().toString();
    @Container static final PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:17-alpine")
            .withImagePullPolicy(image -> false)
            .withEnv("CORE_APP_PASSWORD", password).withEnv("CORE_MIGRATION_PASSWORD",password)
            .withCopyFileToContainer(MountableFile.forHostPath("../deployment/roles.sql"),
                    "/docker-entrypoint-initdb.d/roles.sql");
    static final UUID service = UUID.randomUUID(), incident = UUID.randomUUID();
    static JdbcClient db;
    static TransactionTemplate tx;
    static int upgrades;
    static final String wideKey = "measurement." + "x".repeat(68);
    static final Set<String> codes = Set.of(wideKey,"fixture","1","observe","count","items","up","analysis","sample","unavailable");

    @BeforeAll static void setup() {
        migrate("5");
        var source = new DriverManagerDataSource(pg.getJdbcUrl(),"opsirra_app",password);
        db = JdbcClient.create(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var metrics = UUID.randomUUID();
        var logs = UUID.randomUUID();
        var rule = UUID.randomUUID();
        db.sql("""
                insert into data_source(id,name,integration_type,endpoint,connection_status,created_at,updated_at)
                values (?,'metrics','PROMETHEUS','http://metrics','UNKNOWN',now(),now()),
                       (?,'logs','LOKI','http://logs','UNKNOWN',now(),now())
                """).params(metrics,logs).update();
        db.sql("""
                insert into monitored_service(id,name,environment,metrics_id,logs_id,metrics_service,
                metrics_environment,logs_service,logs_environment)
                values (?,'shop','lab',?,?,'shop','lab','shop','lab')
                """).params(service,metrics,logs).update();
        db.sql("insert into monitoring_rule(id,service_id,kind,enabled,config,state) values (?,?,'test',false,'{}','{}')")
                .params(rule,service).update();
        db.sql("insert into incident values (?,?,?,'HIGH','OPEN',now(),'{}')").params(incident,rule,service).update();
        upgrades = migrate("6");
        assertEquals(1,migrate("7"));
    }

    static int migrate(String version) {
        return Flyway.configure().dataSource(pg.getJdbcUrl(),"opsirra_migrate",password)
                .target(version).load().migrate().migrationsExecuted;
    }

    InvestigationStore store(int lease) {
        var history = new ExecutionHistory(db,new Snapshots(new ObjectMapper().findAndRegisterModules()),codes);
        return new InvestigationStore(db,tx,history,lease);
    }

    final InvestigationStore runs = store(60);
    final Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    final Id id = new Id(UUID.randomUUID());
    final UUID request = UUID.randomUUID();
    final Investigation context = new Investigation(id,UUID.randomUUID(),incident,service,"lab",
            now.minusSeconds(60),now,now.plusSeconds(300));

    void start() {
        runs.create(request,context);
        runs.start(id);
    }

    Result result(int count, String key) {
        var cap = new Capability("observe");
        var metadata = new Metadata(new InvestigationAgent.Id("fixture"),"1",Role.COLLECTOR,Set.of(cap));
        var attempt = new Attempt(UUID.randomUUID(),id,metadata,cap);
        var inputs = new Request(context,attempt,new Budget(context.deadline(),101),Map.of());
        var p = new Evidence.Provenance(attempt,service,"observe",now,now);
        List<Output> items = new ArrayList<>();
        for (int i=0;i<count;i++)
            items.add(new Evidence(UUID.randomUUID(),p,key,i%2==0 ?
                    new Evidence.Measurement(BigDecimal.TEN,"items") : new Evidence.State("up")));
        return new Result(inputs,Status.SUCCESS,Failure.NONE,Duration.ofMillis(12),items);
    }

    @Test void upgradeAndPrivileges() {
        assertEquals(1,upgrades);
        assertEquals("OPEN",db.sql("select status from incident where id=?").param(incident).query(String.class).single());
        assertTrue(db.sql("""
                select not has_table_privilege('investigation','DELETE')
                and not has_column_privilege('investigation','request_id','UPDATE')
                and not has_column_privilege('investigation','status','INSERT')
                and not has_table_privilege('investigation_evidence','UPDATE')
                and not has_table_privilege('investigation_execution','DELETE')
                and not has_table_privilege('investigation_reasoning','UPDATE')
                and not has_table_privilege('investigation_reasoning','DELETE')
                and has_column_privilege('investigation_reasoning','decision','INSERT')
                """).query(Boolean.class).single());
        var wrong = new Investigation(id,context.correlationId(),incident,service,"prod",
                context.windowStart(),now,context.deadline());
        assertThrows(DataAccessException.class,()->runs.create(request,wrong));
    }

    @Test void stableIdentityAndReinvestigation() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(()->runs.create(request,context));
            var b = pool.submit(()->runs.create(request,context));
            assertEquals(a.get(),b.get());
        }
        assertEquals(PENDING,runs.get(id).status());
        assertThrows(IllegalArgumentException.class,()->runs.create(UUID.randomUUID(),context));
        var other = new Investigation(new Id(UUID.randomUUID()),UUID.randomUUID(),incident,service,"lab",
                context.windowStart(),now,context.deadline());
        assertThrows(IllegalArgumentException.class,()->runs.create(request,other));
        assertEquals(other,runs.create(UUID.randomUUID(),other).context());
    }

    @Test void lifecycleAndTerminalImmutability() {
        runs.create(request,context);
        assertThrows(IllegalStateException.class,()->runs.finish(id,COMPLETED,Failure.NONE));
        assertThrows(IllegalArgumentException.class,()->runs.finish(id,FAILED,Failure.NONE));
        var running = runs.start(id);
        assertEquals(RUNNING,running.status());
        assertNotNull(running.startedAt());
        assertThrows(IllegalStateException.class,()->runs.start(id));
        runs.record(result(1,"count"));
        var done = runs.finish(id,COMPLETED,Failure.NONE);
        assertNotNull(done.completedAt());
        assertEquals(done,store(60).create(request,context));
        assertThrows(IllegalStateException.class,()->runs.finish(id,CANCELLED,Failure.CANCELLED));
        assertThrows(IllegalStateException.class,()->runs.record(result(1,"count")));
        assertThrows(DataAccessException.class,()->db.sql("update investigation set status='FAILED',failure='BUSY' where id=?")
                .param(id.value()).update());
    }

    @Test void directAppendsCannotMutateClosedHistory() {
        start();
        var result = result(1,"count");
        runs.record(result);
        runs.finish(id,COMPLETED,Failure.NONE);
        assertThrows(DataAccessException.class,()->db.sql("""
                insert into investigation_evidence(id,execution_id,ordinal,source_id,operation,observed_at,
                    collected_at,metric,state) values (gen_random_uuid(),?,1,?,'observe',now(),now(),'count','up')
                """).params(result.request().attempt().id(),service).update());
        assertEquals(1,runs.history(id).getFirst().evidence().size());
    }

    @Test void pendingCancellation() {
        runs.create(request,context);
        assertEquals(CANCELLED,runs.finish(id,CANCELLED,Failure.CANCELLED).status());
        assertThrows(IllegalStateException.class,()->runs.start(id));
    }

    @Test void timeoutIsTerminal() {
        start();
        assertEquals(TIMED_OUT,runs.finish(id,TIMED_OUT,Failure.DEADLINE).status());
        assertThrows(IllegalStateException.class,()->runs.recover(id));
    }

    @Test void failureRetainsOnlyTheReasonCode() {
        start();
        var failed = runs.finish(id,FAILED,Failure.UNAVAILABLE);
        assertEquals(FAILED,failed.status());
        assertEquals(Failure.UNAVAILABLE,store(60).get(id).failure());
    }

    @Test void concurrentFinishHasOneWinner() throws Exception {
        start();
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var jobs = new ArrayList<Future<Boolean>>();
            for (var status : List.of(FAILED,CANCELLED)) jobs.add(pool.submit(()-> {
                gate.await();
                try {
                    runs.finish(id,status,status==FAILED ? Failure.UNAVAILABLE : Failure.CANCELLED);
                    return true;
                } catch (IllegalStateException conflict) { return false; }
            }));
            assertNotEquals(jobs.getFirst().get(),jobs.getLast().get());
        }
    }

    @Test void evidenceSurvivesRestartAndPartialCompletion() {
        start();
        assertThrows(IllegalStateException.class,()->runs.finish(id,PARTIAL,Failure.UNAVAILABLE));
        var result = result(2,"count");
        runs.record(result);
        var failure = new Result(result(0,"count").request(),Status.FAILED,Failure.UNAVAILABLE,Duration.ZERO,List.of());
        runs.record(failure);
        assertThrows(IllegalStateException.class,()->runs.finish(id,COMPLETED,Failure.NONE));
        assertEquals(PARTIAL,runs.finish(id,PARTIAL,Failure.UNAVAILABLE).status());
        var history = store(60).history(id);
        assertEquals(2,history.size());
        assertEquals(result.outputs(),history.getFirst().evidence());
        assertEquals(result.elapsed(),history.getFirst().elapsed());
        assertEquals(Failure.UNAVAILABLE,history.getLast().failure());
    }

    @Test void boundsAndUnapprovedFieldsRollBackAtomically() {
        start();
        assertThrows(IllegalArgumentException.class,()->runs.record(result(1,"api_secret")));
        assertTrue(runs.history(id).isEmpty());
        runs.record(result(100,"count"));
        assertThrows(IllegalStateException.class,()->runs.record(result(1,"count")));
        assertEquals(1,runs.history(id).size());
    }

    @Test void liveOwnerIsProtectedAndExpiredOwnerIsFenced() {
        var owner = store(1);
        owner.create(request,context);
        owner.start(id);
        owner.renew(id);
        owner.record(result(1,"count"));
        var entry = new InvestigationReport.Entry(InvestigationReport.Phase.ORCHESTRATION,"HTTP_5XX_RATE",
                com.opsirra.ai.Agent.Status.SUCCESS,OrchestratorTest.choose(Reasoning.Action.LOGS),null,null,null);
        owner.checkpoint(context,1,entry);
        assertThrows(IllegalStateException.class,()->runs.checkpoint(context,2,entry));
        assertThrows(IllegalStateException.class,()->runs.renew(id));
        assertThrows(IllegalStateException.class,()->runs.recover(id));
        assertThrows(IllegalStateException.class,()->runs.finish(id,FAILED,Failure.BUSY));
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(4)).until(() ->
                db.sql("select lease_until<=clock_timestamp() from investigation where id=?")
                        .param(id.value()).query(Boolean.class).single());
        assertThrows(IllegalStateException.class,()->owner.renew(id));
        assertThrows(IllegalStateException.class,()->owner.record(result(1,"count")));
        assertThrows(IllegalStateException.class,()->owner.checkpoint(context,2,entry));
        assertEquals(INTERRUPTED,runs.recover(id).status());
        assertEquals(List.of(entry),InvestigationReport.load(runs,id).decisions());
        assertEquals(Failure.OWNER_LOST,runs.get(id).failure());
        assertEquals(1,runs.history(id).size());
        assertThrows(IllegalStateException.class,()->runs.start(id));
    }
    private record Synthetic(Metadata metadata, BiFunction<Request,Cancellation,Result> action)
            implements InvestigationAgent {
        public Result execute(Request request, Cancellation cancellation) {
            return action.apply(request,cancellation);
        }
    }

    private final Capability observe = new Capability("observe");
    private final Step collect = new Step(Role.COLLECTOR,observe,new Budget(context.deadline(),2));

    private Synthetic agent(Role role, BiFunction<Request,Cancellation,Result> action) {
        String name = role==Role.COLLECTOR ? "fixture" : "analysis";
        return new Synthetic(new Metadata(new InvestigationAgent.Id(name),"1",role,Set.of(observe)),action);
    }

    private StagedEngine engine(InvestigationStore store, InvestigationAgent... agents) {
        var history = new ExecutionHistory(db,new Snapshots(new ObjectMapper().findAndRegisterModules()),codes);
        return new StagedEngine(store,new AgentRegistry(List.of(agents)),history,new AgentCapacity(2,3,4));
    }

    private Plan plan(Step... steps) { return new Plan(request,context,List.of(steps)); }

    private Result success(Request req) {
        var p = new Evidence.Provenance(req.attempt(),service,"observe",now,now);
        return new Result(req,Status.SUCCESS,Failure.NONE,Duration.ZERO,
                List.of(new Evidence(UUID.randomUUID(),p,"count",new Evidence.State("up"))));
    }

    @Test void sequentialEvidenceThenReasoningWithoutTransaction() {
        var order = new CopyOnWriteArrayList<Role>();
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)-> {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            order.add(Role.COLLECTOR);
            return success(req);
        }),agent(Role.REASONER,(req,token)-> {
            assertEquals(1,runs.history(id).size());
            order.add(Role.REASONER);
            return new Result(req,Status.SUCCESS,Failure.NONE,Duration.ZERO,
                    List.of(new Conclusion("synthetic",req.inputs().keySet())));
        }));
        var plan = plan(collect,new Step(Role.REASONER,observe,collect.budget()));
        assertThrows(IllegalStateException.class,()->tx.executeWithoutResult(t->engine.execute(plan,()->false)));
        assertEquals(COMPLETED,engine.execute(plan,()->false).status());
        assertEquals(List.of(Role.COLLECTOR,Role.REASONER),order);
        assertEquals(2,runs.history(id).size());
        assertEquals(1,runs.history(id).getFirst().evidence().size());
    }

    @Test void missingAgentIsExplicit() {
        var outcome = engine(runs).execute(plan(collect),()->false);
        assertEquals(FAILED,outcome.status());
        assertEquals(Failure.UNSUPPORTED,outcome.failure());
        assertTrue(runs.history(id).isEmpty());
    }

    @Test void sanitizedExceptionAndPartialOutcome() {
        var calls = new AtomicInteger();
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)-> {
            if (calls.incrementAndGet()==1) throw new IllegalStateException("never-persist");
            return success(req);
        }));
        assertEquals(PARTIAL,engine.execute(plan(collect,collect),()->false).status());
        var records = runs.history(id);
        assertEquals(2,records.size());
        assertEquals(Failure.INTERNAL_ERROR,records.getFirst().failure());
        assertFalse(records.toString().contains("never-persist"));
        assertEquals(Status.SUCCESS,records.getLast().status());
    }

    @Test void invalidResultsBecomeSanitizedFailures() {
        var calls = new AtomicInteger();
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)->switch(calls.incrementAndGet()) {
            case 1 -> null;
            case 2 -> result(1,"count");
            default -> new Result(req,Status.SUCCESS,Failure.NONE,Duration.ZERO,List.of(new Evidence(
                    UUID.randomUUID(),new Evidence.Provenance(req.attempt(),service,"observe",now,now),
                    "not_approved",new Evidence.State("up"))));
        }));
        assertEquals(FAILED,engine.execute(plan(collect,collect,collect),()->false).status());
        assertEquals(3,runs.history(id).size());
        assertTrue(runs.history(id).stream().allMatch(r->r.failure()==Failure.INVALID_OUTPUT && r.evidence().isEmpty()));
    }

    @Test void longCallRenewsAndDuplicateNeverDispatches() throws Exception {
        var owner = store(1);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var engine = engine(owner,agent(Role.COLLECTOR,(req,token)-> {
            calls.incrementAndGet();
            entered.countDown();
            try { release.await(5,TimeUnit.SECONDS); } catch (InterruptedException e) { throw new AssertionError(e); }
            return success(req);
        }));
        var plan = plan(collect);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(()->engine.execute(plan,()->false));
            try {
                assertTrue(entered.await(3,TimeUnit.SECONDS));
                var initial = runs.get(id).leaseUntil();
                assertEquals(RUNNING,engine.execute(plan,()->false).status());
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(4))
                        .until(()->runs.get(id).leaseUntil().isAfter(initial.plusSeconds(1)));
                assertThrows(IllegalStateException.class,()->runs.recover(id));
            } finally { release.countDown(); }
            assertEquals(COMPLETED,first.get().status());
            assertEquals(COMPLETED,engine.execute(plan,()->false).status());
            assertEquals(1,calls.get());
        }
    }

    private Result block(Request req,Cancellation token) {
        while (!token.requested() && !Thread.currentThread().isInterrupted())
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
        return success(req);
    }

    @Test void deadlineInterruptsAndDiscardsLateOutput() {
        var engine = engine(runs,agent(Role.COLLECTOR,this::block));
        var limited = new Step(Role.COLLECTOR,observe,new Budget(Instant.now().plusMillis(600),1));
        assertEquals(TIMED_OUT,engine.execute(plan(limited,collect),()->false).status());
        var records = runs.history(id);
        assertEquals(1,records.size());
        assertEquals(Status.TIMEOUT,records.getFirst().status());
        assertTrue(records.getFirst().evidence().isEmpty());
    }

    @Test void cancellationStopsScheduling() {
        var stop = new AtomicBoolean();
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)-> {
            stop.set(true);
            return block(req,token);
        }));
        assertEquals(CANCELLED,engine.execute(plan(collect,collect),stop::get).status());
        assertEquals(1,runs.history(id).size());
        assertEquals(Failure.CANCELLED,runs.history(id).getFirst().failure());
    }

    @Test void ownershipLossStopsWorkWithoutOverwritingTerminalState() {
        var owner = store(1);
        var calls = new AtomicInteger();
        var engine = engine(owner,agent(Role.COLLECTOR,(req,token)-> {
            calls.incrementAndGet();
            owner.finish(id,CANCELLED,Failure.CANCELLED);
            return block(req,token);
        }));
        assertEquals(CANCELLED,engine.execute(plan(collect,collect),()->false).status());
        assertTrue(runs.history(id).isEmpty());
        assertEquals(1,calls.get());
    }

    @Test void simultaneousClaimsExecuteExactlyOnce() throws Exception {
        var gate = new CyclicBarrier(2);
        var count = new AtomicInteger();
        var collector = agent(Role.COLLECTOR,(req,token)-> {
            count.incrementAndGet();
            return success(req);
        });
        var first = engine(runs,collector);
        var second = engine(store(60),collector);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(()-> { gate.await(); return first.execute(plan(collect),()->false); });
            var b = pool.submit(()-> { gate.await(); return second.execute(plan(collect),()->false); });
            a.get(5,TimeUnit.SECONDS);
            b.get(5,TimeUnit.SECONDS);
        }
        assertEquals(COMPLETED,runs.get(id).status());
        assertEquals(1,runs.history(id).size());
        assertEquals(1,count.get());
    }

    @Test void expiredInvestigationCannotDispatch() {
        var past = new Investigation(id,context.correlationId(),incident,service,"lab",now.minusSeconds(60),
                now.minusSeconds(20),now.minusSeconds(10));
        var plan = new Plan(request,past,List.of(new Step(Role.COLLECTOR,observe,new Budget(past.deadline(),1))));
        assertEquals(TIMED_OUT,engine(runs).execute(plan,()->false).status());
        assertTrue(runs.history(id).isEmpty());
    }

    @Test void preCancelledRequestDoesNotInvokeAgent() {
        var count = new AtomicInteger();
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)-> {
            count.incrementAndGet();
            return success(req);
        }));
        assertEquals(CANCELLED,engine.execute(plan(collect),()->true).status());
        assertTrue(runs.history(id).isEmpty());
        assertEquals(0,count.get());
    }

    @Test void agentPartialDeadlineRetainsEvidenceAndStops() {
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)->
                new Result(req,Status.PARTIAL,Failure.DEADLINE,Duration.ZERO,success(req).outputs())));
        var run = engine.execute(plan(collect,collect),()->false);
        assertEquals(PARTIAL,run.status());
        assertEquals(Failure.DEADLINE,run.failure());
        assertEquals(1,runs.history(id).size());
        assertEquals(1,runs.history(id).getFirst().evidence().size());
    }

    @Test void successiveAgentsReceiveOnlyCommittedValidEvidence() {
        var seen = new ArrayList<EvidenceSnapshot>();
        var collector = agent(Role.COLLECTOR,(req,token)-> {
            seen.add(req.snapshot());
            return switch (seen.size()) {
                case 1 -> success(req);
                case 2 -> throw new IllegalStateException("untrusted response");
                case 3 -> result(1,"count"); // Wrong execution.
                default -> new Result(req,Status.PARTIAL,Failure.UNAVAILABLE,Duration.ZERO,success(req).outputs());
            };
        });
        var reasoner = agent(Role.REASONER,(req,token)-> {
            seen.add(req.snapshot());
            return new Result(req,Status.SUCCESS,Failure.NONE,Duration.ZERO,
                    List.of(new Conclusion("synthetic",req.inputs().keySet())));
        });
        var plan = plan(collect,collect,collect,collect,new Step(Role.REASONER,observe,collect.budget()));
        assertEquals(PARTIAL,engine(runs,collector,reasoner).execute(plan,()->false).status());
        assertEquals(List.of(0,1,1,1,2),seen.stream().map(s->s.items().size()).toList());
        assertEquals(seen.get(1),seen.get(3));
        assertEquals(Failure.INVALID_OUTPUT,runs.history(id).get(2).failure());
        var rebuilt = store(60).snapshot(id);
        assertEquals(seen.getLast(),rebuilt);
        assertEquals(List.copyOf(seen.getLast().items().values()),List.copyOf(rebuilt.items().values()));
        assertTrue(rebuilt.items().values().stream().allMatch(e->e.provenance().producer().investigationId().equals(id)));
        assertTrue(runs.snapshot(new Id(UUID.randomUUID())).items().isEmpty());
    }

    @Test void truncatedViewRetainsAllDurableObservations() {
        start();
        var request = result(0,"count").request();
        var p = new Evidence.Provenance(request.attempt(),service,"observe",now,now);
        var outputs = new ArrayList<Output>();
        for (int i=0;i<100;i++) {
            var value = new BigDecimal("12345678901234567890123456789012345678");
            outputs.add(new Evidence(UUID.randomUUID(),p,wideKey,new Evidence.Measurement(value,"items")));
        }
        runs.record(new Result(request,Status.SUCCESS,Failure.NONE,Duration.ZERO,outputs));
        var snapshot = runs.snapshot(id);
        assertTrue(snapshot.truncated());
        assertEquals(100,snapshot.omissions().byteLimit()+snapshot.items().size());
        assertEquals(100,store(60).history(id).getFirst().evidence().size());
        assertEquals(snapshot,store(60).snapshot(id));
    }

    private Investigation fresh(Instant deadline) {
        return new Investigation(new Id(UUID.randomUUID()),UUID.randomUUID(),incident,service,"lab",
                context.windowStart(),now,deadline);
    }

    private StagedPlan staged(Investigation scope, Step... steps) {
        return new StagedPlan(UUID.randomUUID(),scope,List.of(new Stage(List.of(steps))));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5,TimeUnit.SECONDS)) throw new AssertionError("Barrier not reached");
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private final class CollectorFixture {
        final UUID metrics = UUID.randomUUID(), logs = UUID.randomUUID(), target = UUID.randomUUID();
        final UUID observation = UUID.randomUUID();
        final ProviderId provider = new ProviderId("postgresql");
        final Observability hub = mock(Observability.class);
        final DatabaseDiagnostics diagnostics = mock(DatabaseDiagnostics.class);
        final DatabaseCatalog catalog = mock(DatabaseCatalog.class);
        final RegistryService registry = mock(RegistryService.class);
        final Observability.Selection selection = new Observability.Selection("shop","lab");
        CollectorFixture(int participants) {
            var barrier = new CountDownLatch(participants);
            when(registry.get(service)).thenReturn(new Mapping(service,"shop","lab",metrics,logs,selection,selection,
                    Observability.Verification.VERIFIED));
            when(hub.raw(metrics,selection,Observability.Signal.UP,60,now)).thenAnswer(call -> {
                barrier.countDown();
                await(barrier);
                return List.of(sample("up",1,1), sample("up",1,0,"two","500"), sample("up",1,0,"three","500"));
            });
            when(hub.raw(metrics,selection,Observability.Signal.HTTP,60,now)).thenReturn(List.of(
                    sample("http_server_requests_seconds_count",59,0),
                    sample("http_server_requests_seconds_count",45,1),
                    sample("http_server_requests_seconds_count",30,2),
                    sample("http_server_requests_seconds_count",15,3),
                    sample("http_server_requests_seconds_count",1,4),
                    sample("http_server_requests_seconds_count",59,0,"one","200"),
                    sample("http_server_requests_seconds_count",45,2,"one","200"),
                    sample("http_server_requests_seconds_count",30,4,"one","200"),
                    sample("http_server_requests_seconds_count",15,6,"one","200"),
                    sample("http_server_requests_seconds_count",1,8,"one","200")));
            when(hub.logs(logs,selection,context.windowStart(),now)).thenAnswer(call -> {
                barrier.countDown();
                await(barrier);
                return List.of(new Observability.Entry(now.minusSeconds(2),"WARN private message",logs,selection));
            });
            var bound = new DatabaseCatalog.Target(target,"shop","lab",provider,true,2);
            when(catalog.eligible(service,bound.environment())).thenReturn(true);
            when(catalog.forService(service)).thenReturn(List.of(new DatabaseCatalog.Binding(bound,
                    DatabaseCatalog.Relationship.PRIMARY_STORE,true)));
            when(diagnostics.providers()).thenReturn(List.of(new DatabaseDiagnostics.Descriptor(provider,
                    Set.of(DatabaseDiagnostics.Category.RELATIONAL),Set.of(DatabaseDiagnostics.Capability.CONNECTIVITY))));
            when(diagnostics.diagnose(any())).thenAnswer(call -> {
                barrier.countDown();
                await(barrier);
                DatabaseDiagnostics.Request q = call.getArgument(0);
                var check = DatabaseDiagnostics.Capability.CONNECTIVITY;
                var status = DatabaseDiagnostics.Status.SUCCESS;
                var reason = DatabaseDiagnostics.Reason.NONE;
                var at = now.plusMillis(1);
                var p = new DatabaseDiagnostics.Provenance(observation,q.requestId(),target,provider,2,check,
                        "pg.identity",DatabaseDiagnostics.Scope.DATABASE,at,null,null,"1");
                var state = new DatabaseDiagnostics.State(DatabaseDiagnostics.StateCode.REACHABLE);
                var finding = new DatabaseDiagnostics.Finding(new DatabaseDiagnostics.Assessment(check,status,reason,at),
                        List.of(new DatabaseDiagnostics.Evidence(p,state)));
                return new DatabaseDiagnostics.Result(q.requestId(),q.correlationId(),service,target,provider,status,
                        reason,now,at,Duration.ofMillis(1),List.of(finding));
            });
        }

        Observability.Sample sample(String name, int age, int value) {
            return sample(name,age,value,"one","500");
        }

        Observability.Sample sample(String name, int age, int value, String instance, String status) {
            return new Observability.Sample(Map.of("__name__",name,"job","shop","instance",instance,"status",status,
                    "service","shop","environment","lab"),now.minusSeconds(age),Integer.toString(value),metrics,selection);
        }

        AnnotationConfigApplicationContext application() {
            var spring = new AnnotationConfigApplicationContext();
            org.springframework.test.context.support.TestPropertySourceUtils.addPropertiesFilesToEnvironment(
                    spring, "classpath:application.properties");
            var beans = spring.getBeanFactory();
            beans.setConversionService(new org.springframework.core.convert.support.DefaultConversionService());
            beans.registerSingleton("registryService",registry);
            beans.registerSingleton("observability",hub);
            beans.registerSingleton("databaseCatalog",catalog);
            beans.registerSingleton("databaseDiagnostics",diagnostics);
            beans.registerSingleton("jdbcClient",db);
            beans.registerSingleton("snapshots",new Snapshots(new ObjectMapper().findAndRegisterModules()));
            spring.scan("com.opsirra.collectors");
            var adapters = new ClassPathBeanDefinitionScanner(spring, false);
            adapters.addIncludeFilter(new AssignableTypeFilter(DatabaseOperations.class));
            adapters.scan(DatabaseOperations.class.getPackageName());
            spring.register(AgentRegistry.class, ExecutionHistory.class);
            spring.refresh();
            return spring;
        }

        InvestigationStore execute(int limit, Instant databaseDeadline, Investigations.Status expected, Failure failure) {
            try (var spring = application()) {
                var history = spring.getBean(ExecutionHistory.class);
                var store = new InvestigationStore(db,tx,history,60);
                try (var engine = new StagedEngine(store,spring.getBean(AgentRegistry.class),history,new AgentCapacity(2,3,4))) {
                    var steps = new ArrayList<Step>();
                    for (var name : List.of("metrics","logs","database")) {
                        var capability = new Capability(name);
                        assertEquals(List.of(name),engine.candidates(Role.COLLECTOR,capability).stream()
                                .map(m -> m.id().value()).toList());
                        var deadline = name.equals("database") ? databaseDeadline : context.deadline();
                        steps.add(new Step(Role.COLLECTOR,capability,new Budget(deadline,limit)));
                    }
                    var plan = new StagedPlan(request,context,List.of(new Stage(steps)));
                    var outcome = engine.execute(plan,()->false);
                    assertEquals(expected,outcome.status());
                    assertEquals(failure,outcome.failure());
                    var reopened = new InvestigationStore(db,tx,history,60);
                    assertEquals(outcome,reopened.get(id));
                    assertEquals(store.snapshot(id),reopened.snapshot(id));
                    return reopened;
                }
            }
        }
    }

    private InvestigationReport workflow(WorkflowModel model, int calls, boolean logsDown) {
        var fixture = new CollectorFixture(model.more || logsDown ? 0 : 2);
        if (logsDown) doThrow(new IllegalStateException("sensitive")).when(fixture.hub)
                .logs(fixture.logs,fixture.selection,context.windowStart(),now);
        try (var spring = fixture.application()) {
            var history = spring.getBean(ExecutionHistory.class);
            var store = new InvestigationStore(db,tx,history,60);
            try (var engine = new StagedEngine(store,spring.getBean(AgentRegistry.class),history,new AgentCapacity(2,3,4))) {
                var orchestrator = new Orchestrator(engine,new ReasoningService(model,3,calls,120));
                var event = OrchestratorTest.incident(context,"HTTP_5XX_RATE");
                var outcome = orchestrator.investigate(request,context,event,OrchestratorTest.ALL,()->false);
                int before = model.calls;
                assertEquals(outcome,orchestrator.investigate(request,context,event,OrchestratorTest.ALL,()->false));
                assertEquals(before,model.calls);
                var reopened = new InvestigationStore(db,tx,history,60);
                var report = InvestigationReport.load(reopened,id);
                assertEquals(outcome,report.run());
                assertNull(report.run().leaseUntil());
                assertEquals(before,report.decisions().size());
                assertEquals(report,InvestigationReport.load(store,id));
                assertThrows(IllegalStateException.class,()->store.checkpoint(context,1,report.decisions().getFirst()));
                assertThrows(DataAccessException.class,()->db.sql("""
                        insert into investigation_reasoning(investigation_id,ordinal,owner_id,decision)
                        values (?,1,?,'{}')
                        """).params(id.value(),UUID.randomUUID()).update());
                return report;
            }
        }
    }

    @Test void fourAgentsPreserveRankContradictionAndAdvisoryVerdict() {
        var report = workflow(new WorkflowModel(),8,false);
        assertTrue(report.validated());
        assertEquals(4,report.decisions().size());
        assertEquals(2,report.history().size());
        var diagnosis = report.diagnosis().orElseThrow();
        assertEquals(Reasoning.Cause.HTTP_ERRORS,diagnosis.ranked().getFirst().cause());
        assertEquals(1,diagnosis.ranked().getFirst().against().size());
        assertEquals(2,diagnosis.correlation().size());
        assertTrue(report.confirmedFindings().stream().anyMatch(e -> e.key().equals("http_5xx_count")));
        var item = report.approvedAdvice().orElseThrow().priorities().getFirst();
        assertEquals(Reasoning.Check.RECHECK_ERROR_RATE,item.verification());
        assertEquals(diagnosis.ranked().getFirst().support(),item.evidenceIds());
        assertTrue(report.observations().stream().anyMatch(e -> item.evidenceIds().contains(e.id().toString())));
    }

    @Test void additionalRoundAndRevisionUseExactlyEightCalls() {
        var model = new WorkflowModel();
        model.more = model.reject = true;
        var report = workflow(model,8,false);
        assertTrue(report.validated());
        assertEquals(8,model.calls);
        assertEquals(Reasoning.Sufficiency.NEED_MORE,report.decisions().get(1).analysis().sufficiency());
        assertEquals(Reasoning.Disposition.REJECT,report.decisions().get(5).review().verdict());
        assertEquals(Reasoning.Recommendation.ESCALATE_TO_OPERATOR,
                report.approvedAdvice().orElseThrow().priorities().getFirst().action());
        assertEquals("DATABASE",model.inputs.get(2).at("/availableCollectors/0").asText());
        assertEquals(2,report.history().size());
        assertEquals(0,model.inputs.getLast().at("/remaining/callsAfterThis").asInt());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"outage,8,UNAVAILABLE,3","forged,8,INVALID_OUTPUT,2",
            "advice,8,INVALID_OUTPUT,3","insufficient,8,UNAVAILABLE,2","reject,5,LIMIT,4",
            "reject,8,INVALID_OUTPUT,6","limit,2,LIMIT,2","provider,8,UNAVAILABLE,4"})
    void partialReportsNeverPublishDrafts(String mode,int limit,Failure failure,int calls) {
        var model = new WorkflowModel();
        model.outage = mode.equals("outage");
        model.forged = mode.equals("forged");
        model.badAdvice = mode.equals("advice");
        model.insufficient = mode.equals("insufficient");
        model.alwaysReject = mode.equals("reject");
        var report = workflow(model,limit,mode.equals("provider"));
        assertEquals(PARTIAL,report.run().status());
        assertEquals(failure,report.run().failure());
        assertEquals(calls,model.calls);
        assertFalse(report.observations().isEmpty());
        assertTrue(report.approvedAdvice().isEmpty());
        assertFalse(report.validated());
        assertFalse(report.toString().contains("sensitive"));
    }

    @Test void orchestratorReplansUnderOneClaimAndReplayDoesNotDispatch() {
        var fixture = new CollectorFixture(2);
        var model = new OrchestratorTest.Model();
        model.answer = data -> switch (data.get("outcomes").size()) {
            case 0 -> OrchestratorTest.choose(Reasoning.Action.METRICS,Reasoning.Action.LOGS);
            case 2 -> OrchestratorTest.choose(Reasoning.Action.DATABASE);
            default -> OrchestratorTest.finish(data);
        };
        try (var spring = fixture.application()) {
            var history = spring.getBean(ExecutionHistory.class);
            var store = new InvestigationStore(db,tx,history,60);
            try (var engine = new StagedEngine(store,spring.getBean(AgentRegistry.class),history,new AgentCapacity(2,3,4))) {
                var orchestrator = new Orchestrator(engine,new ReasoningService(model,3,8,120));
                var event = OrchestratorTest.incident(context,"HTTP_5XX_RATE");
                var outcome = orchestrator.execute(request,context,event,OrchestratorTest.ALL,()->false);
                assertEquals(COMPLETED,outcome.status());
                assertNull(outcome.leaseUntil());
                assertEquals(outcome,orchestrator.execute(request,context,event,OrchestratorTest.ALL,()->false));
                assertEquals(3,model.prompts.size());
                var reopened = new InvestigationStore(db,tx,history,60);
                assertEquals(outcome,reopened.get(id));
                var records = reopened.history(id);
                assertEquals(List.of("metrics","logs","database"),records.stream()
                        .map(r -> r.attempt().capability().value()).toList());
                var snapshot = reopened.snapshot(id);
                assertEquals(12,snapshot.items().size());
                assertEquals(fixture.target,snapshot.items().get(fixture.observation).provenance().sourceId());
                for (var record : records) {
                    assertEquals(id,record.attempt().investigationId());
                    for (var item : record.evidence()) {
                        assertEquals(record.attempt(),item.provenance().producer());
                        assertEquals(item,snapshot.items().get(item.id()));
                    }
                }
                assertTrue(model.prompts.getLast().toString().contains(fixture.observation.toString()));
            }
        }
    }

    @Test void collectorsDiscoverRunInParallelAndPersistSharedEvidence() {
        var fixture = new CollectorFixture(3);
        var reopened = fixture.execute(6,context.deadline(),COMPLETED,Failure.NONE);
        var records = reopened.history(id);
        var snapshot = reopened.snapshot(id);
        assertEquals(12,snapshot.items().size());
        assertFalse(snapshot.truncated());
        assertEquals(List.of(6,5,1),records.stream().map(r -> r.evidence().size()).toList());
        var sources = Map.of("metrics",fixture.metrics,"logs",fixture.logs,"database",fixture.target);
        for (var record : records) {
            assertEquals(Status.SUCCESS,record.status());
            for (var item : record.evidence()) {
                assertEquals(item,snapshot.items().get(item.id()));
                var p = item.provenance();
                assertEquals(record.attempt(),p.producer());
                assertEquals(sources.get(record.attempt().agent().id().value()),p.sourceId());
                assertEquals(item.id().equals(fixture.observation) ? now.plusMillis(1) : now,p.observedAt());
            }
        }
        var ratios = records.getFirst().evidence().stream().filter(e -> e.key().endsWith("_ratio")).toList();
        assertEquals(2, ratios.size());
        for (var ratio : ratios)
            assertEquals(new Evidence.Measurement(new BigDecimal("0.333333333333"), "ratio"),ratio.value());
        var database = snapshot.items().get(fixture.observation);
        assertEquals(now.plusMillis(1),database.provenance().collectedAt());
        assertEquals("postgresql.CONNECTIVITY.DATABASE.pg.identity.r2",database.provenance().operation());
        assertEquals(new Evidence.State("REACHABLE"),database.value());
        assertFalse(records.toString().contains("private message"));
    }

    @Test void collectorsPersistMySqlAtMaximumRevision() {
        var fixture = new CollectorFixture(0);
        var mysql = new ProviderId("mysql");
        var target = new DatabaseCatalog.Target(fixture.target,"shop","lab",mysql,true,Long.MAX_VALUE);
        when(fixture.catalog.forService(service)).thenReturn(List.of(new DatabaseCatalog.Binding(target,
                DatabaseCatalog.Relationship.PRIMARY_STORE,true)));
        var connectivity = DatabaseDiagnostics.Capability.CONNECTIVITY;
        var saturation = DatabaseDiagnostics.Capability.CONNECTION_SATURATION;
        when(fixture.diagnostics.providers()).thenReturn(List.of(new DatabaseDiagnostics.Descriptor(mysql,
                Set.of(DatabaseDiagnostics.Category.RELATIONAL),Set.of(connectivity,saturation))));
        doAnswer(call -> {
            DatabaseDiagnostics.Request query = call.getArgument(0);
            var findings = new ArrayList<DatabaseDiagnostics.Finding>();
            var status = DatabaseDiagnostics.Status.SUCCESS;
            var reason = DatabaseDiagnostics.Reason.NONE;
            for (var capability : List.of(connectivity,saturation)) {
                boolean identity = capability == connectivity;
                var provenance = new DatabaseDiagnostics.Provenance(UUID.randomUUID(),query.requestId(),target.id(),
                        mysql,target.revision(),capability,identity ? "mysql.identity" : "mysql.global_status",
                        DatabaseDiagnostics.Scope.INSTANCE,now,null,null,"1");
                DatabaseDiagnostics.Observation value = identity
                        ? new DatabaseDiagnostics.State(DatabaseDiagnostics.StateCode.REACHABLE)
                        : new DatabaseDiagnostics.Measurement("mysql.utilization",new BigDecimal("0.375"),
                                DatabaseDiagnostics.Kind.RATIO,DatabaseDiagnostics.Unit.FRACTION);
                findings.add(new DatabaseDiagnostics.Finding(new DatabaseDiagnostics.Assessment(capability,status,reason,now),
                        List.of(new DatabaseDiagnostics.Evidence(provenance,value))));
            }
            return new DatabaseDiagnostics.Result(query.requestId(),query.correlationId(),service,target.id(),mysql,
                    status,reason,now,now,Duration.ZERO,findings);
        }).when(fixture.diagnostics).diagnose(any());
        var stored = fixture.execute(6,context.deadline(),COMPLETED,Failure.NONE).history(id).getLast().evidence();
        assertEquals(2,stored.size());
        var item = stored.getLast();
        assertEquals(fixture.target,item.provenance().sourceId());
        assertEquals("mysql.CONNECTION_SATURATION.INSTANCE.mysql.global_status.r" + Long.toString(Long.MAX_VALUE,36),
                item.provenance().operation());
        assertEquals(new Evidence.Measurement(new BigDecimal("0.375"),"RATIO.FRACTION"),item.value());
    }

    private Attempt collectorAttempt(AgentRegistry registry, String name) {
        var capability = new Capability(name);
        var metadata = registry.matching(Role.COLLECTOR,capability).getFirst().metadata();
        return new Attempt(UUID.randomUUID(),id,metadata,capability);
    }

    private Evidence observation(Attempt producer, String operation, String key, Evidence.Value value) {
        var provenance = new Evidence.Provenance(producer,service,operation,now,now);
        return new Evidence(UUID.randomUUID(),provenance,key,value);
    }

    @Test void collectorsApproveOnlyCanonicalTrustedDatabaseOperations() {
        try (var spring = new CollectorFixture(0).application()) {
            var history = spring.getBean(ExecutionHistory.class);
            var database = collectorAttempt(spring.getBean(AgentRegistry.class),"database");
            var base = "postgresql.DEADLOCKS.DATABASE.pg.deadlocks";
            var count = new Evidence.Measurement(BigDecimal.TEN,"COUNTER.COUNT");
            var key = "postgresql.deadlocks.total";
            for (long revision : List.of(1L,2L,36L,Long.MAX_VALUE)) {
                var op = base + ".r" + Long.toString(revision,36);
                history.validate(observation(database,op,key,count));
                history.validate(observation(database,op,"database.stats_reset",
                        new Evidence.Measurement(BigDecimal.ONE,"epoch_seconds")));
            }
            for (String bad : List.of(base,base+".r",base+".r0",base+".r01",base+".rA",base+".r-1",
                    base+".rzzzzzzzzzzzzz",base+".r1.r1","postgresql.h"+"a".repeat(23)+".r1",
                    "postgresql.h"+"b".repeat(38),"postgresql.DEADLOCKS.DATABASE.pg.fake.r1",
                    "postgresql.DEADLOCKS.INSTANCE.pg.deadlocks.r1","mysql.DEADLOCKS.DATABASE.pg.deadlocks.r1",
                    "postgresql.ACTIVE_CONNECTIONS.DATABASE.pg.deadlocks.r1"))
                assertThrows(IllegalArgumentException.class,()->history.validate(observation(database,bad,key,count)));
            assertThrows(IllegalArgumentException.class,()->history.validate(observation(database,base+".r1",
                    "mysql.deadlock_errors",count)));
            assertThrows(IllegalArgumentException.class,()->history.validate(observation(database,base+".r1",key,
                    new Evidence.Measurement(BigDecimal.ONE,"GAUGE.COUNT"))));
            assertThrows(IllegalArgumentException.class,()->history.validate(observation(database,
                    "mysql.CONNECTIVITY.INSTANCE.mysql.identity.r1","database.state",new Evidence.State("PRIMARY"))));
            assertThrows(IllegalArgumentException.class,()->history.validate(observation(database,
                    "mysql.DEADLOCKS.INSTANCE.mysql.error_summary.r1","database.stats_reset",
                    new Evidence.Measurement(BigDecimal.ONE,"epoch_seconds"))));
        }
    }

    @Test void collectorsRejectUnapprovedMetadataFieldsAndNumericOverflow() {
        try (var spring = new CollectorFixture(0).application()) {
            var history = spring.getBean(ExecutionHistory.class);
            var registry = spring.getBean(AgentRegistry.class);
            var metrics = collectorAttempt(registry,"metrics");
            var logs = collectorAttempt(registry,"logs");
            var agent = metrics.agent();
            for (var invalid : List.of(new Metadata(agent.id(),"2",Role.COLLECTOR,agent.capabilities()),
                    new Metadata(agent.id(),"1",Role.REASONER,agent.capabilities()),
                    new Metadata(agent.id(),"1",Role.COLLECTOR,Set.of(logs.capability())),
                    new Metadata(new InvestigationAgent.Id("unknown"),"1",Role.COLLECTOR,agent.capabilities())))
                assertThrows(IllegalArgumentException.class,()->history.validate(new Attempt(UUID.randomUUID(),id,
                        invalid,invalid.capabilities().iterator().next())));
            history.validate(observation(logs,"logs","log_sample",new Evidence.State("POSSIBLY_TRUNCATED")));
            var count = new Evidence.Measurement(BigDecimal.ONE,"count");
            for (var bad : List.of(observation(logs,"logs","log_sample",new Evidence.State("REACHABLE")),
                    observation(logs,"logs","unknown",count),observation(logs,"UP","target_count",count),
                    observation(metrics,"UP","request_count",count),observation(metrics,"UP","availability_ratio",count),
                    observation(metrics,"HTTP","error_ratio",new Evidence.Measurement(BigDecimal.ONE,"unapproved")),
                    observation(metrics,"UP","target_count",new Evidence.Measurement(BigDecimal.TEN.pow(38),"count")),
                    observation(metrics,"UP","target_count",new Evidence.Measurement(new BigDecimal("1E+3"),"count")),
                    observation(metrics,"HTTP","error_ratio",new Evidence.Measurement(new BigDecimal("1E-13"),"ratio"))))
                assertThrows(IllegalArgumentException.class,()->history.validate(bad));
        }
    }

    @Test void collectorsKeepIndependentEvidenceAcrossProviderFailures() {
        var fixture = new CollectorFixture(2);
        doThrow(new IllegalStateException("private provider error")).when(fixture.hub)
                .raw(fixture.metrics,fixture.selection,Observability.Signal.HTTP,60,now);
        doThrow(new IllegalStateException("private provider error")).when(fixture.diagnostics).diagnose(any());
        var reopened = fixture.execute(6,context.deadline(),PARTIAL,Failure.UNAVAILABLE);
        var records = reopened.history(id);
        assertEquals(List.of(Status.PARTIAL,Status.SUCCESS,Status.FAILED),
                records.stream().map(Investigations.Recorded::status).toList());
        assertEquals(List.of(3,5,0),records.stream().map(r -> r.evidence().size()).toList());
        assertEquals(8,reopened.snapshot(id).items().size());
        assertFalse(records.toString().contains("private provider error"));
    }

    @Test void collectorsRespectStepBudgetsAndExpiredDeadlines() {
        var fixture = new CollectorFixture(2);
        var reopened = fixture.execute(1,now.minusSeconds(1),PARTIAL,Failure.LIMIT);
        var records = reopened.history(id);
        assertEquals(List.of(Status.PARTIAL,Status.PARTIAL,Status.TIMEOUT),
                records.stream().map(Investigations.Recorded::status).toList());
        assertEquals(List.of(Failure.LIMIT,Failure.LIMIT,Failure.DEADLINE),
                records.stream().map(Investigations.Recorded::failure).toList());
        assertEquals(2,reopened.snapshot(id).items().size());
        verify(fixture.diagnostics,never()).diagnose(any());
    }

    @Test void observedPartialHttpCountsRemainDurableConfirmedFindings() {
        var fixture = new CollectorFixture(0);
        var samples = new ArrayList<Observability.Sample>();
        for (int i = 0; i < 12; i++) {
            for (String status : i < 4 ? List.of("200") : List.of("500","200")) {
                var point = fixture.sample("http_server_requests_seconds_count",60 - 5*i,status.equals("200") ? i : 20+i,
                        "one",status);
                samples.add(point);
            }
        }
        when(fixture.hub.raw(fixture.metrics,fixture.selection,Observability.Signal.UP,60,now))
                .thenReturn(List.of(fixture.sample("up",1,1)));
        when(fixture.hub.raw(fixture.metrics,fixture.selection,Observability.Signal.HTTP,60,now)).thenReturn(samples);
        try (var spring = fixture.application()) {
            var history = spring.getBean(ExecutionHistory.class);
            var store = new InvestigationStore(db,tx,history,60);
            try (var engine = new StagedEngine(store,spring.getBean(AgentRegistry.class),history,new AgentCapacity(2,3,4))) {
                var outcome = engine.execute(new StagedPlan(request,context,List.of(new Stage(List.of(
                        new Step(Role.COLLECTOR,new Capability("metrics"),new Budget(context.deadline(),6)))))),()->false);
                assertEquals(COMPLETED,outcome.status());
                var report = InvestigationReport.load(new InvestigationStore(db,tx,history,60),id);
                var findings = report.confirmedFindings();
                assertEquals(List.of("observed_http_5xx_count"),findings.stream().map(Evidence::key).toList());
                assertTrue(findings.getFirst().value() instanceof Evidence.Measurement m && m.amount().signum() > 0);
                assertTrue(report.observations().stream().noneMatch(e -> e.key().equals("error_ratio")
                        || e.key().equals("http_5xx_count") || e.key().equals("request_count")));
                assertTrue(report.approvedAdvice().isEmpty());
                assertFalse(report.validated());
            }
        }
    }

    @Test void partialInvestigationEndToEnd() {
        var barrier = new CountDownLatch(3);
        var shared = new AtomicReference<EvidenceSnapshot>();
        var consumed = new AtomicReference<EvidenceSnapshot>();
        var collectors = new ArrayList<InvestigationAgent>();
        var steps = new ArrayList<Step>();
        for (var name : List.of("fixture","sample","unavailable")) {
            var capability = new Capability(name);
            var metadata = new Metadata(new InvestigationAgent.Id(name),"1",Role.COLLECTOR,Set.of(capability));
            steps.add(new Step(Role.COLLECTOR,capability,collect.budget()));
            collectors.add(new Synthetic(metadata,(req,token)-> {
                shared.compareAndSet(null,req.snapshot());
                assertSame(shared.get(),req.snapshot());
                barrier.countDown();
                await(barrier);
                return switch (name) {
                    case "fixture" -> success(req);
                    case "sample" -> new Result(req,Status.PARTIAL,Failure.UNAVAILABLE,Duration.ZERO,success(req).outputs());
                    default -> throw new IllegalStateException("synthetic failure");
                };
            }));
        }
        var agents = new ArrayList<>(collectors);
        agents.add(agent(Role.REASONER,(req,token)-> {
            assertEquals(3,runs.history(id).size());
            assertEquals(2,req.inputs().size());
            consumed.set(req.snapshot());
            return new Result(req,Status.SUCCESS,Failure.NONE,Duration.ZERO,
                    List.of(new Conclusion("synthetic",req.inputs().keySet())));
        }));
        var reasoning = new Step(Role.REASONER,observe,collect.budget());
        var plan = new StagedPlan(request,context,List.of(new Stage(steps),new Stage(List.of(reasoning))));
        var outcome = engine(runs,agents.toArray(InvestigationAgent[]::new)).execute(plan,()->false);

        var reopened = store(60);
        assertEquals(outcome,reopened.get(id));
        assertEquals(PARTIAL,outcome.status());
        assertEquals(Failure.UNAVAILABLE,outcome.failure());
        assertNotNull(outcome.completedAt());
        assertNull(outcome.leaseUntil());
        var records = reopened.history(id);
        assertEquals(List.of(Status.SUCCESS,Status.PARTIAL,Status.FAILED,Status.SUCCESS),
                records.stream().map(Investigations.Recorded::status).toList());
        assertEquals(Failure.INTERNAL_ERROR,records.get(2).failure());
        assertEquals(Role.REASONER,records.getLast().attempt().agent().role());
        assertEquals(consumed.get(),reopened.snapshot(id));
        for (int i=0; i<2; i++) {
            var record = records.get(i);
            var evidence = record.evidence().getFirst();
            assertEquals(evidence,consumed.get().items().get(evidence.id()));
            var provenance = evidence.provenance();
            assertEquals(record.attempt(),provenance.producer());
            assertEquals(collectors.get(i).metadata(),provenance.producer().agent());
            assertEquals(id,provenance.producer().investigationId());
            assertEquals(service,provenance.sourceId());
            assertEquals(now,provenance.observedAt());
        }
    }

    @Test void parallelStageSharesOneSnapshotAndCommitsInPlanOrder() {
        var both = new CountDownLatch(2);
        var secondReady = new CountDownLatch(1);
        var snapshots = new ConcurrentHashMap<Integer,EvidenceSnapshot>();
        var attempts = new ConcurrentHashMap<Integer,UUID>();
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)-> {
            int position = req.budget().maxOutputs();
            snapshots.put(position,req.snapshot());
            attempts.put(position,req.attempt().id());
            both.countDown();
            await(both);
            if (position==1) await(secondReady);
            else secondReady.countDown();
            return success(req);
        }),agent(Role.REASONER,(req,token)-> {
            snapshots.put(3,req.snapshot());
            assertEquals(2,runs.history(id).size());
            return new Result(req,Status.SUCCESS,Failure.NONE,Duration.ZERO,
                    List.of(new Conclusion("synthetic",req.inputs().keySet())));
        }));
        var first = new Step(Role.COLLECTOR,observe,new Budget(context.deadline(),1));
        var plan = new StagedPlan(request,context,List.of(new Stage(List.of(first,collect)),
                new Stage(List.of(new Step(Role.REASONER,observe,collect.budget())))));
        assertEquals(COMPLETED,engine.execute(plan,()->false).status());
        assertSame(snapshots.get(1),snapshots.get(2));
        assertTrue(snapshots.get(1).items().isEmpty());
        assertThrows(UnsupportedOperationException.class,()->snapshots.get(1).items().clear());
        assertEquals(2,snapshots.get(3).items().size());
        assertEquals(snapshots.get(3),store(60).snapshot(id));
        assertEquals(List.of(attempts.get(1),attempts.get(2)),runs.history(id).stream()
                .limit(2).map(r->r.attempt().id()).toList());
    }

    @Test void globalAndLocalLimitsAndInvestigationAdmission() throws Exception {
        var localFull = new CountDownLatch(3);
        var globalFull = new CountDownLatch(4);
        var release = new CountDownLatch(1);
        var active = new AtomicInteger();
        var maximum = new AtomicInteger();
        var local = new AtomicInteger();
        var localMaximum = new AtomicInteger();
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)-> {
            boolean first = req.context().id().equals(id);
            maximum.accumulateAndGet(active.incrementAndGet(),Math::max);
            if (first) {
                localMaximum.accumulateAndGet(local.incrementAndGet(),Math::max);
                localFull.countDown();
            }
            globalFull.countDown();
            try {
                await(release);
                return success(req);
            } finally {
                active.decrementAndGet();
                if (first) local.decrementAndGet();
            }
        }));
        var other = fresh(context.deadline());
        var third = fresh(context.deadline());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(()->engine.execute(staged(context,collect,collect,collect,collect),()->false));
            try {
                await(localFull);
                var b = pool.submit(()->engine.execute(staged(other,collect,collect),()->false));
                await(globalFull);
                assertThrows(Busy.class,()->engine.execute(staged(third,collect),()->false));
                assertThrows(NoSuchElementException.class,()->runs.get(third.id()));
                release.countDown();
                assertEquals(COMPLETED,b.get(5,TimeUnit.SECONDS).status());
            } finally {
                release.countDown();
            }
            assertEquals(COMPLETED,a.get(5,TimeUnit.SECONDS).status());
        }
        assertEquals(3,localMaximum.get());
        assertEquals(4,maximum.get());
        assertEquals(0,active.get());
        assertEquals(COMPLETED,engine.execute(staged(third,collect),()->false).status());
    }

    @Test void independentExceptionsAndTimeoutNeverCancelSibling() {
        var all = new CountDownLatch(3);
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)-> {
            all.countDown();
            await(all);
            return switch(req.budget().maxOutputs()) {
                case 1 -> throw new IllegalArgumentException("sensitive");
                case 2 -> block(req,token);
                default -> success(req);
            };
        }));
        var plan = staged(context,new Step(Role.COLLECTOR,observe,new Budget(context.deadline(),1)),
                new Step(Role.COLLECTOR,observe,new Budget(Instant.now().plusSeconds(1),2)),
                new Step(Role.COLLECTOR,observe,new Budget(context.deadline(),3)));
        var outcome = engine.execute(plan,()->false);
        assertEquals(PARTIAL,outcome.status());
        assertEquals(Failure.INTERNAL_ERROR,outcome.failure());
        assertEquals(List.of(Status.FAILED,Status.TIMEOUT,Status.SUCCESS),
                runs.history(id).stream().map(Investigations.Recorded::status).toList());
        assertEquals(1,runs.snapshot(id).items().size());
    }

    @Test void hungAgentRetainsAdmissionUntilExitAndCannotPublishLateEvidence() throws Exception {
        var entered = new CountDownLatch(1);
        var ignoredInterrupt = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var worker = new AtomicReference<Thread>();
        var agent = agent(Role.COLLECTOR,(req,token)-> {
            if (req.context().id().equals(id)) {
                worker.set(Thread.currentThread());
                entered.countDown();
                while (release.getCount()>0) {
                    try { release.await(); } catch (InterruptedException ignored) { ignoredInterrupt.countDown(); }
                }
            }
            return success(req);
        });
        var history = new ExecutionHistory(db,new Snapshots(new ObjectMapper().findAndRegisterModules()),codes);
        var engine = new StagedEngine(runs,new AgentRegistry(List.of(agent)),history,new AgentCapacity(2,1,1));
        var cancel = new AtomicBoolean();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var task = pool.submit(()->engine.execute(plan(collect),cancel::get));
            try {
                await(entered);
                cancel.set(true);
                await(ignoredInterrupt);
                assertEquals(CANCELLED,task.get(3,TimeUnit.SECONDS).status());
                var other = engine.execute(staged(fresh(context.deadline()),collect),()->false);
                assertEquals(FAILED,other.status());
                assertEquals(Failure.BUSY,other.failure());
            } finally { release.countDown(); }
        }
        assertTrue(worker.get().join(Duration.ofSeconds(3)));
        assertEquals(COMPLETED,engine.execute(staged(fresh(context.deadline()),collect),()->false).status());
        assertTrue(runs.snapshot(id).items().isEmpty());
        assertEquals(Status.CANCELLED,runs.history(id).getFirst().status());
    }

    @Test void investigationDeadlineCancelsSiblingsAndNeverStartsDependentStage() {
        var deadline = Instant.now().plusSeconds(1).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var scope = fresh(deadline);
        var step = new Step(Role.COLLECTOR,observe,new Budget(deadline,1));
        var calls = new AtomicInteger();
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)-> {
            calls.incrementAndGet();
            return block(req,token);
        }));
        var plan = new StagedPlan(request,scope,List.of(new Stage(List.of(step,step)),new Stage(List.of(step))));
        assertEquals(TIMED_OUT,engine.execute(plan,()->false).status());
        assertEquals(2,calls.get());
        assertEquals(2,runs.history(scope.id()).size());
        assertTrue(runs.history(scope.id()).stream().allMatch(r->r.status()==Status.TIMEOUT));
    }

    @Test void parallelRenewalAndOwnershipFence() throws Exception {
        var owner = store(1);
        var started = new CountDownLatch(2);
        var exited = new CountDownLatch(2);
        var engine = engine(owner,agent(Role.COLLECTOR,(req,token)-> {
            started.countDown();
            try { return block(req,token); } finally { exited.countDown(); }
        }));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var task = pool.submit(()->engine.execute(staged(context,collect,collect),()->false));
            try {
                await(started);
                var lease = runs.get(id).leaseUntil();
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(4))
                        .until(()->runs.get(id).leaseUntil().isAfter(lease.plusSeconds(1)));
                owner.finish(id,CANCELLED,Failure.CANCELLED);
                assertEquals(CANCELLED,task.get(3,TimeUnit.SECONDS).status());
                await(exited);
                assertTrue(runs.history(id).isEmpty());
            } finally { task.cancel(true); }
        }
    }

    @Test void shutdownDrainsWorkersAndClosesAdmission() throws Exception {
        var entered = new CountDownLatch(2);
        var exited = new CountDownLatch(2);
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)-> {
            entered.countDown();
            try { return block(req,token); } finally { exited.countDown(); }
        }));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var task = pool.submit(()->engine.execute(staged(context,collect,collect),()->false));
            try { await(entered); } finally { engine.close(); }
            assertEquals(CANCELLED,task.get(3,TimeUnit.SECONDS).status());
            assertEquals(0,exited.getCount());
            assertThrows(Busy.class,()->engine.execute(plan(collect),()->false));
            assertTrue(runs.snapshot(id).items().isEmpty());
        }
    }

    @Test void waitingForALocalSlotConsumesTheOriginalBudget() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var collector = agent(Role.COLLECTOR,(req,token)-> {
            calls.incrementAndGet();
            entered.countDown();
            await(release);
            return success(req);
        });
        var history = new ExecutionHistory(db,new Snapshots(new ObjectMapper().findAndRegisterModules()),codes);
        var engine = new StagedEngine(runs,new AgentRegistry(List.of(collector)),history,new AgentCapacity(1,1,1));
        var deadline = Instant.now().plusMillis(600);
        var second = new Step(Role.COLLECTOR,observe,new Budget(deadline,1));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var task = pool.submit(()->engine.execute(staged(context,collect,second),()->false));
            try {
                await(entered);
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(2)).until(()->Instant.now().isAfter(deadline));
            } finally { release.countDown(); }
            assertEquals(PARTIAL,task.get(3,TimeUnit.SECONDS).status());
        }
        assertEquals(1,calls.get());
        assertEquals(Status.TIMEOUT,runs.history(id).getLast().status());
    }

    @Test void callerInterruptIsRestoredAndWorkersAreCancelled() throws Exception {
        var entered = new CountDownLatch(2);
        var exited = new CountDownLatch(2);
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)-> {
            entered.countDown();
            try { return block(req,token); } finally { exited.countDown(); }
        }));
        var restored = new AtomicBoolean();
        var caller = Thread.startVirtualThread(()-> {
            engine.execute(staged(context,collect,collect),()->false);
            restored.set(Thread.currentThread().isInterrupted());
        });
        try { await(entered); } finally { caller.interrupt(); }
        assertTrue(caller.join(Duration.ofSeconds(4)));
        await(exited);
        assertTrue(restored.get());
        assertEquals(CANCELLED,runs.get(id).status());
        assertTrue(runs.history(id).stream().allMatch(r->r.status()==Status.CANCELLED));
    }

    @Test void collidingSiblingIdsAreResolvedInDeclaredOrder() {
        var evidenceId = UUID.randomUUID();
        var secondReady = new CountDownLatch(1);
        var engine = engine(runs,agent(Role.COLLECTOR,(req,token)-> {
            int index = req.budget().maxOutputs();
            var p = new Evidence.Provenance(req.attempt(),service,"observe",now,now);
            var value = new Evidence.Measurement(BigDecimal.valueOf(index),"items");
            var item = new Evidence(evidenceId,p,"count",value);
            if (index==1) await(secondReady); else secondReady.countDown();
            return new Result(req,Status.SUCCESS,Failure.NONE,Duration.ZERO,List.of(item));
        }));
        var first = new Step(Role.COLLECTOR,observe,new Budget(context.deadline(),1));
        var outcome = engine.execute(staged(context,first,collect),()->false);
        assertEquals(PARTIAL,outcome.status());
        assertEquals(Failure.INVALID_OUTPUT,outcome.failure());
        assertEquals(new Evidence.Measurement(BigDecimal.ONE,"items"),runs.snapshot(id).items().get(evidenceId).value());
        assertEquals(Failure.INVALID_OUTPUT,runs.history(id).getLast().failure());
    }
}
