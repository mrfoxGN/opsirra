package com.opsirra.reasoning;

import com.opsirra.investigation.Evidence;
import com.opsirra.investigation.EvidenceSnapshot;
import com.opsirra.reasoning.Reasoning.*;
import java.util.*;
import static com.opsirra.reasoning.Reasoning.Benefit.*;
import static com.opsirra.reasoning.Reasoning.Cause.*;
import static com.opsirra.reasoning.Reasoning.Check.*;
import static com.opsirra.reasoning.Reasoning.Recommendation.*;

/** Reviewed, immutable operational policy. No commands, model overrides or runtime registration. */
final class OperationalKnowledgeCatalog {
    record Rule(Recommendation action, Cause cause, Benefit benefit, Risk ordinaryRisk, Risk uncertainRisk,
                Prerequisite prerequisite, Check verification) {
        Rule {
            Objects.requireNonNull(action);
            Objects.requireNonNull(cause);
            Objects.requireNonNull(benefit);
            Objects.requireNonNull(ordinaryRisk);
            Objects.requireNonNull(uncertainRisk);
            Objects.requireNonNull(prerequisite);
            Objects.requireNonNull(verification);
            if (action == INSUFFICIENT_EVIDENCE) throw new IllegalArgumentException("Not an advisory action");
        }

        Check verification(List<String> refs, EvidenceSnapshot evidence) {
            // A log timeout alone does not identify a database operation to recheck.
            if (cause == SLOW_OPERATIONS && verification == RECHECK_DATABASE && refs.stream()
                    .map(id -> evidence.items().get(UUID.fromString(id)))
                    .allMatch(item -> item != null && item.key().equals("timeout_indicators"))) return RECHECK_LOGS;
            return verification;
        }

        Risk risk(Candidate hypothesis) {
            // Uncertain findings risk chasing a false positive. A well-supported outage risks delay.
            return hypothesis.confidence() != Confidence.HIGH || !hypothesis.against().isEmpty()
                    ? uncertainRisk : ordinaryRisk;
        }
    }

    private record Key(Recommendation action, Cause cause) {}
    private final Map<Key,Rule> rules;
    static final OperationalKnowledgeCatalog STANDARD = standard();

    OperationalKnowledgeCatalog(Collection<Rule> definitions) {
        var index = new HashMap<Key,Rule>();
        for (var rule : definitions)
            if (index.putIfAbsent(new Key(rule.action(),rule.cause()),rule) != null)
                throw new IllegalArgumentException("Duplicate action and cause");
        rules = Map.copyOf(index);
    }

    OperationalKnowledgeCatalog with(Rule additional) {
        var copy = new ArrayList<>(rules.values());
        copy.add(additional);
        return new OperationalKnowledgeCatalog(copy);
    }

    private static Rule review(Recommendation action, Cause cause, Benefit benefit, Check check) {
        return new Rule(action,cause,benefit,Risk.DELAYED_RECOVERY,Risk.FALSE_POSITIVE,
                Prerequisite.READ_ONLY_ACCESS,check);
    }

    private static OperationalKnowledgeCatalog standard() {
        var definitions = new ArrayList<>(List.of(
                review(REVIEW_ERROR_RATE,HTTP_ERRORS,REDUCE_ERRORS,RECHECK_ERROR_RATE),
                review(REVIEW_SERVICE_HEALTH,SERVICE_UNAVAILABLE,RESTORE_AVAILABILITY,RECHECK_AVAILABILITY),
                review(REVIEW_SERVICE_HEALTH,SLOW_OPERATIONS,REDUCE_LATENCY,RECHECK_DATABASE),
                review(REVIEW_DATABASE_CAPACITY,DATABASE_UNAVAILABLE,RESTORE_AVAILABILITY,RECHECK_DATABASE),
                review(REVIEW_DATABASE_CAPACITY,CONNECTION_PRESSURE,REDUCE_CONTENTION,RECHECK_DATABASE),
                review(REVIEW_LOCKS,LOCK_CONTENTION,REDUCE_CONTENTION,RECHECK_DATABASE)));
        for (var target : List.copyOf(definitions))
            definitions.add(new Rule(ESCALATE_TO_OPERATOR,target.cause(),CLARIFY_CAUSE,
                    Risk.DELAYED_RECOVERY,Risk.FALSE_POSITIVE,Prerequisite.OWNER_APPROVAL,target.verification()));
        return new OperationalKnowledgeCatalog(definitions);
    }

