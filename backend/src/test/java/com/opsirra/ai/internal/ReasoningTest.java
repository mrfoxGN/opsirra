package com.opsirra.ai.internal;

import com.opsirra.ai.Agent;
import com.opsirra.investigation.*;
import com.opsirra.reasoning.Reasoning;
import com.opsirra.reasoning.Reasoning.*;
import com.opsirra.reasoning.ReasoningService;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static com.opsirra.ai.Agent.Status.*;
import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class ReasoningTest {
    final Instant now = Instant.now();
    final Investigation investigation = new Investigation(new Investigation.Id(randomUUID()), randomUUID(),
            randomUUID(), randomUUID(), "lab", now.minusSeconds(60), now, now.plusSeconds(300));
    final UUID id = randomUUID();
    final AtomicInteger calls = new AtomicInteger();
    final AtomicBoolean cancelled = new AtomicBoolean();
    final Set<Collector> allowed = Set.of(Collector.METRICS, Collector.LOGS);
    final AiConfiguration.Settings settings = new AiConfiguration.Settings(true,"ollama","probe:1",
            "http://127.0.0.1:11434",100,5000,4096,2048,1,0,"http");
    volatile String response;
    final Execution execution = new Execution(settings, (instructions,data,schema) -> {
        calls.incrementAndGet();
        assertTrue(data.contains(id.toString()));
        return response;
    });
    final ReasoningService service = new ReasoningService(execution,3,8,120);
    final EvidenceSnapshot snapshot = snapshot();

    private EvidenceSnapshot snapshot() {
        var capability = new InvestigationAgent.Capability("metrics");
        var metadata = new InvestigationAgent.Metadata(new InvestigationAgent.Id("metrics"),"1",
                InvestigationAgent.Role.COLLECTOR,Set.of(capability));
        var attempt = new com.opsirra.investigation.Execution.Attempt(randomUUID(),investigation.id(),metadata,capability);
        var origin = new Evidence.Provenance(attempt,randomUUID(),"UP",now,now);
        var evidence = new Evidence(id,origin,"available_targets",new Evidence.Measurement(java.math.BigDecimal.ZERO,"count"));
        return new EvidenceSnapshot(investigation.id(),Map.of(id,evidence),new EvidenceSnapshot.Omissions(0,0,0));
    }

    @AfterEach void close() throws Exception { execution.close(); }

    private <T extends Record & Reasoning> Agent.Result<T> propose(Class<T> type, String json) {
        response = json.replace("ID_HERE",id.toString());
        return service.propose(investigation,snapshot,allowed,type,cancelled::get);
    }

    @Test void typedProposalsAndExplicitInsufficiency() {
        var diagnosis = propose(Diagnosis.class, """
                {"assessment":"HYPOTHESES","hypotheses":[
                {"cause":"SERVICE_UNAVAILABLE","evidenceIds":["ID_HERE"]},
                {"cause":"HTTP_ERRORS","evidenceIds":["ID_HERE"]}]}""").value();
        assertEquals(Cause.SERVICE_UNAVAILABLE,diagnosis.hypotheses().getFirst().cause());
        assertThrows(UnsupportedOperationException.class,()->diagnosis.hypotheses().clear());
        assertThrows(UnsupportedOperationException.class,()->diagnosis.hypotheses().getFirst().evidenceIds().clear());
        assertEquals(Verdict.CONFIRMED,propose(Validation.class, """
                {"cause":"SERVICE_UNAVAILABLE","verdict":"CONFIRMED","evidenceIds":["ID_HERE"]}""").value().verdict());
        assertEquals(SUCCESS,propose(Resolution.class, """
                {"recommendation":"REVIEW_SERVICE_HEALTH","evidenceIds":["ID_HERE"]}""").status());
        assertEquals(Assessment.INSUFFICIENT_EVIDENCE,propose(Diagnosis.class, """
                {"assessment":"INSUFFICIENT_EVIDENCE","hypotheses":[]}""").value().assessment());
        assertEquals(SUCCESS,propose(AdditionalEvidence.class, """
                {"collector":"LOGS","gap":"LOG_INDICATORS"}""").status());
        assertEquals(Action.FINISH,propose(Decision.class,"{\"action\":\"FINISH\"}").value().action());
        assertEquals(BUDGET_EXHAUSTED,propose(Decision.class,"{}").status());
        assertEquals(6,calls.get());
    }

    @Test void collectionSchemaRejectsScopeOverridesAndDuplicateActions() {
        var ai = new Agent.Context(randomUUID(),randomUUID(),randomUUID(),now.plusSeconds(30),Set.of());
        for (String fields : List.of("\"environment\":\"prod\",", "\"serviceId\":\"other\",",
                "\"command\":\"shell\",")) {
            response = "{" + fields + "\"actions\":[\"LOGS\"],\"evidenceIds\":[]}";
            assertEquals(INVALID_OUTPUT,execution.generate(ai,"plan",id.toString(),CollectionDecision.class,r->true).status());
        }
        response = """
                {"actions":["METRICS","METRICS"],"evidenceIds":[]}""";
        assertEquals(INVALID_OUTPUT,execution.generate(ai,"plan",id.toString(),CollectionDecision.class,r->true).status());
        response = """
                {"actions":["METRICS","LOGS"],"evidenceIds":[]}""";
        assertEquals(SUCCESS,execution.generate(ai,"plan",id.toString(),CollectionDecision.class,r->true).status());
    }

    @Test void workflowSchemasRejectCommandsAndInconsistentClaims() {
        var ai = new Agent.Context(randomUUID(),randomUUID(),randomUUID(),now.plusSeconds(30),Set.of(id.toString()));
        response = """
                {"sufficiency":"SUFFICIENT","ranked":[{"cause":"HTTP_ERRORS","confidence":"HIGH",
                "support":["%s"],"against":["%s"]}],"correlation":[],"request":[],"unknown":[]}""".formatted(id,id);
        assertEquals(INVALID_OUTPUT,execution.generate(ai,"analyze",id.toString(),Analysis.class,r->true).status());
        response = """
                {"priorities":[{"action":"REVIEW_ERROR_RATE","cause":"HTTP_ERRORS","benefit":"REDUCE_ERRORS",
                "risk":"FALSE_POSITIVE","prerequisite":"READ_ONLY_ACCESS","verification":"RECHECK_ERROR_RATE",
                "evidenceIds":["%s"]}]}""".formatted(id);
        assertEquals(SUCCESS,execution.generate(ai,"advise",id.toString(),Advice.class,r->true).status());
        var valid = response;
        for (var text : List.of("SELECT 1","sh -c example","https://invalid","password=secret")) {
            response = valid.replace("REVIEW_ERROR_RATE",text);
            assertEquals(INVALID_OUTPUT,execution.generate(ai,"advise",id.toString(),Advice.class,r->true).status());
        }
        response = """
                {"verdict":"ACCEPT","issues":["UNSAFE_ADVICE"],"evidenceIds":["%s"]}""".formatted(id);
        assertEquals(INVALID_OUTPUT,execution.generate(ai,"review",id.toString(),Review.class,r->true).status());
        response = """
                {"verdict":"SUCCEEDED","issues":[],"evidenceIds":["%s"]}""".formatted(id);
        assertEquals(INVALID_OUTPUT,execution.generate(ai,"review",id.toString(),Review.class,r->true).status());
    }

    @Test void strictWireFormatAndSize() {
        for (var json : List.of("{","{\"action\":0}","{\"action\":\"SQL\"}","{\"action\":\" LOGS \"}",
                "{\"action\":\"LOGS\",\"url\":\"http://invalid\"}","{\"action\":\"LOGS\"}{}",
                "{\"action\":\"LOGS\",\"action\":\"METRICS\"}"))
            assertEquals(INVALID_OUTPUT,propose(Decision.class,json).status());
        assertEquals(OUTPUT_TOO_LARGE,propose(Decision.class,"x".repeat(2049)).status());
        assertEquals(BUDGET_EXHAUSTED,propose(Decision.class,"{}").status());
        assertEquals(8,calls.get());
    }

    @Test void rejectsUnauthorizedActionsAndUnsupportedClaims() {
        assertEquals(INVALID_OUTPUT,propose(Decision.class,"{\"action\":\"DATABASE\"}").status());
        assertEquals(INVALID_OUTPUT,propose(AdditionalEvidence.class, """
                {"collector":"DATABASE","gap":"DATABASE_HEALTH"}""").status());
        assertEquals(INVALID_OUTPUT,propose(AdditionalEvidence.class, """
                {"collector":"LOGS","gap":"DATABASE_HEALTH"}""").status());
        assertEquals(INVALID_OUTPUT,propose(Diagnosis.class, """
                {"assessment":"HYPOTHESES","hypotheses":[{"cause":"HTTP_ERRORS","evidenceIds":["%s"]}]}"""
                .formatted(randomUUID())).status());
        assertEquals(INVALID_OUTPUT,propose(Validation.class, """
                {"cause":"HTTP_ERRORS","verdict":"CONFIRMED","evidenceIds":[]}""").status());
        assertEquals(INVALID_OUTPUT,propose(Resolution.class, """
                {"recommendation":"ESCALATE_TO_OPERATOR","evidenceIds":["ID_HERE","ID_HERE"]}""").status());
        assertEquals(INVALID_OUTPUT,propose(Diagnosis.class, """
                {"assessment":"HYPOTHESES","hypotheses":[{"cause":"HTTP_ERRORS","evidenceIds":["ID_HERE"],"confirmed":true}]}""").status());
        var foreign = EvidenceSnapshot.aggregate(new Investigation.Id(randomUUID()),List.of());
        assertThrows(IllegalArgumentException.class,()->service.propose(investigation,foreign,allowed,Decision.class,()->false));
        assertEquals(7,calls.get());
    }

    @Test void roundsAreSharedAcrossBothSelectionContracts() {
        assertEquals(SUCCESS,propose(AdditionalEvidence.class,"{\"collector\":\"METRICS\",\"gap\":\"ERROR_RATE\"}").status());
        for (int i=0;i<2;i++) assertEquals(SUCCESS,propose(Decision.class,"{\"action\":\"LOGS\"}").status());
        assertEquals(BUDGET_EXHAUSTED,propose(AdditionalEvidence.class,"{}").status());
        assertEquals(INVALID_OUTPUT,propose(Decision.class,"{\"action\":\"METRICS\"}").status());
        assertEquals(SUCCESS,propose(Decision.class,"{\"action\":\"FINISH\"}").status());
        assertEquals(5,calls.get());
    }

    @Test void cannotCiteObservationsOmittedFromThePrompt() throws Exception {
        var items = new LinkedHashMap<>(snapshot.items());
        var sample = items.get(id);
        var producer = sample.provenance().producer();
        for (int index=1;index<=16;index++) {
            var at = now.plusMillis(index);
            var p = new Evidence.Provenance(producer,randomUUID(),"UP",at,at);
            var item = new Evidence(randomUUID(),p,sample.key(),sample.value());
            items.put(item.id(),item);
        }
        var all = new EvidenceSnapshot(investigation.id(),items,new EvidenceSnapshot.Omissions(0,0,0));
        try (var bounded = new Execution(settings,(instructions,data,schema)-> {
            assertFalse(data.contains(id.toString()));
            assertTrue(data.contains("omitted"));
            return """
                    {"recommendation":"ESCALATE_TO_OPERATOR","evidenceIds":["%s"]}""".formatted(id);
        })) {
            var result = new ReasoningService(bounded,3,8,120)
                    .propose(investigation,all,allowed,Resolution.class,()->false);
            assertEquals(INVALID_OUTPUT,result.status());
        }
    }

    @Test void configurationCanTightenButCannotDisableSafetyBounds() {
        assertThrows(IllegalArgumentException.class,()->new ReasoningService(execution,4,8,120));
        assertThrows(IllegalArgumentException.class,()->new ReasoningService(execution,3,9,120));
        assertThrows(IllegalArgumentException.class,()->new ReasoningService(execution,3,8,121));
        var bounded = new ReasoningService(execution,1,1,10);
        response = "{";
        assertEquals(INVALID_OUTPUT,bounded.propose(investigation,snapshot,allowed,Decision.class,()->false).status());
        assertEquals(BUDGET_EXHAUSTED,bounded.propose(investigation,snapshot,allowed,Diagnosis.class,()->false).status());
        assertEquals(1,calls.get());
    }

    @Test void cancellationAndExpiryBeforeAdmission() {
        var expired = new Investigation(investigation.id(),randomUUID(),randomUUID(),randomUUID(),"lab",
                now.minusSeconds(60),now,now);
        assertEquals(TIMEOUT,service.propose(expired,snapshot,allowed,Decision.class,()->false).status());
        cancelled.set(true);
        assertEquals(CANCELLED,propose(Decision.class,"{}").status());
        cancelled.set(false);
        assertEquals(CANCELLED,propose(Decision.class,"{}").status());
        assertEquals(0,calls.get());
    }

    @Test void inFlightCancellationAndDeadlineInterruptSingleAttempt() throws Exception {
        for (boolean cancel : List.of(true,false)) {
            var started = new CountDownLatch(1);
            var interrupted = new CountDownLatch(1);
            cancelled.set(false);
            try (var model = new Execution(settings,(i,e,s)-> {
                calls.incrementAndGet();
                started.countDown();
                try { Thread.sleep(5000); }
                catch (InterruptedException stopped) { interrupted.countDown(); }
                return "{\"action\":\"FINISH\"}";
            })) {
                var bounded = new ReasoningService(model,1,2,cancel ? 10 : 1);
                var pending = CompletableFuture.supplyAsync(()->bounded.propose(investigation,snapshot,allowed,
                        Decision.class,cancelled::get));
                assertTrue(started.await(2,TimeUnit.SECONDS));
                assertEquals(BUSY,bounded.propose(investigation,snapshot,allowed,Decision.class,()->false).status());
                cancelled.set(cancel);
                assertEquals(cancel ? CANCELLED : TIMEOUT,pending.get(3,TimeUnit.SECONDS).status());
                assertTrue(interrupted.await(1,TimeUnit.SECONDS));
                assertEquals(cancel ? CANCELLED : TIMEOUT,
                        bounded.propose(investigation,snapshot,allowed,Decision.class,()->false).status());
            }
        }
        assertEquals(2,calls.get());
    }
}
