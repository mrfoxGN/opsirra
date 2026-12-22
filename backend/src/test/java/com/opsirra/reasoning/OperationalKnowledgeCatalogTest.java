package com.opsirra.reasoning;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsirra.ai.Agent;
import com.opsirra.ai.internal.InferenceFixture;
import com.opsirra.investigation.EvidenceSnapshot;
import com.opsirra.reasoning.OperationalKnowledgeCatalog.Rule;
import com.opsirra.reasoning.Reasoning.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static com.opsirra.reasoning.OperationalKnowledgeCatalog.STANDARD;
import static com.opsirra.reasoning.Reasoning.Cause.*;
import static com.opsirra.reasoning.Reasoning.Collector.*;
import static com.opsirra.reasoning.Reasoning.Recommendation.*;
import static org.junit.jupiter.api.Assertions.*;

class OperationalKnowledgeCatalogTest {
    private final InferenceFixture model = new InferenceFixture();
    private final Scenario sample = new Scenario(model,"SERVICE_DOWN","catalog");
    private final String down = sample.add(METRICS,"availability_ratio","0.10","ratio");
    private final String lock = sample.add(DATABASE,"mysql.innodb_row_lock_current_waits","7","GAUGE.COUNT");
    private final Candidate service = new Candidate(SERVICE_UNAVAILABLE,Confidence.MEDIUM,List.of(down),List.of());
    private final Candidate database = new Candidate(LOCK_CONTENTION,Confidence.LOW,List.of(lock),List.of());
    private final Analysis diagnosis = new Analysis(Sufficiency.SUFFICIENT,List.of(service,database),
            List.of(),List.of(),List.of());
    private final EvidenceSnapshot snapshot = EvidenceSnapshot.aggregate(sample.scope.id(),sample.history);
    private final ObjectMapper json = new ObjectMapper();

    @AfterEach void close() throws Exception { model.close(); }

    private Selection choose(Cause cause,Recommendation action,String id) {
        return new Selection(cause,action,List.of(id));
    }

    @Test void assemblyPreservesModelPriorityAndRechecksEveryCitation() throws Exception {
        sample.analysis = diagnosis;
        var choices = new ActionPlan(List.of(choose(LOCK_CONTENTION,REVIEW_LOCKS,lock),
                choose(SERVICE_UNAVAILABLE,REVIEW_SERVICE_HEALTH,down)));
        model.response = json.writeValueAsString(choices);
        var result = sample.run(Advice.class);
        assertEquals(Agent.Status.SUCCESS,result.status());
        var draft = (Advice)result.value();
        assertEquals(List.of(LOCK_CONTENTION,SERVICE_UNAVAILABLE),draft.priorities().stream().map(Suggestion::cause).toList());
        assertEquals(Benefit.REDUCE_CONTENTION,draft.priorities().getFirst().benefit());
        assertEquals(Check.RECHECK_AVAILABILITY,draft.priorities().getLast().verification());
        assertTrue(STANDARD.violations(draft,diagnosis,snapshot).isEmpty());
        sample.advice = draft;
        model.response = json.writeValueAsString(new Review(Disposition.ACCEPT,List.of(),List.of(lock)));
        assertEquals(Agent.Status.INVALID_OUTPUT,sample.run(Review.class).status());
        model.response = json.writeValueAsString(new Review(Disposition.REVISE,List.of(Issue.UNSAFE_ADVICE),List.of(lock)));
        var dissent = sample.run(Review.class);
        assertEquals(Agent.Status.SUCCESS,dissent.status());
        assertEquals(Disposition.REVISE,((Review)dissent.value()).verdict());
        model.response = json.writeValueAsString(choices);
        assertEquals(Agent.Status.INVALID_OUTPUT,sample.run(Advice.class).status());
    }

