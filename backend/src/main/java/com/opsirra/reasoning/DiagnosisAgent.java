package com.opsirra.reasoning;

import com.opsirra.ai.Agent;
import com.opsirra.investigation.*;
import com.opsirra.reasoning.Reasoning.*;
import java.util.*;

final class DiagnosisAgent {
    static final String TASK = """
            Rank up to three distinct supported causes. Consider competing causes.
            Cite supporting IDs only. Include all opposing IDs in against (up to four).
            Missing evidence is neutral. HIGH needs two sources and no opposition.
            No duplicate causes, list IDs, gaps or collectors. Correlation is [] or 2-4 IDs.
            SUFFICIENT needs a supported symptom, not proof. Totals alone prove no incident.
            NEED_MORE requests available collectors for specific gaps. INSUFFICIENT has no ranked causes,
            correlation or requests. Name gaps. Compact JSON.
            """;

    private final ReasoningService reasoning;

    DiagnosisAgent(ReasoningService reasoning) { this.reasoning = reasoning; }

    Agent.Result<Analysis> analyze(Investigation context, EvidenceSnapshot evidence, Set<Collector> grants,
                                  InvestigationAgent.Cancellation token, PlanningContext input) {
        var result = reasoning.propose(context,evidence,grants,Analysis.class,token,input);
        if (result.status() != Agent.Status.SUCCESS) return result;
        if (!supported(result.value(), evidence))
            return new Agent.Result<>(Agent.Status.INVALID_OUTPUT,null,result.model(),result.elapsedMillis());
        return result;
    }

    static boolean supported(Analysis analysis, EvidenceSnapshot evidence) {
        return issues(analysis,evidence).isEmpty();
    }

    static Set<Issue> issues(Analysis analysis, EvidenceSnapshot evidence) {
        var issues = EnumSet.noneOf(Issue.class);
        if (analysis.sufficiency() == Sufficiency.INSUFFICIENT
                && (!analysis.ranked().isEmpty() || !analysis.correlation().isEmpty()))
            issues.add(Issue.INSUFFICIENT_EVIDENCE);
        for (var h : analysis.ranked()) {
            var sources = new HashSet<UUID>();
            for (var id : h.support()) {
                var item = evidence.items().get(UUID.fromString(id));
                switch (EvidenceRelation.classify(h.cause(),item,evidence)) {
                    case SUPPORTING -> sources.add(item.provenance().sourceId());
                    case OPPOSING -> issues.add(Issue.CONTRADICTION);
                    case NEUTRAL -> issues.add(Issue.UNSUPPORTED_CLAIM);
                }
            }
            long opposing = evidence.items().values().stream().filter(item ->
                    EvidenceRelation.classify(h.cause(),item,evidence) == EvidenceRelation.OPPOSING).count();
            if (!Collections.disjoint(h.support(),h.against()) || h.against().size() < Math.min(4,opposing)
                    || h.confidence() == Confidence.HIGH && opposing > 0)
                issues.add(Issue.CONTRADICTION);
            for (var id : h.against()) {
                var relation = EvidenceRelation.classify(h.cause(),evidence.items().get(UUID.fromString(id)),evidence);
                if (relation != EvidenceRelation.OPPOSING)
                    issues.add(relation == EvidenceRelation.NEUTRAL ? Issue.UNSUPPORTED_CLAIM : Issue.CONTRADICTION);
            }
            if (h.confidence() == Confidence.HIGH && sources.size() < 2) issues.add(Issue.INSUFFICIENT_EVIDENCE);
        }
        return Set.copyOf(issues);
    }
}
