package com.opsirra.reasoning;

import com.opsirra.ai.Agent;
import com.opsirra.investigation.*;
import com.opsirra.reasoning.Reasoning.*;
import java.util.*;

/** Rebuilt from committed observations and ordered decisions, including superseded drafts. */
public record InvestigationReport(Investigations.Run run, List<Investigations.Recorded> history, List<Entry> decisions) {
    public enum Phase { ORCHESTRATION, DIAGNOSIS, RESOLUTION, VALIDATION }

    public record Entry(Phase phase, String incidentType, Agent.Status status, CollectionDecision selection,
                        Analysis analysis, Advice advice, Review review) implements Investigations.Decision {
        public Entry {
            Objects.requireNonNull(phase);
            Objects.requireNonNull(status);
            if (!incidentType.matches("[A-Z][A-Z0-9_]{0,63}")) throw new IllegalArgumentException("Invalid incident");
            var expected = switch (phase) {
                case ORCHESTRATION -> selection;
                case DIAGNOSIS -> analysis;
                case RESOLUTION -> advice;
                case VALIDATION -> review;
            };
            if ((status == Agent.Status.SUCCESS) != (expected != null)
                    || java.util.stream.Stream.of(selection,analysis,advice,review).filter(Objects::nonNull).count()
                    != (expected == null ? 0 : 1)) throw new IllegalArgumentException("Invalid reasoning checkpoint");
        }
    }

    public InvestigationReport {
        history = List.copyOf(history);
        decisions = List.copyOf(decisions);
    }

    public static InvestigationReport load(Investigations store, Investigation.Id id) {
        return new InvestigationReport(store.get(id),store.history(id),store.decisions(id,Entry.class));
    }

    public boolean validated() {
        return run.status() == Investigations.Status.COMPLETED && !decisions.isEmpty()
                && decisions.getLast().review() != null && decisions.getLast().review().verdict() == Disposition.ACCEPT;
    }

    public List<Evidence> observations() {
        return history.stream().flatMap(row -> row.evidence().stream()).toList();
    }

    public Optional<Analysis> diagnosis() {
        return decisions.reversed().stream().map(Entry::analysis).filter(Objects::nonNull).findFirst();
    }

    public Optional<Advice> approvedAdvice() {
        if (!validated()) return Optional.empty();
        return decisions.reversed().stream().map(Entry::advice).filter(Objects::nonNull).findFirst();
    }

    /** Confirm only directly measured abnormalities. A review never promotes a proposed root cause. */
    public List<Evidence> confirmedFindings() {
        return observations().stream().filter(e -> e.value() instanceof Evidence.Measurement m && switch (e.key()) {
            case "availability_ratio" -> m.amount().compareTo(java.math.BigDecimal.ONE) < 0;
            case "http_5xx_count", "observed_http_5xx_count", "postgresql.locks.waiting_requests",
                 "mysql.innodb_row_lock_current_waits", "transactions.over_30s" -> m.amount().signum() > 0;
            default -> false;
        }).toList();
    }
}