    @Test void catalogRejectsCrossCauseAndUnsupportedOrDuplicateActions() {
        for (var invalid : List.of(choose(SERVICE_UNAVAILABLE,REVIEW_LOCKS,down),
                choose(LOCK_CONTENTION,REVIEW_LOCKS,down),choose(HTTP_ERRORS,REVIEW_ERROR_RATE,lock),
                choose(LOCK_CONTENTION,ESCALATE_TO_OPERATOR,UUID.randomUUID().toString())))
            assertTrue(STANDARD.assemble(new ActionPlan(List.of(invalid)),diagnosis,snapshot).isEmpty());
        assertThrows(IllegalArgumentException.class,()->choose(HTTP_ERRORS,INSUFFICIENT_EVIDENCE,lock));
        assertThrows(IllegalArgumentException.class,()->new ActionPlan(List.of(
                choose(SERVICE_UNAVAILABLE,ESCALATE_TO_OPERATOR,down),choose(LOCK_CONTENTION,ESCALATE_TO_OPERATOR,lock))));
    }

    @Test void validLegacyRecordRemainsReadableButInvalidCombinationsAreNeverApproved() throws Exception {
        var legacy = """
                {"priorities":[{"cause":"LOCK_CONTENTION","action":"REVIEW_LOCKS","benefit":"REDUCE_ERRORS",
                "risk":"SERVICE_DISRUPTION","prerequisite":"VERIFIED_BACKUP","verification":"RECHECK_ERROR_RATE",
                "evidenceIds":["%s"]}]}""".formatted(lock);
        sample.advice = json.readValue(legacy,Advice.class);
        assertEquals(json.readTree(legacy),json.valueToTree(sample.advice));
        assertEquals(Set.of(Issue.UNSUPPORTED_CLAIM,Issue.UNSAFE_ADVICE,Issue.MISSING_VERIFICATION),
                STANDARD.violations(sample.advice,diagnosis,snapshot));
        sample.analysis = diagnosis;
        model.response = json.writeValueAsString(new Review(Disposition.ACCEPT,List.of(),List.of(lock)));
        assertEquals(Agent.Status.INVALID_OUTPUT,sample.run(Review.class).status());
        assertFalse(model.schema.toString().contains("ACCEPT"));
    }

    @Test void extensionsAreImmutableAndCannotReplaceAnExistingPair() {
        var rule = new Rule(REVIEW_SERVICE_HEALTH,LOCK_CONTENTION,Benefit.CLARIFY_CAUSE,
                Risk.DELAYED_RECOVERY,Risk.FALSE_POSITIVE,Prerequisite.READ_ONLY_ACCESS,Check.RECHECK_DATABASE);
        var extended = STANDARD.with(rule);
        assertFalse(STANDARD.actions(LOCK_CONTENTION).contains(REVIEW_SERVICE_HEALTH));
        assertTrue(extended.actions(LOCK_CONTENTION).contains(REVIEW_SERVICE_HEALTH));
        assertThrows(UnsupportedOperationException.class,()->extended.actions(LOCK_CONTENTION).clear());
        assertThrows(IllegalArgumentException.class,()->extended.with(rule));
        var plan = new ActionPlan(List.of(choose(LOCK_CONTENTION,REVIEW_SERVICE_HEALTH,lock)));
        assertTrue(STANDARD.assemble(plan,diagnosis,snapshot).isEmpty());
        var draft = extended.assemble(plan,diagnosis,snapshot).orElseThrow();
        assertEquals(Benefit.CLARIFY_CAUSE,draft.priorities().getFirst().benefit());
        assertTrue(extended.violations(draft,diagnosis,snapshot).isEmpty());
    }

    @Test void confidenceCannotBeInflatedToChangeOperationalRisk() {
        var forged = new Candidate(SERVICE_UNAVAILABLE,Confidence.HIGH,List.of(down),List.of());
        var assessment = new Analysis(Sufficiency.SUFFICIENT,List.of(forged),List.of(),List.of(),List.of());
        var plan = new ActionPlan(List.of(choose(SERVICE_UNAVAILABLE,REVIEW_SERVICE_HEALTH,down)));
        assertTrue(STANDARD.assemble(plan,assessment,snapshot).isEmpty());
    }
}