    List<Recommendation> actions(Cause cause) {
        return Arrays.stream(Recommendation.values()).filter(a -> rules.containsKey(new Key(a,cause))).toList();
    }

    List<Recommendation> eligible(Candidate candidate, EvidenceSnapshot evidence, Review revision) {
        var available = actions(candidate.cause());
        if (!available.contains(ESCALATE_TO_OPERATOR)) return available;
        var support = candidate.support().stream().map(id -> evidence.items().get(UUID.fromString(id))).toList();
        boolean grounded = support.stream().allMatch(item ->
                EvidenceRelation.classify(candidate.cause(),item,evidence) == EvidenceRelation.SUPPORTING);
        boolean unopposed = candidate.against().isEmpty() && evidence.items().values().stream()
                .noneMatch(item -> EvidenceRelation.classify(candidate.cause(),item,evidence) == EvidenceRelation.OPPOSING);
        boolean corroborated = grounded && candidate.confidence() == Confidence.HIGH
                && support.stream().map(item -> item.provenance().sourceId()).distinct().count() >= 2;
        boolean outage = grounded && candidate.cause() == SERVICE_UNAVAILABLE && support.stream()
                .anyMatch(item -> item.key().equals("availability_ratio")
                        && item.value() instanceof Evidence.Measurement m && m.amount().signum() == 0);
        // Only the preceding independent safety rejection can unlock the revision fallback.
        boolean unsafe = revision != null && revision.verdict() == Disposition.REJECT
                && revision.issues().contains(Issue.UNSAFE_ADVICE)
                && !Collections.disjoint(candidate.support(),revision.evidenceIds());
        if (grounded && (unsafe || unopposed && (outage || corroborated))) return available;
        return available.stream().filter(action -> action != ESCALATE_TO_OPERATOR).toList();
    }

    private static Optional<Candidate> match(Analysis analysis, Cause cause, List<String> refs) {
        if (analysis.sufficiency() != Sufficiency.SUFFICIENT) return Optional.empty();
        return analysis.ranked().stream().filter(c -> c.cause() == cause && c.support().containsAll(refs)).findFirst();
    }

    Optional<Advice> assemble(ActionPlan plan, Analysis analysis, EvidenceSnapshot evidence) {
        return assemble(plan,analysis,evidence,null);
    }

    Optional<Advice> assemble(ActionPlan plan, Analysis analysis, EvidenceSnapshot evidence, Review revision) {
        if (!DiagnosisAgent.supported(analysis,evidence)) return Optional.empty();
        var steps = new ArrayList<Suggestion>();
        for (var selection : plan.priorities()) {
            var rule = rules.get(new Key(selection.action(),selection.cause()));
            var candidate = match(analysis,selection.cause(),selection.evidenceIds());
            if (rule == null || candidate.isEmpty()
                    || !eligible(candidate.get(),evidence,revision).contains(selection.action())) return Optional.empty();
            steps.add(new Suggestion(selection.cause(),selection.action(),rule.benefit(),rule.risk(candidate.get()),
                    rule.prerequisite(),rule.verification(selection.evidenceIds(),evidence),selection.evidenceIds()));
        }
        return Optional.of(new Advice(steps));
    }

    Set<Issue> violations(Advice advice, Analysis analysis, EvidenceSnapshot evidence) {
        return violations(advice,analysis,evidence,null);
    }

    Set<Issue> violations(Advice advice, Analysis analysis, EvidenceSnapshot evidence, Review revision) {
        var issues = EnumSet.noneOf(Issue.class);
        for (var step : advice.priorities()) {
            var rule = rules.get(new Key(step.action(),step.cause()));
            var candidate = match(analysis,step.cause(),step.evidenceIds());
            if (rule == null || candidate.isEmpty()) {
                issues.add(Issue.UNSUPPORTED_CLAIM);
                continue;
            }
            if (!eligible(candidate.get(),evidence,revision).contains(step.action())) issues.add(Issue.UNSAFE_ADVICE);
            if (step.benefit() != rule.benefit()) issues.add(Issue.UNSUPPORTED_CLAIM);
            if (step.risk() != rule.risk(candidate.get()) || step.prerequisite() != rule.prerequisite())
                issues.add(Issue.UNSAFE_ADVICE);
            if (step.verification() != rule.verification(step.evidenceIds(),evidence))
                issues.add(Issue.MISSING_VERIFICATION);
        }
        return Set.copyOf(issues);
    }
}
