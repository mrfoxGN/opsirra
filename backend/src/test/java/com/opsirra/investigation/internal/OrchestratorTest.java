package com.opsirra.investigation.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsirra.ai.Agent;
import com.opsirra.ai.StructuredModel;
import com.opsirra.incident.Incidents;
import com.opsirra.investigation.*;
import com.opsirra.investigation.Execution.*;
import com.opsirra.investigation.InvestigationAgent.*;
import com.opsirra.investigation.Investigations.Recorded;
import com.opsirra.investigation.Investigations.Run;
import com.opsirra.reasoning.*;
import com.opsirra.reasoning.Reasoning.*;
import com.opsirra.shared.Snapshots;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
import org.junit.jupiter.api.*;
import static com.opsirra.investigation.Investigations.Status.*;
import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrchestratorTest {
    static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    static final Set<Collector> ALL = EnumSet.allOf(Collector.class);
    final Instant now = Instant.now();
    final Investigation context = new Investigation(new Investigation.Id(randomUUID()),randomUUID(),randomUUID(),
            randomUUID(),"lab",now.minusSeconds(60),now,now.plusSeconds(300));
    final UUID request = randomUUID();
    final InvestigationStore store = mock(InvestigationStore.class);
    final List<Recorded> records = new ArrayList<>();
    final Model model = new Model();
    final AtomicBoolean cancelled = new AtomicBoolean();
    final StagedEngine engine;
    boolean includeRatios;
    boolean databaseEligible = true;
    CountDownLatch barrier = new CountDownLatch(0);

    static class Model implements StructuredModel {
        final List<JsonNode> prompts = new ArrayList<>();
        Agent.Status status = Agent.Status.SUCCESS;
        Function<JsonNode,CollectionDecision> answer = data -> finish(data);

        public <T extends Record> Agent.Result<T> generate(Agent.Context context, String instructions, String data,
                Class<T> type, Predicate<T> valid, BooleanSupplier cancelled) {
            assertEquals(CollectionDecision.class,type);
            JsonNode input;
            try { input = JSON.readTree(data); }
            catch (Exception invalid) { throw new AssertionError(invalid); }
            assertTrue(data.length() <= 3400);
            prompts.add(input);
            // Deliberately skip the supplied predicate to exercise Java's post-inference authorization.
            var proposal = status == Agent.Status.SUCCESS ? type.cast(answer.apply(input)) : null;
            return new Agent.Result<>(status,proposal,"fixture",0);
        }
    }

    static CollectionDecision choose(Action... actions) { return new CollectionDecision(List.of(actions),List.of()); }

    static CollectionDecision finish(JsonNode data) {
        var evidence = data.get("evidence");
        return new CollectionDecision(List.of(Action.FINISH),evidence.isEmpty() ? List.of()
                : List.of(evidence.get(0).get("id").asText()));
    }

    static Incidents.IncidentOpened incident(Investigation context, String type) {
        return new Incidents.IncidentOpened(context.incidentId(),new Incidents.Scope(randomUUID(),
                context.serviceId(),"shop",context.environment(),type,Incidents.Severity.HIGH),context.windowEnd());
    }

    OrchestratorTest() {
        when(store.create(request,context)).thenReturn(run(PENDING,Failure.NONE));
        when(store.start(context.id())).thenReturn(run(RUNNING,Failure.NONE));
        when(store.renewalInterval()).thenReturn(Duration.ofMillis(20));
        when(store.history(context.id())).thenAnswer(call -> List.copyOf(records));
        when(store.finish(eq(context.id()),any(),any())).thenAnswer(call -> run(call.getArgument(1),call.getArgument(2)));
        doAnswer(call -> {
            Result result = call.getArgument(0);
            records.add(new Recorded(result.request().attempt(),result.status(),result.failure(),result.elapsed(),
                    now,result.outputs().stream().map(Evidence.class::cast).toList()));
            return null;
        }).when(store).record(any());
        var history = new ExecutionHistory(null,new Snapshots(JSON),Set.of("metrics","logs","database","1","sample","UP","ratio","availability_ratio","error_ratio"));
        engine = new StagedEngine(store,new AgentRegistry(List.of(collector("metrics"),collector("logs"),collector("database"))),
                history,new AgentCapacity(1,3,3));
    }

    @AfterEach void close() { engine.close(); }

    Run run(Investigations.Status status, Failure failure) {
        return new Run(request,context,status,failure,now,now,now,null);
    }

    InvestigationAgent collector(String name) {
        return new InvestigationAgent() {
            public boolean eligible(Investigation scope) { return !name.equals("database") || databaseEligible; }
            public Metadata metadata() { return new Metadata(new Id(name),"1",Role.COLLECTOR,Set.of(new Capability(name))); }
            public Result execute(Request req, Cancellation token) {
                assertEquals(context,req.context());
                barrier.countDown();
                try { assertTrue(barrier.await(2,TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                var origin = new Evidence.Provenance(req.attempt(),randomUUID(),"sample",now,now);
                if (includeRatios && name.equals("metrics")) {
                    var ratio = new Evidence.Measurement(new java.math.BigDecimal("0.4"),"ratio");
                    return new Result(req,Status.SUCCESS,Failure.NONE,Duration.ZERO,List.of(
                            new Evidence(randomUUID(),origin,"availability_ratio",ratio),
                            new Evidence(randomUUID(),origin,"error_ratio",ratio)));
                }
                var item = new Evidence(randomUUID(),origin,"sample",new Evidence.State("UP"));
                return new Result(req,Status.SUCCESS,Failure.NONE,Duration.ZERO,List.of(item));
            }
        };
    }

    Run execute(String type, Set<Collector> allowed, int maxCalls) {
        var orchestrator = new Orchestrator(engine,new ReasoningService(model,3,maxCalls,120));
        return orchestrator.execute(request,context,incident(context,type),allowed,cancelled::get);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"SERVICE_AVAILABILITY,metrics","HTTP_5XX_RATE,logs"})
    void incidentDeterminesPlan(String type, String expected) {
        model.answer = data -> data.get("outcomes").isEmpty()
                ? choose(data.get("incidentType").asText().equals("SERVICE_AVAILABILITY") ? Action.METRICS : Action.LOGS)
                : finish(data);
        assertEquals(COMPLETED,execute(type,ALL,8).status());
        assertEquals(expected,records.getFirst().attempt().capability().value());
        var first = model.prompts.getFirst();
        assertEquals(context.incidentId().toString(),first.get("incidentId").asText());
        assertEquals(context.serviceId().toString(),first.get("serviceId").asText());
        assertEquals("lab",first.get("environment").asText());
        assertEquals(context.windowStart().toString(),first.get("windowStart").asText());
        assertEquals(3,first.at("/remaining/rounds").asInt());
        assertEquals(2,model.prompts.getLast().at("/remaining/rounds").asInt());
        assertEquals(6,model.prompts.getLast().at("/remaining/callsAfterThis").asInt());
        verify(store).start(context.id());
        verify(store).finish(context.id(),COMPLETED,Failure.NONE);
    }

    @Test void parallelFirstRoundThenAdditionalEvidence() {
        barrier = new CountDownLatch(2);
        model.answer = data -> switch (data.get("outcomes").size()) {
            case 0 -> choose(Action.LOGS,Action.METRICS);
            case 2 -> new CollectionDecision(List.of(Action.DATABASE),List.of(data.at("/evidence/0/id").asText()));
            default -> finish(data);
        };
        assertEquals(COMPLETED,execute("HTTP_5XX_RATE",ALL,8).status());
        assertEquals(List.of("logs","metrics","database"),records.stream().map(r->r.attempt().capability().value()).toList());
        assertEquals(3,model.prompts.size());
        assertEquals(2,model.prompts.get(1).get("evidence").size());
        assertEquals("DATABASE",model.prompts.get(1).at("/availableCollectors/0").asText());
        assertTrue(model.prompts.getLast().get("availableCollectors").isEmpty());
        assertEquals(3,model.prompts.getLast().get("evidence").size());
    }

    @Test void rejectsEntireUnauthorizedRound() {
        model.answer = data -> choose(Action.METRICS,Action.DATABASE);
        assertEquals(Failure.INVALID_OUTPUT,execute("HTTP_5XX_RATE",Set.of(Collector.METRICS),8).failure());
        assertTrue(records.isEmpty());
        assertThrows(IllegalArgumentException.class,()->choose(Action.LOGS,Action.LOGS));
        assertThrows(IllegalArgumentException.class,()->choose(Action.FINISH,Action.LOGS));
    }

    @Test void rejectsFabricatedReferences() {
        model.answer = data -> new CollectionDecision(List.of(Action.LOGS),List.of(randomUUID().toString()));
        assertEquals(Failure.INVALID_OUTPUT,execute("HTTP_5XX_RATE",ALL,8).failure());
        assertTrue(records.isEmpty());
    }

    @Test void repeatedSelectionCannotLoop() {
        model.answer = data -> choose(Action.DATABASE);
        var result = execute("HTTP_5XX_RATE",ALL,8);
        assertEquals(PARTIAL,result.status());
        assertEquals(Failure.INVALID_OUTPUT,result.failure());
        assertEquals(1,records.size());
        assertEquals(2,model.prompts.size());
    }

    @Test void exhaustedCallsRetainPriorCollection() {
        model.answer = data -> choose(Action.LOGS);
        var result = execute("HTTP_5XX_RATE",ALL,1);
        assertEquals(PARTIAL,result.status());
        assertEquals(Failure.LIMIT,result.failure());
        assertEquals(1,model.prompts.size());
    }

    @Test void earlyFinishRejectedWhenCollectorsAreAvailable() {
        var result = execute("HTTP_5XX_RATE",ALL,8);
        assertEquals(FAILED,result.status());
        assertEquals(Failure.INVALID_OUTPUT,result.failure());
        assertTrue(records.isEmpty());
    }

    @Test void earlyFinishCannotSucceedWithoutEvidence() {
        var result = execute("HTTP_5XX_RATE",Set.of(),8);
        assertEquals(FAILED,result.status());
        assertEquals(Failure.UNAVAILABLE,result.failure());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"AI_DISABLED,FAILED,UNAVAILABLE","UNAVAILABLE,FAILED,UNAVAILABLE",
            "INVALID_OUTPUT,FAILED,INVALID_OUTPUT","TIMEOUT,TIMED_OUT,DEADLINE"})
    void inferenceFailures(Agent.Status status, Investigations.Status expected, Failure failure) {
        model.status = status;
        var result = execute("HTTP_5XX_RATE",ALL,8);
        assertEquals(expected,result.status());
        assertEquals(failure,result.failure());
        assertEquals(1,model.prompts.size());
        assertTrue(records.isEmpty());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"7,true,6,PARTIAL,LIMIT","8,true,8,PARTIAL,INVALID_OUTPUT","8,false,8,COMPLETED,NONE"})
    void constrainedReplanningAndOneRevision(int maxCalls,boolean repeat,int expectedCalls,
                                             Investigations.Status status,Failure failure) {
        includeRatios = true;
        var scripted = new WorkflowModel();
        scripted.more = scripted.reject = true;
        scripted.alwaysReject = repeat;
        var orchestrator = new Orchestrator(engine,new ReasoningService(scripted,3,maxCalls,120));
        var result = orchestrator.investigate(request,context,incident(context,"HTTP_5XX_RATE"),ALL,()->false);
        assertEquals(expectedCalls,scripted.calls);
        assertEquals(status,result.status());
        assertEquals(failure,result.failure());
        assertEquals(2,records.size());
        assertEquals("DATABASE",scripted.inputs.get(2).at("/availableCollectors/0").asText());
    }

    @Test void incidentScopeCannotBeSubstituted() {
        var event = new Incidents.IncidentOpened(context.incidentId(),new Incidents.Scope(randomUUID(),
                context.serviceId(),"shop","prod","HTTP_5XX_RATE",Incidents.Severity.HIGH),now);
        var orchestrator = new Orchestrator(engine,new ReasoningService(model,3,8,120));
        assertThrows(IllegalArgumentException.class,()->orchestrator.execute(request,context,event,ALL,()->false));
        verify(store,never()).create(any(),any());
        assertTrue(model.prompts.isEmpty());
    }

    @Test void investigationDeadlineFencesLatePlanningWhileRenewingClaim() {
        var end = Instant.now().plusMillis(450);
        var shortRun = new Investigation(context.id(),context.correlationId(),context.incidentId(),context.serviceId(),
                context.environment(),context.windowStart(),context.windowEnd(),end);
        when(store.create(request,shortRun)).thenReturn(new Run(request,shortRun,PENDING,Failure.NONE,now,null,null,null));
        when(store.start(context.id())).thenReturn(new Run(request,shortRun,RUNNING,Failure.NONE,now,now,null,end));
        model.answer = data -> {
            try { Thread.sleep(5000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return choose(Action.LOGS);
        };
        var orchestrator = new Orchestrator(engine,new ReasoningService(model,3,8,120));
        var result = orchestrator.execute(request,shortRun,incident(shortRun,"HTTP_5XX_RATE"),ALL,()->false);
        assertEquals(TIMED_OUT,result.status());
        verify(store,atLeast(2)).renew(context.id());
        assertTrue(records.isEmpty());
    }

    @Test void cancellationFencesLateDecision() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        model.answer = data -> {
            started.countDown();
            try { Thread.sleep(5000); }
            catch (InterruptedException e) { interrupted.countDown(); }
            return choose(Action.LOGS);
        };
        var pending = CompletableFuture.supplyAsync(()->execute("HTTP_5XX_RATE",ALL,8));
        assertTrue(started.await(2,TimeUnit.SECONDS));
        cancelled.set(true);
        assertEquals(CANCELLED,pending.get(2,TimeUnit.SECONDS).status());
        assertTrue(interrupted.await(1,TimeUnit.SECONDS));
        assertTrue(records.isEmpty());
    }

    @Test void ineligibleDatabaseExcludedBeforeSelection() {
        databaseEligible = false;
        model.answer = data -> choose(Action.DATABASE);
        execute("HTTP_5XX_RATE",ALL,8);
        var offered = model.prompts.getFirst().get("availableCollectors");
        assertEquals(2,offered.size());
        assertFalse(offered.toString().contains("DATABASE"));
        assertTrue(records.isEmpty());
    }
}
