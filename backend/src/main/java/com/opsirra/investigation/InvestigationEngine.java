package com.opsirra.investigation;

import com.opsirra.investigation.InvestigationAgent.*;
import java.util.*;

public interface InvestigationEngine {
    record Step(Role role, Capability capability, Execution.Budget budget) {
        public Step {
            Objects.requireNonNull(role);
            Objects.requireNonNull(capability);
            Objects.requireNonNull(budget);
        }
    }

    /** One trusted, ordered plan per stable request identity. */
    record Plan(UUID requestId, Investigation context, List<Step> steps) {
        public Plan {
            Objects.requireNonNull(requestId);
            Objects.requireNonNull(context);
            steps = List.copyOf(steps);
            if (steps.isEmpty() || steps.size() > 64 ||
                    steps.stream().anyMatch(s -> s.budget().deadline().isAfter(context.deadline())) ||
                    steps.stream().filter(s -> s.role() == Role.COLLECTOR)
                            .mapToLong(s -> s.budget().maxOutputs()).sum() > 100)
                throw new IllegalArgumentException("Invalid investigation plan");
        }
    }

    /** The caller declares independence within a stage. Stage order expresses dependencies. */
    record Stage(List<Step> steps) implements Next {
        public Stage {
            steps = List.copyOf(steps);
            if (steps.isEmpty() || steps.size() > 64) throw new IllegalArgumentException("Invalid stage size");
        }
    }

    record StagedPlan(UUID requestId, Investigation context, List<Stage> stages) {
        public StagedPlan {
            stages = List.copyOf(stages);
            if (stages.size() > 64) throw new IllegalArgumentException("Too many stages");
            new Plan(requestId,context,stages.stream().flatMap(stage -> stage.steps().stream()).toList());
        }
    }

    sealed interface Next permits Stage, Stop, Checkpoint, Resume {}

    /** Workers return typed decisions. Only the owner coordinator may append them. */
    record Checkpoint(Investigations.Decision decision, Next next) implements Next {
        public Checkpoint {
            Objects.requireNonNull(decision);
            Objects.requireNonNull(next);
            if (next instanceof Checkpoint) throw new IllegalArgumentException("Nested checkpoint");
        }
    }

    enum Resume implements Next { PLANNING }

    record Stop(Execution.Failure failure) implements Next {
        public Stop {
            Objects.requireNonNull(failure);
            if (failure == Execution.Failure.OWNER_LOST) throw new IllegalArgumentException("Reserved owner failure");
        }
    }

    /** Invoked only by the current owner, before collection and after each committed stage. */
    @FunctionalInterface
    interface StagePlanner {
        Next next(Investigation context, EvidenceSnapshot snapshot, List<Investigations.Recorded> history,
                  Cancellation cancellation);
    }

    Investigations.Run execute(UUID requestId, Investigation context, StagePlanner planner, Cancellation cancellation);

    /** Admission failed before this caller created or claimed any durable work. */
    final class Busy extends java.util.concurrent.RejectedExecutionException {
        public Busy() { super("Investigation capacity unavailable"); }
    }

    boolean eligible(Investigation context, Role role, Capability capability);
    List<Metadata> candidates(Role role, Capability capability);
    default Investigations.Run execute(Plan plan, Cancellation cancellation) {
        var stages = plan.steps().stream().map(step -> new Stage(List.of(step))).toList();
        return execute(new StagedPlan(plan.requestId(),plan.context(),stages),cancellation);
    }

    Investigations.Run execute(StagedPlan plan, Cancellation cancellation);
}
