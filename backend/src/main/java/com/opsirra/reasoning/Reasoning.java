package com.opsirra.reasoning;

import java.util.*;

/** Closed response vocabulary. No model-supplied arguments or executable text. */
public sealed interface Reasoning {
    enum Collector { METRICS, LOGS, DATABASE }
    enum Action { METRICS, LOGS, DATABASE, FINISH }
    enum Gap {
        AVAILABILITY, ERROR_RATE, LOG_INDICATORS, DATABASE_HEALTH;
        Collector collector() {
            return switch (this) {
                case AVAILABILITY, ERROR_RATE -> Collector.METRICS;
                case LOG_INDICATORS -> Collector.LOGS;
                case DATABASE_HEALTH -> Collector.DATABASE;
            };
        }
    }
    enum Cause { SERVICE_UNAVAILABLE, HTTP_ERRORS, DATABASE_UNAVAILABLE, CONNECTION_PRESSURE, LOCK_CONTENTION, SLOW_OPERATIONS }
    enum Assessment { HYPOTHESES, INSUFFICIENT_EVIDENCE }
    enum Recommendation { REVIEW_SERVICE_HEALTH, REVIEW_ERROR_RATE, REVIEW_DATABASE_CAPACITY, REVIEW_LOCKS,
                          ESCALATE_TO_OPERATOR, INSUFFICIENT_EVIDENCE }
    enum Verdict { CONFIRMED, REFUTED, INCONCLUSIVE, INSUFFICIENT_EVIDENCE }

    record Decision(Action action) implements Reasoning {
        public Decision { Objects.requireNonNull(action); }
    }

    /** A single atomic collection round. FINISH alone with no citations signals insufficient evidence. */
    record CollectionDecision(List<Action> actions, List<String> evidenceIds) implements Reasoning {
        public CollectionDecision {
            actions = List.copyOf(actions);
            if (actions.isEmpty() || actions.size() > 3 || Set.copyOf(actions).size() != actions.size()
                    || actions.contains(Action.FINISH) && actions.size() != 1)
                throw new IllegalArgumentException("Invalid collection round");
            evidenceIds = references(evidenceIds, evidenceIds.isEmpty());
        }

        boolean finish() { return actions.getFirst() == Action.FINISH; }
    }

    record AdditionalEvidence(Collector collector, Gap gap) implements Reasoning {
        public AdditionalEvidence {
            if (collector != gap.collector()) throw new IllegalArgumentException("Incompatible evidence request");
        }
    }

    record Hypothesis(Cause cause, List<String> evidenceIds) {
        public Hypothesis {
            Objects.requireNonNull(cause);
            evidenceIds = references(evidenceIds, false);
        }
    }

    /** List order is rank, most likely first. Only a separate validation can confirm a cause. */
    record Diagnosis(Assessment assessment, List<Hypothesis> hypotheses) implements Reasoning {
        public Diagnosis {
            Objects.requireNonNull(assessment);
            hypotheses = List.copyOf(hypotheses);
            if (hypotheses.size() > 3 || hypotheses.isEmpty() != (assessment == Assessment.INSUFFICIENT_EVIDENCE)
                    || hypotheses.stream().map(Hypothesis::cause).distinct().count() != hypotheses.size())
                throw new IllegalArgumentException("Invalid hypothesis ranking");
        }
    }

    record Resolution(Recommendation recommendation, List<String> evidenceIds) implements Reasoning {
        public Resolution {
            Objects.requireNonNull(recommendation);
            evidenceIds = references(evidenceIds, recommendation == Recommendation.INSUFFICIENT_EVIDENCE);
        }
    }

    record Validation(Cause cause, Verdict verdict, List<String> evidenceIds) implements Reasoning {
        public Validation {
            Objects.requireNonNull(cause);
            Objects.requireNonNull(verdict);
            evidenceIds = references(evidenceIds, verdict == Verdict.INSUFFICIENT_EVIDENCE);
        }
    }

    enum Confidence { LOW, MEDIUM, HIGH }
    enum Sufficiency { SUFFICIENT, NEED_MORE, INSUFFICIENT }
    enum Benefit { RESTORE_AVAILABILITY, REDUCE_ERRORS, REDUCE_CONTENTION, REDUCE_LATENCY, CLARIFY_CAUSE }
    enum Risk { DELAYED_RECOVERY, SERVICE_DISRUPTION, INCREASED_LOAD, FALSE_POSITIVE }
    enum Prerequisite { OWNER_APPROVAL, READ_ONLY_ACCESS, VERIFIED_BACKUP, MAINTENANCE_WINDOW }
    enum Check { RECHECK_AVAILABILITY, RECHECK_ERROR_RATE, RECHECK_DATABASE, RECHECK_LOGS }
    enum Disposition { ACCEPT, REJECT, REVISE }
    enum Issue { CONTRADICTION, UNSUPPORTED_CLAIM, UNSAFE_ADVICE, MISSING_VERIFICATION, INSUFFICIENT_EVIDENCE }

