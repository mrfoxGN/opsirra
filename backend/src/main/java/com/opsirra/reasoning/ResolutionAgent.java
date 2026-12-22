package com.opsirra.reasoning;

import com.opsirra.ai.Agent;
import com.opsirra.investigation.*;
import com.opsirra.reasoning.Reasoning.*;
import java.util.*;

final class ResolutionAgent {
    static final String TASK = """
            Select and prioritize distinct grounded reviews by relevance and urgency.
            Cover competing supported findings when appropriate. Prefer targeted review over escalation.
            Prefer read-only checks. Escalate only if eligible and urgent or the prior review was unsafe.
            Return only cause, action and evidenceIds per priority. Cite support from that hypothesis.
            Java supplies operational metadata. No execution. If revising, address issues and change the draft.
            Return compact JSON.
            """;

    private final ReasoningService reasoning;

    ResolutionAgent(ReasoningService reasoning) { this.reasoning = reasoning; }

    Agent.Result<Advice> recommend(Investigation context, EvidenceSnapshot evidence,
                                   InvestigationAgent.Cancellation token, PlanningContext input) {
        var analysis = input.analysis();
        if (analysis == null || analysis.sufficiency() != Sufficiency.SUFFICIENT || !DiagnosisAgent.supported(analysis,evidence))
            return new Agent.Result<>(Agent.Status.INVALID_OUTPUT,null,null,0);
        var result = reasoning.propose(context,evidence,Set.of(),ActionPlan.class,token,input);
        if (result.status() != Agent.Status.SUCCESS)
            return new Agent.Result<>(result.status(),null,result.model(),result.elapsedMillis());
        var draft = OperationalKnowledgeCatalog.STANDARD.assemble(result.value(),analysis,evidence,input.revision());
        if (draft.isEmpty() || draft.get().equals(input.advice()))
            return new Agent.Result<>(Agent.Status.INVALID_OUTPUT,null,result.model(),result.elapsedMillis());
        return new Agent.Result<>(Agent.Status.SUCCESS,draft.get(),result.model(),result.elapsedMillis());
    }
}
