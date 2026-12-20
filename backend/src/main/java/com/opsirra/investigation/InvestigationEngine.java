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
    record Stage(List<Step> steps) {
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

    /** Admission failed before this caller created or claimed any durable work. */
    final class Busy extends java.util.concurrent.RejectedExecutionException {
        public Busy() { super("Investigation capacity unavailable"); }
    }

    List<Metadata> candidates(Role role, Capability capability);
    default Investigations.Run execute(Plan plan, Cancellation cancellation) {
        var stages = plan.steps().stream().map(step -> new Stage(List.of(step))).toList();
        return execute(new StagedPlan(plan.requestId(),plan.context(),stages),cancellation);
    }

    Investigations.Run execute(StagedPlan plan, Cancellation cancellation);
}