    record Candidate(Cause cause, Confidence confidence, List<String> support, List<String> against) {
        public Candidate {
            Objects.requireNonNull(cause);
            Objects.requireNonNull(confidence);
            support = references(support,false);
            against = references(against,against.isEmpty());
            if (!Collections.disjoint(support,against) || confidence == Confidence.HIGH && !against.isEmpty())
                throw new IllegalArgumentException("Inconsistent hypothesis");
        }
    }

    /** Rank is list position. Correlated observations never establish causality. */
    record Analysis(Sufficiency sufficiency, List<Candidate> ranked, List<String> correlation,
                    List<Gap> unknown, List<Collector> request) implements Reasoning {
        public Analysis {
            Objects.requireNonNull(sufficiency);
            ranked = List.copyOf(ranked);
            correlation = references(correlation,correlation.isEmpty());
            unknown = List.copyOf(unknown);
            request = List.copyOf(request);
            if (ranked.size() > 3 || ranked.stream().map(Candidate::cause).distinct().count() != ranked.size()
                    || correlation.size() == 1 || Set.copyOf(unknown).size() != unknown.size()
                    || Set.copyOf(request).size() != request.size()
                    || (sufficiency == Sufficiency.NEED_MORE) != !request.isEmpty()
                    || !unknown.stream().map(Gap::collector).toList().containsAll(request)
                    || sufficiency == Sufficiency.SUFFICIENT && ranked.isEmpty()
                    || sufficiency != Sufficiency.SUFFICIENT && unknown.isEmpty())
                throw new IllegalArgumentException("Invalid assessment");
        }
    }

    /** Transient model output. Only the assembled Advice is eligible for persistence. */
    record Selection(Cause cause, Recommendation action, List<String> evidenceIds) {
        public Selection {
            Objects.requireNonNull(cause);
            Objects.requireNonNull(action);
            if (action == Recommendation.INSUFFICIENT_EVIDENCE) throw new IllegalArgumentException("Missing action");
            evidenceIds = references(evidenceIds,false);
        }
    }

    record ActionPlan(List<Selection> priorities) implements Reasoning {
        public ActionPlan {
            priorities = List.copyOf(priorities);
            if (priorities.isEmpty() || priorities.size() > 3
                    || priorities.stream().map(Selection::action).distinct().count() != priorities.size())
                throw new IllegalArgumentException("Invalid action plan");
        }
    }

    record Suggestion(Cause cause, Recommendation action, Benefit benefit, Risk risk,
                      Prerequisite prerequisite, Check verification, List<String> evidenceIds) {
        public Suggestion {
            Objects.requireNonNull(cause);
            Objects.requireNonNull(action);
            Objects.requireNonNull(benefit);
            Objects.requireNonNull(risk);
            Objects.requireNonNull(prerequisite);
            Objects.requireNonNull(verification);
            evidenceIds = references(evidenceIds,false);
            if (action == Recommendation.INSUFFICIENT_EVIDENCE) throw new IllegalArgumentException("Missing action");
        }
    }

    /** Highest priority first. Only advisory review and escalation choices exist. */
    record Advice(List<Suggestion> priorities) implements Reasoning {
        public Advice {
            priorities = List.copyOf(priorities);
            if (priorities.isEmpty() || priorities.size() > 3
                    || priorities.stream().map(Suggestion::action).distinct().count() != priorities.size())
                throw new IllegalArgumentException("Invalid recommendations");
        }
    }

    record Review(Disposition verdict, List<Issue> issues, List<String> evidenceIds) implements Reasoning {
        public Review {
            Objects.requireNonNull(verdict);
            issues = List.copyOf(issues);
            evidenceIds = references(evidenceIds,false);
            if ((verdict == Disposition.ACCEPT) != issues.isEmpty() || Set.copyOf(issues).size() != issues.size())
                throw new IllegalArgumentException("Inconsistent review");
        }
    }

    private static List<String> references(List<String> ids, boolean insufficient) {
        ids = List.copyOf(ids);
        if (ids.isEmpty() != insufficient || ids.size() > 4 || new HashSet<>(ids).size() != ids.size()
                || ids.stream().anyMatch(id -> !UUID.fromString(id).toString().equals(id)))
            throw new IllegalArgumentException("Invalid evidence references");
        return ids;
    }
}
