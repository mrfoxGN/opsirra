package com.opsirra.reasoning;

import com.opsirra.ai.Agent;
import com.opsirra.investigation.*;
import com.opsirra.reasoning.Reasoning.*;
import java.util.*;

final class ValidationAgent {
    static final String TASK = """
            Independently check all claims and advice. Reject unsupported causation, contradictions or unsafe advice.
            Assess urgency, conflicting observations, omissions, priorities and contextual risk yourself.
            Operational metadata alone cannot establish safety or prove a cause.
            ACCEPT only when justified, issues=[] and cite evidence for each action.
            REJECT or REVISE needs nonempty issues. Always cite 1-4 IDs. Nothing was executed.
A read-only diagnostic review is not a recovery operation.
An expected benefit describes an intended outcome,
not a claim that recovery has occurred.
An unconfirmed root cause is not itself a contradiction.
Reject or revise when a specific violation exists.
Accept appropriate grounded read-only recommendations
when no actual violation is identified.
Preserve all deterministic safety findings.
Do not invent issues.

            """;

    private final ReasoningService reasoning;

    ValidationAgent(ReasoningService reasoning) { this.reasoning = reasoning; }

    Agent.Result<Review> review(Investigation context, EvidenceSnapshot evidence,
                               InvestigationAgent.Cancellation token, PlanningContext input) {
        var result = reasoning.propose(context,evidence,Set.of(),Review.class,token,input);
        if (result.status() != Agent.Status.SUCCESS) return result;
        var review = result.value();
        var required = EnumSet.noneOf(Issue.class);
        required.addAll(DiagnosisAgent.issues(input.analysis(),evidence));
        required.addAll(OperationalKnowledgeCatalog.STANDARD.violations(input.advice(),input.analysis(),evidence,input.revision()));
        if (input.analysis().sufficiency() != Sufficiency.SUFFICIENT) required.add(Issue.INSUFFICIENT_EVIDENCE);
        if (review.verdict() == Disposition.ACCEPT && (!required.isEmpty() || input.advice().priorities().stream()
                .anyMatch(s -> Collections.disjoint(s.evidenceIds(),review.evidenceIds()))))
            return new Agent.Result<>(Agent.Status.INVALID_OUTPUT,null,result.model(),result.elapsedMillis());
        if (review.issues().containsAll(required)) return result;
        // Keep the independent verdict, contextual issues and citations. Never repair an unsafe approval.
        var combined = new LinkedHashSet<>(review.issues());
        combined.addAll(required);
        return new Agent.Result<>(result.status(),new Review(review.verdict(),List.copyOf(combined),review.evidenceIds()),
                result.model(),result.elapsedMillis());
    }
}
