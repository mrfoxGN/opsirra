package com.opsirra.reasoning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsirra.ai.Agent;
import com.opsirra.ai.internal.InferenceFixture;
import com.opsirra.reasoning.Reasoning.*;
import com.opsirra.investigation.Evidence;
import com.opsirra.investigation.Investigations.Recorded;
import java.io.File;
import java.util.*;
import org.junit.jupiter.api.*;
import static com.opsirra.ai.Agent.Status.*;
import static com.opsirra.reasoning.Reasoning.Collector.*;
import static org.junit.jupiter.api.Assertions.*;

class GenerationTest {
    static final ObjectMapper JSON = new ObjectMapper();
    final InferenceFixture model = new InferenceFixture();
    final Scenario sample = new Scenario(model,"HTTP_5XX_RATE");
    final String foreign = UUID.randomUUID().toString();

    @AfterEach void close() throws Exception { model.close(); }

    private JsonNode check(Class<? extends Reasoning> phase, Object output, Agent.Status status) throws Exception {
        model.response = output instanceof String text ? text : JSON.writeValueAsString(output);
        var result = sample.run(phase);
        assertEquals(status,result.status());
        if (status != SUCCESS) assertNull(result.value());
        String proxy = System.getProperty("check.proxy");
        if (proxy != null) {
            // Optional cross-language check, synthetic wire data only, passed over stdin.
            var proc = new ProcessBuilder("python3","-B","-c","""
                    import sys,json,proxy
                    schema,data=json.load(sys.stdin)
                    request=dict(model=proxy.MODEL,stream=False,format=schema,options=proxy.OPTIONS,
                                 messages=[dict(role='system',content='fixture'),dict(role='user',content=data)])
                    assert proxy.validate(json.dumps(request).encode())['format']==schema
                    """).directory(new File(proxy)).inheritIO().redirectInput(ProcessBuilder.Redirect.PIPE).start();
            try (var stream = proc.getOutputStream()) { JSON.writeValue(stream,List.of(model.schema,model.input)); }
            assertEquals(0,proc.waitFor());
        }
        return JSON.valueToTree(model.schema);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(Collector.class)
    void singletonInitial(Collector only) throws Exception {
        sample.allowed = Set.of(only);
        var schema = check(CollectionDecision.class,new CollectionDecision(List.of(Action.valueOf(only.name())),List.of()),SUCCESS);
        assertEquals(List.of(only.name()),JSON.convertValue(schema.at("/properties/actions/items/enum"),List.class));
        assertEquals(1,schema.at("/properties/actions/minItems").intValue());
        assertEquals(1,schema.at("/properties/actions/maxItems").intValue());
        assertEquals(0,schema.at("/properties/evidenceIds/maxItems").intValue());
    }

    @Test void rejectsPrematureFinishDuplicateAndForeignIds() throws Exception {
        sample.allowed = Set.of(LOGS,METRICS);
        for (var action : List.of("FINISH","DATABASE","LOGS\",\"LOGS","LOGS\",\"FINISH")) {
            check(CollectionDecision.class,"{\"actions\":[\""+action+"\"],\"evidenceIds\":[]}",INVALID_OUTPUT);
        }
        check(CollectionDecision.class,new CollectionDecision(List.of(Action.LOGS),List.of(foreign)),INVALID_OUTPUT);
        var schema = check(CollectionDecision.class,new CollectionDecision(List.of(Action.LOGS),List.of()),SUCCESS);
        assertEquals(2,schema.at("/properties/actions/maxItems").intValue());
    }

    @Test void noCollectorsAndSubsequentFinish() throws Exception {
        sample.allowed = Set.of();
        var schema = check(CollectionDecision.class,new CollectionDecision(List.of(Action.FINISH),List.of()),SUCCESS);
        assertEquals("FINISH",schema.at("/properties/actions/items/enum/0").asText());
    }

    @Test void replanUsesOnlyRequestedRemainingCollectors() throws Exception {
        String id = sample.add(METRICS,"error_ratio","0.3","ratio");
        sample.analysis = new Analysis(Sufficiency.NEED_MORE,List.of(),List.of(),List.of(Gap.LOG_INDICATORS),List.of(LOGS));
        for (var action : List.of(Action.DATABASE,Action.METRICS))
            check(CollectionDecision.class,new CollectionDecision(List.of(action),List.of(id)),INVALID_OUTPUT);
        var schema = check(CollectionDecision.class,new CollectionDecision(List.of(Action.FINISH),List.of(id)),SUCCESS);
        assertEquals("LOGS",schema.at("/properties/actions/anyOf/0/items/enum/0").asText());
        assertEquals("FINISH",schema.at("/properties/actions/anyOf/1/items/enum/0").asText());
    }

    @Test void diagnosisRequiresVisibleDistinctSupportAndCompatibleGaps() throws Exception {
        String id = sample.add(METRICS,"error_ratio","0.3","ratio");
        String other = sample.add(LOGS,"error_indicators","0","count");
        var hypothesis = new Candidate(Cause.HTTP_ERRORS,Confidence.MEDIUM,List.of(id),List.of(other));
        var valid = new Analysis(Sufficiency.SUFFICIENT,List.of(hypothesis),List.of(id,other),List.of(),List.of());
        var schema = check(Analysis.class,valid,SUCCESS);
        assertEquals(3,schema.path("anyOf").size());
        var sufficient = schema.at("/anyOf/0/properties");
        assertEquals("SUFFICIENT",sufficient.at("/sufficiency/enum/0").asText());
        assertEquals(1,sufficient.at("/ranked/minItems").asInt(-1));
        assertEquals(1,sufficient.at("/ranked/maxItems").asInt(-1));
        assertEquals(0,schema.at("/$defs/empty/maxItems").asInt(-1));
        assertEquals(2,schema.at("/$defs/id/enum").size());
        assertEquals("#/$defs/candidate",sufficient.at("/ranked/items/$ref").asText());
        var options = schema.at("/$defs/candidate/anyOf");
        assertEquals(1,options.size());
        var props = options.at("/0/properties");
        assertEquals(List.of(id),JSON.convertValue(props.at("/support/items/enum"),List.class));
        assertEquals(List.of("LOW","MEDIUM"),JSON.convertValue(props.at("/confidence/enum"),List.class));
        assertEquals(2,schema.at("/$defs/correlation/anyOf/1/minItems").asInt(-1));
        var insufficient = schema.at("/anyOf/1/properties");
        assertEquals("INSUFFICIENT",insufficient.at("/sufficiency/enum/0").asText());
        assertEquals(1,insufficient.at("/unknown/minItems").asInt(-1));
        assertEquals("#/$defs/empty",insufficient.at("/request/$ref").asText());
        var more = schema.at("/anyOf/2/properties");
        assertEquals("NEED_MORE",more.at("/sufficiency/enum/0").asText());
        assertEquals(1,more.at("/unknown/minItems").asInt(-1));
        assertEquals(1,more.at("/request/minItems").asInt(-1));
        assertEquals(List.of("DATABASE"),JSON.convertValue(more.at("/request/items/enum"),List.class));
        check(Analysis.class,JSON.writeValueAsString(valid).replace(id,foreign),INVALID_OUTPUT);
        check(Analysis.class,new Analysis(Sufficiency.INSUFFICIENT,List.of(),List.of(),
                List.of(Gap.DATABASE_HEALTH),List.of()),SUCCESS);
        check(Analysis.class,new Analysis(Sufficiency.NEED_MORE,List.of(),List.of(),
                List.of(Gap.DATABASE_HEALTH),List.of(DATABASE)),SUCCESS);
        check(Analysis.class,new Analysis(Sufficiency.NEED_MORE,List.of(),List.of(),
                List.of(Gap.LOG_INDICATORS),List.of(LOGS)),INVALID_OUTPUT);
        assertThrows(IllegalArgumentException.class,()->new Candidate(Cause.HTTP_ERRORS,Confidence.LOW,List.of(id),List.of(id)));
        assertThrows(IllegalArgumentException.class,()->new Analysis(Sufficiency.SUFFICIENT,
                List.of(hypothesis,hypothesis),List.of(),List.of(),List.of()));
        assertThrows(IllegalArgumentException.class,()->new Analysis(Sufficiency.SUFFICIENT,
                List.of(hypothesis),List.of(id),List.of(),List.of()));
        assertThrows(IllegalArgumentException.class,()->new Analysis(Sufficiency.NEED_MORE,
                List.of(),List.of(),List.of(Gap.ERROR_RATE),List.of(DATABASE)));
    }

    @Test void assessmentRejectsInconsistentListsEvenIfGrammarIgnored() throws Exception {
        sample.add(METRICS,"error_ratio","0.4","ratio");
        String empty = """
                {"sufficiency":"SUFFICIENT","ranked":[],"unknown":[],"correlation":[],"request":[]}""";
        for (String label : List.of("SUFFICIENT","INSUFFICIENT","NEED_MORE"))
            check(Analysis.class,empty.replace("SUFFICIENT",label),INVALID_OUTPUT);
        var gaps = JSON.valueToTree(new Analysis(Sufficiency.INSUFFICIENT,List.of(),List.of(),
                List.of(Gap.LOG_INDICATORS),List.of()));
        ((com.fasterxml.jackson.databind.node.ObjectNode)gaps).put("sufficiency","NEED_MORE");
        check(Analysis.class,gaps,INVALID_OUTPUT);
        ((com.fasterxml.jackson.databind.node.ArrayNode)gaps.get("request")).add("DATABASE");
        check(Analysis.class,gaps,INVALID_OUTPUT);
    }

    @Test void assessmentOmitsImpossibleBranches() throws Exception {
        var unknown = new Analysis(Sufficiency.INSUFFICIENT,List.of(),List.of(),List.of(Gap.ERROR_RATE),List.of());
        sample.allowed = Set.of();
        var schema = check(Analysis.class,unknown,SUCCESS);
        assertEquals(1,schema.path("anyOf").size());
        assertEquals("INSUFFICIENT",schema.at("/anyOf/0/properties/sufficiency/enum/0").asText());
        assertEquals(0,schema.at("/anyOf/0/properties/ranked/maxItems").asInt(-1));
        sample.allowed = Set.of(METRICS);
        schema = check(Analysis.class,new Analysis(Sufficiency.NEED_MORE,List.of(),List.of(),
                List.of(Gap.ERROR_RATE),List.of(METRICS)),SUCCESS);
        assertEquals(2,schema.path("anyOf").size());
        sample.add(METRICS,"error_ratio","0.4","ratio");
        schema = check(Analysis.class,unknown,SUCCESS);
        assertEquals(2,schema.path("anyOf").size());
        assertFalse(schema.toString().contains("NEED_MORE"));
    }

    @Test void unrelatedObservationCannotInflateConfidence() throws Exception {
        var error = sample.add(METRICS,"error_ratio","0.4","ratio");
        var healthy = sample.add(LOGS,"error_indicators","0","count");
        var mixed = new Candidate(Cause.HTTP_ERRORS,Confidence.HIGH,List.of(error,healthy),List.of());
        check(Analysis.class,new Analysis(Sufficiency.SUFFICIENT,List.of(mixed),List.of(),List.of(),List.of()),INVALID_OUTPUT);
    }

    @Test void historicalCounterAloneCannotSupportIncidentCause() throws Exception {
        var id = sample.add(DATABASE,"mysql.slow_queries","123","COUNTER.COUNT");
        var h = new Candidate(Cause.SLOW_OPERATIONS,Confidence.LOW,List.of(id),List.of());
        check(Analysis.class,new Analysis(Sufficiency.SUFFICIENT,List.of(h),List.of(),List.of(),List.of()),INVALID_OUTPUT);
    }

    @Test void mixedCausesKeepSeparateSupportConfidenceAndAdvice() throws Exception {
        var errors = sample.add(METRICS,"error_ratio","0.3","ratio");
        var logs = sample.add(LOGS,"error_indicators","2","count");
        var pressure = sample.add(DATABASE,"mysql.utilization","0.8","ratio");
        var http = new Candidate(Cause.HTTP_ERRORS,Confidence.HIGH,List.of(errors,logs),List.of());
        var db = new Candidate(Cause.CONNECTION_PRESSURE,Confidence.LOW,List.of(pressure),List.of());
        var analysis = new Analysis(Sufficiency.SUFFICIENT,List.of(db,http),List.of(),List.of(),List.of());
        var schema = check(Analysis.class,analysis,SUCCESS);
        var options = schema.at("/$defs/candidate/anyOf");
        assertEquals(3,options.size());
        assertEquals("HIGH",options.at("/1/properties/confidence/enum/0").asText());
        assertEquals(2,options.at("/1/properties/support/minItems").asInt());
        assertEquals("#/$defs/empty",options.at("/1/properties/against/$ref").asText());
        assertEquals(List.of(pressure),JSON.convertValue(options.at("/2/properties/support/items/enum"),List.class));
        check(Analysis.class,JSON.writeValueAsString(analysis).replace("LOW","HIGH"),INVALID_OUTPUT);
        sample.analysis = analysis;
        var advice = new ActionPlan(List.of(new Selection(Cause.HTTP_ERRORS,Recommendation.REVIEW_ERROR_RATE,List.of(logs)),
                new Selection(Cause.CONNECTION_PRESSURE,Recommendation.REVIEW_DATABASE_CAPACITY,List.of(pressure))));
        var suggestions = check(Advice.class,advice,SUCCESS).at("/properties/priorities/items/anyOf");
        assertEquals(2,suggestions.size());
        assertEquals(List.of(pressure),JSON.convertValue(suggestions.at("/0/properties/evidenceIds/items/enum"),List.class));
        assertFalse(suggestions.get(0).toString().contains("REVIEW_ERROR_RATE"));
        check(Advice.class,JSON.writeValueAsString(advice).replace(logs,pressure),INVALID_OUTPUT);
        check(Advice.class,new ActionPlan(List.of(new Selection(Cause.HTTP_ERRORS,
                Recommendation.REVIEW_DATABASE_CAPACITY,List.of(errors)))),INVALID_OUTPUT);
    }

    @Test void healthyEvidenceAllowsGapsButNoDiagnosis() throws Exception {
        sample.add(METRICS,"availability_ratio","1","ratio");
        var schema = check(Analysis.class,new Analysis(Sufficiency.NEED_MORE,List.of(),List.of(),
                List.of(Gap.LOG_INDICATORS),List.of(LOGS)),SUCCESS);
        assertFalse(schema.at("/$defs").has("candidate"));
        assertEquals("INSUFFICIENT",schema.at("/anyOf/0/properties/sufficiency/enum/0").asText());
        assertEquals(0,schema.at("/anyOf/1/properties/ranked/maxItems").asInt(-1));
    }

    @Test void adviceRequiresEveryFieldAndApplicableCause() throws Exception {
        var id = sample.add(METRICS,"error_ratio","0.5","ratio");
        sample.diagnosed(Cause.HTTP_ERRORS,id);
        var valid = new ActionPlan(List.of(new Selection(Cause.HTTP_ERRORS,Recommendation.REVIEW_ERROR_RATE,List.of(id))));
        var schema = check(Advice.class,valid,SUCCESS);
        var props = schema.at("/properties/priorities/items/anyOf/0/properties");
        assertEquals("HTTP_ERRORS",props.at("/cause/enum/0").asText());
        assertEquals(List.of("REVIEW_ERROR_RATE"),JSON.convertValue(props.at("/action/enum"),List.class));
        assertEquals(3,props.size());
        check(Advice.class,new Advice(List.of(Scenario.suggestion(Cause.HTTP_ERRORS,Recommendation.REVIEW_ERROR_RATE,id))),INVALID_OUTPUT);
        for (String missing : List.of("cause","action","evidenceIds")) {
            var invalid = JSON.valueToTree(valid);
            ((com.fasterxml.jackson.databind.node.ObjectNode)invalid.at("/priorities/0")).remove(missing);
            check(Advice.class,invalid,INVALID_OUTPUT);
        }
        check(Advice.class,JSON.writeValueAsString(valid).replace(id,foreign),INVALID_OUTPUT);
        check(Advice.class,new ActionPlan(List.of(new Selection(Cause.LOCK_CONTENTION,Recommendation.REVIEW_LOCKS,List.of(id)))),INVALID_OUTPUT);
    }

    @Test void reviewCanRejectAndMustNotAcceptUnsupportedSteps() throws Exception {
        var id = sample.add(METRICS,"error_ratio","0.4","ratio");
        sample.diagnosed(Cause.HTTP_ERRORS,id);
        sample.advice = new Advice(List.of(Scenario.suggestion(Cause.HTTP_ERRORS,Recommendation.REVIEW_ERROR_RATE,id)));
        var accept = new Review(Disposition.ACCEPT,List.of(),List.of(id));
        var schema = check(Review.class,accept,SUCCESS);
        assertEquals(0,schema.at("/anyOf/0/properties/issues/maxItems").intValue());
        assertEquals(1,schema.at("/anyOf/1/properties/issues/minItems").intValue());
        check(Review.class,JSON.writeValueAsString(accept).replace("ACCEPT","REJECT"),INVALID_OUTPUT);
        check(Review.class,JSON.writeValueAsString(accept).replace(id,foreign),INVALID_OUTPUT);
        sample.advice = new Advice(List.of(Scenario.suggestion(Cause.SERVICE_UNAVAILABLE,Recommendation.REVIEW_SERVICE_HEALTH,id)));
        var blocked = check(Review.class,accept,INVALID_OUTPUT);
        assertFalse(blocked.toString().contains("ACCEPT"));
        assertFalse(JSON.readTree(model.input).at("/grounding/advice").asBoolean(true));
        for (var verdict : List.of(Disposition.REJECT,Disposition.REVISE))
            check(Review.class,new Review(verdict,List.of(Issue.UNSUPPORTED_CLAIM),List.of(id)),SUCCESS);
    }

    @Test void onlyMeasuredContradictionsCanOpposeACause() throws Exception {
        var error = sample.add(METRICS,"error_ratio","0.25","ratio");
        var healthy = sample.add(LOGS,"error_indicators","0","count");
        var unrelated = sample.add(DATABASE,"mysql.utilization","0.4","RATIO.FRACTION");
        var candidate = new Candidate(Cause.HTTP_ERRORS,Confidence.LOW,List.of(error),List.of(healthy));
        var analysis = new Analysis(Sufficiency.SUFFICIENT,List.of(candidate),List.of(),List.of(),List.of());
        var props = check(Analysis.class,analysis,SUCCESS).at("/$defs/candidate/anyOf/0/properties");
        assertEquals(List.of(healthy),JSON.convertValue(props.at("/against/items/enum"),List.class));
        assertEquals(List.of(error),JSON.convertValue(props.at("/support/items/enum"),List.class));
        var wire = JSON.writeValueAsString(analysis);
        for (var wrong : List.of(unrelated,error,foreign))
            check(Analysis.class,wire.replace(healthy,wrong),INVALID_OUTPUT);
    }

    @Test void emptySampleAndMissingMeasurementsAreNeutral() throws Exception {
        var error = sample.add(METRICS,"error_ratio","0.25","ratio");
        var absent = sample.add(LOGS,"error_indicators","0","count");
        var row = sample.history.getLast();
        var indicator = row.evidence().getFirst();
        var size = new Evidence(UUID.randomUUID(),indicator.provenance(),"sampled_logs",
                new Evidence.Measurement(java.math.BigDecimal.ZERO,"count"));
        sample.history.set(1,new Recorded(row.attempt(),row.status(),row.failure(),row.elapsed(),row.recordedAt(),
                List.of(indicator,size)));
        var candidate = new Candidate(Cause.HTTP_ERRORS,Confidence.MEDIUM,List.of(error),List.of(absent));
        var analysis = new Analysis(Sufficiency.SUFFICIENT,List.of(candidate),List.of(),List.of(),List.of());
        var schema = check(Analysis.class,analysis,INVALID_OUTPUT);
        assertEquals("#/$defs/empty",schema.at("/$defs/candidate/anyOf/0/properties/against/$ref").asText());
        for (var item : JSON.readTree(model.input).get("evidence")) {
            assertFalse(item.has("opposing"));
            if (item.get("id").asText().equals(error))
                assertEquals("HTTP_ERRORS",item.at("/supporting/0").asText());
        }
    }

    @Test void failedDiagnosisBlocksAcceptanceEvenWithMatchingAdvice() throws Exception {
        var id = sample.add(METRICS,"error_ratio","0","ratio");
        sample.diagnosed(Cause.HTTP_ERRORS,id);
        sample.advice = new Advice(List.of(Scenario.suggestion(Cause.HTTP_ERRORS,Recommendation.REVIEW_ERROR_RATE,id)));
        var schema = check(Review.class,new Review(Disposition.ACCEPT,List.of(),List.of(id)),INVALID_OUTPUT);
        assertFalse(JSON.readTree(model.input).at("/grounding/diagnosis").asBoolean(true));
        assertEquals(List.of("REJECT","REVISE"),JSON.convertValue(schema.at("/properties/verdict/enum"),List.class));
        check(Review.class,new Review(Disposition.REVISE,List.of(Issue.CONTRADICTION),List.of(id)),SUCCESS);
    }

    @Test void highConfidenceRiskAndEscalationRequireMatchingMetadata() throws Exception {
        var first = sample.add(METRICS,"error_ratio","0.3","ratio");
        var second = sample.add(LOGS,"error_indicators","4","count");
        var hypothesis = new Candidate(Cause.HTTP_ERRORS,Confidence.HIGH,List.of(first,second),List.of());
        sample.analysis = new Analysis(Sufficiency.SUFFICIENT,List.of(hypothesis),List.of(),List.of(),List.of());
        var plan = new ActionPlan(List.of(new Selection(Cause.HTTP_ERRORS,Recommendation.ESCALATE_TO_OPERATOR,List.of(first))));
        check(Advice.class,plan,SUCCESS);
        var snapshot = com.opsirra.investigation.EvidenceSnapshot.aggregate(sample.scope.id(),sample.history);
        sample.advice = OperationalKnowledgeCatalog.STANDARD.assemble(plan,sample.analysis,snapshot).orElseThrow();
        var step = sample.advice.priorities().getFirst();
        assertEquals(Risk.DELAYED_RECOVERY,step.risk());
        assertEquals(Prerequisite.OWNER_APPROVAL,step.prerequisite());
        assertEquals(Benefit.CLARIFY_CAUSE,step.benefit());
        var verdict = new Review(Disposition.ACCEPT,List.of(),List.of(first));
        check(Review.class,verdict,SUCCESS);
        sample.advice = new Advice(List.of(new Suggestion(step.cause(),step.action(),step.benefit(),
                Risk.FALSE_POSITIVE,step.prerequisite(),step.verification(),step.evidenceIds())));
        assertFalse(check(Review.class,verdict,INVALID_OUTPUT).toString().contains("ACCEPT"));
    }

    @Test void timeoutsAloneJustifyLogVerificationNotADatabaseFinding() throws Exception {
        var ref = sample.add(LOGS,"timeout_indicators","3","count");
        sample.diagnosed(Cause.SLOW_OPERATIONS,ref);
        var plan = new ActionPlan(List.of(new Selection(Cause.SLOW_OPERATIONS,Recommendation.REVIEW_SERVICE_HEALTH,List.of(ref))));
        model.response = JSON.writeValueAsString(plan);
        sample.advice = (Advice)sample.run(Advice.class).value();
        assertEquals(Check.RECHECK_LOGS,sample.advice.priorities().getFirst().verification());
        check(Review.class,new Review(Disposition.ACCEPT,List.of(),List.of(ref)),SUCCESS);
    }

    @Test void measuredOutageDoesNotUnlockEscalationForCompetingHypotheses() throws Exception {
        var down = sample.add(METRICS,"availability_ratio","0","ratio");
        var locks = sample.add(DATABASE,"mysql.innodb_row_lock_current_waits","2","GAUGE.COUNT");
        sample.analysis = new Analysis(Sufficiency.SUFFICIENT,List.of(
                new Candidate(Cause.SERVICE_UNAVAILABLE,Confidence.MEDIUM,List.of(down),List.of()),
                new Candidate(Cause.LOCK_CONTENTION,Confidence.MEDIUM,List.of(locks),List.of())),
                List.of(),List.of(),List.of());
        var escalate = new ActionPlan(List.of(new Selection(Cause.SERVICE_UNAVAILABLE,
                Recommendation.ESCALATE_TO_OPERATOR,List.of(down))));
        var variants = check(Advice.class,escalate,SUCCESS).at("/properties/priorities/items/anyOf");
        assertEquals(List.of("REVIEW_SERVICE_HEALTH","ESCALATE_TO_OPERATOR"),
                JSON.convertValue(variants.at("/0/properties/action/enum"),List.class));
        assertEquals(List.of("REVIEW_LOCKS"),JSON.convertValue(variants.at("/1/properties/action/enum"),List.class));
        check(Advice.class,new ActionPlan(List.of(new Selection(Cause.LOCK_CONTENTION,
                Recommendation.ESCALATE_TO_OPERATOR,List.of(locks)))),INVALID_OUTPUT);
        check(Advice.class,new ActionPlan(List.of(
                new Selection(Cause.LOCK_CONTENTION,Recommendation.REVIEW_LOCKS,List.of(locks)),
                new Selection(Cause.SERVICE_UNAVAILABLE,Recommendation.REVIEW_SERVICE_HEALTH,List.of(down)))),SUCCESS);
    }

    @Test void onlySafetyRejectionOfMatchingEvidenceUnlocksRevisionFallback() throws Exception {
        var id = sample.add(METRICS,"error_ratio","0.2","ratio");
        var other = sample.add(DATABASE,"mysql.utilization","0.35","RATIO.FRACTION");
        sample.diagnosed(Cause.HTTP_ERRORS,id);
        var plan = new ActionPlan(List.of(new Selection(Cause.HTTP_ERRORS,Recommendation.ESCALATE_TO_OPERATOR,List.of(id))));
        var schema = check(Advice.class,plan,INVALID_OUTPUT);
        assertFalse(schema.toString().contains("ESCALATE_TO_OPERATOR"));
        sample.advice = new Advice(List.of(Scenario.suggestion(Cause.HTTP_ERRORS,Recommendation.REVIEW_ERROR_RATE,id)));
        for (var review : List.of(new Review(Disposition.REJECT,List.of(Issue.UNSAFE_ADVICE),List.of(other)),
                new Review(Disposition.REVISE,List.of(Issue.UNSAFE_ADVICE),List.of(id)),
                new Review(Disposition.REJECT,List.of(Issue.MISSING_VERIFICATION),List.of(id)))) {
            sample.revision = review;
            check(Advice.class,plan,INVALID_OUTPUT);
        }
        sample.revision = new Review(Disposition.REJECT,List.of(Issue.UNSAFE_ADVICE),List.of(id));
        check(Advice.class,plan,SUCCESS);
        sample.advice = (Advice)sample.run(Advice.class).value();
        check(Review.class,new Review(Disposition.ACCEPT,List.of(),List.of(id)),SUCCESS);
        sample.revision = null;
        assertFalse(check(Review.class,new Review(Disposition.ACCEPT,List.of(),List.of(id)),INVALID_OUTPUT)
                .toString().contains("ACCEPT"));
    }

    @Test void opposingEvidenceCannotBeOmittedOrHiddenByHighConfidence() throws Exception {
        var a = sample.add(METRICS,"error_ratio","0.15","ratio");
        var b = sample.add(LOGS,"error_indicators","4","count");
        var contrary = sample.add(DATABASE,"http_5xx_count","0","count");
        var support = List.of(a,b);
        for (var confidence : Confidence.values()) {
            var invalid = new Candidate(Cause.HTTP_ERRORS,confidence,support,List.of());
            check(Analysis.class,new Analysis(Sufficiency.SUFFICIENT,List.of(invalid),List.of(),List.of(),List.of()),INVALID_OUTPUT);
        }
        var h = new Candidate(Cause.HTTP_ERRORS,Confidence.LOW,support,List.of(contrary));
        var valid = new Analysis(Sufficiency.SUFFICIENT,List.of(h),List.of(),List.of(),List.of());
        var schema = check(Analysis.class,valid,SUCCESS);
        var props = schema.at("/$defs/candidate/anyOf/0/properties");
        assertFalse(schema.toString().contains("HIGH"));
        assertTrue(props.at("/support/uniqueItems").asBoolean());
        assertEquals(1,props.at("/against/minItems").asInt());
        assertTrue(schema.at("/anyOf/0/properties/ranked/uniqueItems").asBoolean());
        check(Analysis.class,JSON.writeValueAsString(valid).replace(b,a),INVALID_OUTPUT);
        var invalid = new Analysis(Sufficiency.INSUFFICIENT,List.of(h),List.of(),List.of(Gap.ERROR_RATE),List.of());
        check(Analysis.class,invalid,INVALID_OUTPUT);
        assertEquals(0,schema.at("/anyOf/1/properties/ranked/maxItems").asInt(-1));
        assertEquals("#/$defs/empty",schema.at("/anyOf/1/properties/correlation/$ref").asText());
    }

    @Test void validationPreservesContextualIssuesAndAddsEvidenceAndContractViolations() throws Exception {
        var id = sample.add(METRICS,"error_ratio","0","ratio");
        sample.diagnosed(Cause.HTTP_ERRORS,id);
        sample.advice = new Advice(List.of(new Suggestion(Cause.HTTP_ERRORS,Recommendation.REVIEW_ERROR_RATE,
                Benefit.REDUCE_ERRORS,Risk.SERVICE_DISRUPTION,Prerequisite.READ_ONLY_ACCESS,Check.RECHECK_DATABASE,List.of(id))));
        var independent = new Review(Disposition.REVISE,List.of(Issue.INSUFFICIENT_EVIDENCE),List.of(id));
        var schema = check(Review.class,independent,SUCCESS);
        assertFalse(schema.toString().contains("ACCEPT"));
        var review = (Review)sample.run(Review.class).value();
        assertEquals(independent.verdict(),review.verdict());
        assertEquals(independent.evidenceIds(),review.evidenceIds());
        assertEquals(Set.of(Issue.INSUFFICIENT_EVIDENCE,Issue.CONTRADICTION,Issue.UNSAFE_ADVICE,
                Issue.MISSING_VERIFICATION),Set.copyOf(review.issues()));
        check(Review.class,new Review(Disposition.ACCEPT,List.of(),List.of(id)),INVALID_OUTPUT);
    }

    @Test void observedPartialHttpCountsSupportDiagnosisWithoutInventingARate() throws Exception {
        var observed = observedHttp("14","37");
        var schema = check(Analysis.class,new Analysis(Sufficiency.SUFFICIENT,List.of(
                new Candidate(Cause.HTTP_ERRORS,Confidence.MEDIUM,List.of(observed),List.of())),
                List.of(),List.of(),List.of()),SUCCESS);
        assertEquals(List.of(observed),JSON.convertValue(
                schema.at("/$defs/candidate/anyOf/0/properties/support/items/enum"),List.class));
        for (var item : JSON.readTree(model.input).get("evidence")) {
            if (item.get("id").asText().equals(observed)) {
                assertEquals("observed_http_5xx_count",item.get("key").asText());
                assertEquals("HTTP_ERRORS",item.at("/supporting/0").asText());
                assertEquals(37,item.get("sampleSize").asInt());
                assertFalse(item.has("opposing"));
            }
            assertNotEquals("error_ratio",item.path("key").asText());
        }
        sample.diagnosed(Cause.HTTP_ERRORS,observed);
        sample.advice = new Advice(List.of(Scenario.suggestion(Cause.HTTP_ERRORS,Recommendation.REVIEW_ERROR_RATE,observed)));
        check(Review.class,new Review(Disposition.ACCEPT,List.of(),List.of(observed)),SUCCESS);
        var report = new InvestigationReport(null,sample.history,List.of());
        assertEquals(List.of("observed_http_5xx_count"),
                report.confirmedFindings().stream().map(Evidence::key).toList());
    }

    @Test void zeroObservedHttpCountsRemainNeutralAndEmptyObservedSamplesStayNeutral() throws Exception {
        var zero = observedHttp("0","37");
        var schema = check(Analysis.class,new Analysis(Sufficiency.INSUFFICIENT,List.of(),List.of(),
                List.of(Gap.ERROR_RATE),List.of()),SUCCESS);
        assertFalse(schema.toString().contains("HTTP_ERRORS"));
        for (var item : JSON.readTree(model.input).get("evidence")) {
            if (item.get("id").asText().equals(zero)) {
                assertEquals("observed_http_5xx_count",item.get("key").asText());
                assertFalse(item.has("supporting"));
                assertFalse(item.has("opposing"));
            }
        }
        check(Analysis.class,new Analysis(Sufficiency.SUFFICIENT,List.of(
                new Candidate(Cause.HTTP_ERRORS,Confidence.LOW,List.of(zero),List.of())),
                List.of(),List.of(),List.of()),INVALID_OUTPUT);
        sample.history.clear();
        var empty = observedHttp("4","0");
        check(Analysis.class,new Analysis(Sufficiency.SUFFICIENT,List.of(
                new Candidate(Cause.HTTP_ERRORS,Confidence.LOW,List.of(empty),List.of())),
                List.of(),List.of(),List.of()),INVALID_OUTPUT);
        sample.history.clear();
        var complete = sample.add(METRICS,"http_5xx_count","0","count");
        check(Analysis.class,new Analysis(Sufficiency.INSUFFICIENT,List.of(),List.of(),
                List.of(Gap.ERROR_RATE),List.of()),SUCCESS);
        boolean opposed = false;
        for (var item : JSON.readTree(model.input).get("evidence"))
            if (item.get("id").asText().equals(complete))
                opposed = item.has("opposing") && item.at("/opposing/0").asText().equals("HTTP_ERRORS");
        assertTrue(opposed);
    }

    private String observedHttp(String errors, String requests) {
        var id = sample.add(METRICS,"observed_http_5xx_count",errors,"count");
        var row = sample.history.getLast();
        var item = row.evidence().getFirst();
        var size = new Evidence(UUID.randomUUID(),item.provenance(),"observed_request_count",
                new Evidence.Measurement(new java.math.BigDecimal(requests),"count"));
        sample.history.set(sample.history.size()-1,new Recorded(row.attempt(),row.status(),row.failure(),
                row.elapsed(),row.recordedAt(),List.of(item,size)));
        return id;
    }
}
