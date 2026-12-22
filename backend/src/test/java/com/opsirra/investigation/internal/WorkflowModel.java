package com.opsirra.investigation.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.opsirra.ai.Agent;
import com.opsirra.ai.StructuredModel;
import com.opsirra.reasoning.Reasoning.*;
import java.util.*;
import java.util.function.*;

/** Deliberately bypasses the transport predicate to test independent Java validation. */
final class WorkflowModel implements StructuredModel {
    int calls;
    boolean more, reject, outage, forged, badAdvice, insufficient, alwaysReject;
    final List<JsonNode> inputs = new ArrayList<>();

    public <T extends Record> Agent.Result<T> generate(Agent.Context context, String instructions, String data,
            Class<T> type, Predicate<T> valid, BooleanSupplier cancelled) {
        calls++;
        JsonNode input;
        try { input = OrchestratorTest.JSON.readTree(data); }
        catch (Exception e) { throw new AssertionError(e); }
        inputs.add(input);
        if (type == ActionPlan.class && outage) return new Agent.Result<>(Agent.Status.UNAVAILABLE,null,"mock",0);
        var ids = new HashMap<String,String>();
        input.get("evidence").forEach(row -> ids.put(row.get("key").asText(),row.get("id").asText()));
        Record result;
        if (type == CollectionDecision.class) {
            result = input.has("analysis") ? OrchestratorTest.choose(Action.DATABASE) :
                    more ? OrchestratorTest.choose(Action.METRICS) : OrchestratorTest.choose(Action.METRICS,Action.LOGS);
        } else if (type == Analysis.class) {
            if (insufficient || more && input.get("outcomes").size() == 1) {
                result = new Analysis(insufficient ? Sufficiency.INSUFFICIENT : Sufficiency.NEED_MORE,List.of(),List.of(),
                        List.of(Gap.DATABASE_HEALTH),insufficient ? List.of() : List.of(Collector.DATABASE));
            } else {
                var up = ids.get("availability_ratio");
                var errors = ids.get("error_ratio");
                var against = ids.containsKey("error_indicators") ? List.of(ids.get("error_indicators")) : List.<String>of();
                result = new Analysis(Sufficiency.SUFFICIENT,List.of(
                        new Candidate(Cause.HTTP_ERRORS,Confidence.MEDIUM,
                                List.of(forged ? UUID.randomUUID().toString() : errors),against),
                        new Candidate(Cause.SERVICE_UNAVAILABLE,Confidence.LOW,List.of(up),List.of())),
                        List.of(up,errors),List.of(Gap.DATABASE_HEALTH),List.of());
            }
        } else if (type == ActionPlan.class) {
            var action = input.has("revision") ? Recommendation.ESCALATE_TO_OPERATOR : Recommendation.REVIEW_ERROR_RATE;
            result = new ActionPlan(List.of(new Selection(badAdvice ? Cause.LOCK_CONTENTION : Cause.HTTP_ERRORS,
                    action,List.of(ids.get("error_ratio")))));
        } else {
            boolean deny = alwaysReject || reject && !input.has("revision");
            result = new Review(deny ? Disposition.REJECT : Disposition.ACCEPT,
                    deny ? List.of(Issue.UNSAFE_ADVICE) : List.of(),List.of(ids.get("error_ratio")));
        }
        return new Agent.Result<>(Agent.Status.SUCCESS,type.cast(result),"mock",0);
    }
}
