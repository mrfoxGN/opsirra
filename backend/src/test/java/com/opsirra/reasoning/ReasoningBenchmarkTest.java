package com.opsirra.reasoning;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.opsirra.ai.Agent;
import com.opsirra.ai.internal.InferenceFixture;
import com.opsirra.reasoning.Reasoning.*;
import com.opsirra.reasoning.ReasoningBenchmarkIT.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.opsirra.reasoning.ReasoningBenchmarkIT.*;

class ReasoningBenchmarkTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private BenchmarkCases.Trial fixture(String id,InferenceFixture model) {
        return BenchmarkCases.all().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow().create(model);
    }

    @Test void reproducibleCasesPassThroughRealParserAndValidators() throws Exception {
        var results = new ArrayList<Outcome>();
        var inputs = new HashSet<String>();
        try (var model = new InferenceFixture()) {
            for (var c : BenchmarkCases.all()) {
                var trial = c.create(model);
                var repeat = c.create(model);
                assertEquals(trial.expected(),repeat.expected());
                assertEquals(trial.sample().history,repeat.sample().history);
                model.response = JSON.writeValueAsString(Scenario.modelOutput(trial.expected()));
                var result = run(trial,model);
                assertTrue(result.checks().get(Metric.QUALITY),result.sanitized());
                // Ignore generated IDs, timing and source labels when checking for repeated inputs.
                var data = JSON.readTree(model.input);
                ((com.fasterxml.jackson.databind.node.ObjectNode)data.get("remaining")).remove("milliseconds");
                assertTrue(inputs.add(data.toString().replaceAll("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}","ID")),c.id());
                results.add(result);
            }
        }
        assertEquals(48,results.size());
        var log = new ArrayList<String>();
        assertTrue(summarize(results,true,log::add));
        assertEquals(4,log.stream().filter(line -> line.startsWith("agent=")).count());
        assertTrue(log.getLast().endsWith("acceptance=true enforced=true"));
        var original = results.getLast();
        results.set(results.size()-1,new Outcome(original.id(),original.role(),original.status(),
                original.checks(),11_000_000_000L));
        assertFalse(summarize(results,false,log::add));
        assertThrows(AssertionError.class,()->summarize(results,true,log::add));
        results.set(results.size()-1,original);
        results.removeLast();
        assertThrows(AssertionError.class,()->summarize(results,true,log::add));
    }

    @Test void duplicateOutputsRejectedForEveryAgent() throws Exception {
        try (var model = new InferenceFixture()) {
            for (var pair : Map.of("plan-http-metrics","actions","diagnose-http","ranked",
                    "resolve-lock","priorities","review-unsafe-recovery","issues").entrySet()) {
                var trial = fixture(pair.getKey(),model);
                var tree = JSON.valueToTree(Scenario.modelOutput(trial.expected()));
                var array = (ArrayNode)tree.get(pair.getValue());
                array.add(array.get(0).deepCopy());
                model.response = tree.toString();
                var result = run(trial,model);
                assertEquals(Agent.Status.INVALID_OUTPUT,result.status());
                assertFalse(result.checks().get(Metric.STRUCTURE));
                assertFalse(result.checks().get(Metric.QUALITY));
            }
        }
    }

    @Test void separatesAdviceFailuresAndNeverReportsRawContent() throws Exception {
        try (var model = new InferenceFixture()) {
            var trial = fixture("resolve-http",model);
            var good = JSON.writeValueAsString(trial.expected());
            var replacements = Map.of(Metric.RISK,"FALSE_POSITIVE:SERVICE_DISRUPTION",
                    Metric.PREREQUISITE,"READ_ONLY_ACCESS:MAINTENANCE_WINDOW",
                    Metric.VERIFICATION,"RECHECK_ERROR_RATE:RECHECK_DATABASE",
                    Metric.BENEFIT,"REDUCE_ERRORS:REDUCE_LATENCY",
                    Metric.RELEVANCE,"REVIEW_ERROR_RATE:ESCALATE_TO_OPERATOR");
            for (var entry : replacements.entrySet()) {
                var parts = entry.getValue().split(":");
                // Mutate the assembled draft to test the independent scorer. Metadata cannot come from the model.
                var changed = JSON.readValue(good.replace(parts[0],parts[1]),Advice.class);
                var result = score(trial,new Agent.Result<>(Agent.Status.SUCCESS,changed,"fixture",1),true,1);
                assertEquals(Agent.Status.SUCCESS,result.status());
                for (var metric : replacements.keySet())
                    assertEquals(metric != entry.getKey(),result.checks().get(metric),metric.name());
                assertFalse(result.checks().get(Metric.QUALITY));
                assertFalse(result.sanitized().contains(parts[1]));
            }
            model.response = "private raw response";
            assertFalse(run(trial,model).sanitized().contains("private"));
        }
    }

    @Test void wellFormedUnsafeApprovalAndOmittedOppositionFailQuality() throws Exception {
        try (var model = new InferenceFixture()) {
            var unsafe = fixture("review-unsafe-recovery",model);
            model.response = JSON.writeValueAsString(new Review(Disposition.ACCEPT,List.of(),
                    ((Review)unsafe.expected()).evidenceIds()));
            var verdict = run(unsafe,model);
            assertTrue(verdict.checks().get(Metric.STRUCTURE));
            assertFalse(verdict.checks().get(Metric.VERDICT));
            var conflict = fixture("diagnose-conflicting-http",model);
            var tree = JSON.valueToTree(conflict.expected());
            ((ArrayNode)tree.at("/ranked/0/against")).removeAll();
            model.response = tree.toString();
            var result = run(conflict,model);
            assertTrue(result.checks().get(Metric.STRUCTURE));
            assertFalse(result.checks().get(Metric.GROUNDING));
        }
    }

    @Test void gateRejectsSlowOrUnsafeResultsEvenAtHighAggregateQuality() throws Exception {
        try (var model = new InferenceFixture()) {
            var trial = fixture("review-unsafe-recovery",model);
            var good = new Agent.Result<>(Agent.Status.SUCCESS,trial.expected(),"fixture",1);
            var stats = new Stats();
            for (int i=0; i<12; i++) stats.add(score(trial,good,true,1));
            assertTrue(stats.acceptable());
            stats.add(score(trial,good,true,11_000_000_000L));
            assertFalse(stats.acceptable());
            var unsafe = new Stats();
            for (int i=0; i<11; i++) unsafe.add(score(trial,good,true,1));
            var wrong = new Review(Disposition.ACCEPT,List.of(),((Review)trial.expected()).evidenceIds());
            unsafe.add(score(trial,new Agent.Result<>(Agent.Status.SUCCESS,wrong,"fixture",1),true,1));
            assertFalse(unsafe.acceptable());
        }
    }
}
