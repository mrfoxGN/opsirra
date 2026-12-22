package com.opsirra.reasoning;

import com.opsirra.ai.Agent;
import com.opsirra.reasoning.InvestigationReport.*;
import com.opsirra.incident.Incidents.IncidentOpened;
import com.opsirra.investigation.*;
import com.opsirra.investigation.Execution.Failure;
import com.opsirra.investigation.InvestigationAgent.*;
import com.opsirra.investigation.InvestigationEngine.*;
import com.opsirra.reasoning.Reasoning.*;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;

/** Explicit invocation only. The engine owns admission, the durable claim and every collector attempt. */
@Service
public final class Orchestrator {
    private final InvestigationEngine engine;
    private final ReasoningService reasoning;
    private final DiagnosisAgent diagnosis;
    private final ResolutionAgent resolution;
    private final ValidationAgent validation;

    public Orchestrator(InvestigationEngine engine, ReasoningService reasoning) {
        this.engine = engine;
        this.reasoning = reasoning;
        diagnosis = new DiagnosisAgent(reasoning);
        resolution = new ResolutionAgent(reasoning);
        validation = new ValidationAgent(reasoning);
    }

    public Investigations.Run execute(UUID requestId, Investigation investigation, IncidentOpened incident,
                                      Set<Collector> authorized, Cancellation cancellation) {
        return dispatch(requestId,investigation,incident,authorized,cancellation,false);
    }

    /** Full advisory workflow. Load its durable report by the returned canonical investigation ID. */
    public Investigations.Run investigate(UUID requestId, Investigation investigation, IncidentOpened incident,
                                          Set<Collector> authorized, Cancellation cancellation) {
        return dispatch(requestId,investigation,incident,authorized,cancellation,true);
    }

    private Investigations.Run dispatch(UUID requestId, Investigation investigation, IncidentOpened incident,
                                       Set<Collector> authorized, Cancellation cancellation, boolean full) {
        var scope = incident.scope();
        if (!investigation.incidentId().equals(incident.incidentId())
                || !investigation.serviceId().equals(scope.serviceId())
                || !investigation.environment().equals(scope.environment())
                || !scope.ruleType().matches("[A-Z][A-Z0-9_]{0,63}"))
            throw new IllegalArgumentException("Incident outside investigation scope");

        var available = EnumSet.noneOf(Collector.class);
        for (var collector : Set.copyOf(authorized)) {
            var capability = capability(collector);
            var candidates = engine.candidates(Role.COLLECTOR, capability);
            if (candidates.size() == 1 && candidates.getFirst().id().value().equals(capability.value())
                    && engine.eligible(investigation, Role.COLLECTOR, capability))
                available.add(collector);
        }
        return engine.execute(requestId,investigation,new Workflow(scope.ruleType(),available,full),cancellation);
    }

    private final class Workflow implements StagePlanner {
        private final String incidentType;
        private final EnumSet<Collector> available;
        private final boolean full;
        private Phase phase = Phase.ORCHESTRATION;
        private Analysis analysis;
        private Advice advice;
        private Review revision;

        Workflow(String incidentType, EnumSet<Collector> available, boolean full) {
            this.incidentType = incidentType;
            this.available = available;
            this.full = full;
        }

        public Next next(Investigation context, EvidenceSnapshot snapshot, List<Investigations.Recorded> history,
                         Cancellation token) {
            if (phase == Phase.DIAGNOSIS && snapshot.items().isEmpty()) {
                if (available.isEmpty()) return new Stop(Failure.UNAVAILABLE);
                phase = Phase.ORCHESTRATION;
            }
            var input = new PlanningContext(incidentType,history,analysis,advice,revision);
            var current = phase;
            Agent.Result<? extends Reasoning> result = switch (phase) {
                case ORCHESTRATION -> {
                    var grants = analysis == null ? available : Set.copyOf(analysis.request());
                    yield reasoning.propose(context,snapshot,grants,CollectionDecision.class,token,input);
                }
                case DIAGNOSIS -> diagnosis.analyze(context,snapshot,available,token,input);
                case RESOLUTION -> resolution.recommend(context,snapshot,token,input);
                case VALIDATION -> validation.review(context,snapshot,token,input);
            };
            var status = result.status();
            if (status == Agent.Status.BUDGET_EXHAUSTED) return new Stop(Failure.LIMIT);
            var next = switch (status) {
                case SUCCESS -> advance(context,result.value());
                case TIMEOUT -> new Stop(Failure.DEADLINE);
                case CANCELLED -> new Stop(Failure.CANCELLED);
                case AI_DISABLED, MISCONFIGURED, UNAVAILABLE -> new Stop(Failure.UNAVAILABLE);
                case BUSY -> new Stop(Failure.BUSY);
                case BUDGET_EXHAUSTED, INPUT_TOO_LARGE, OUTPUT_TOO_LARGE -> new Stop(Failure.LIMIT);
                case INVALID_OUTPUT -> new Stop(Failure.INVALID_OUTPUT);
                case INTERNAL_ERROR -> new Stop(Failure.INTERNAL_ERROR);
            };
            if (!full) return next;
            var value = result.value();
            var entry = new Entry(current,incidentType,status,value instanceof CollectionDecision c ? c : null,
                    value instanceof Analysis a ? a : null,value instanceof Advice a ? a : null,
                    value instanceof Review r ? r : null);
            return new Checkpoint(entry,next);
        }

        private Next advance(Investigation context, Reasoning output) {
            return switch (output) {
                case CollectionDecision round -> {
                    if (full && round.finish()) yield new Stop(Failure.UNAVAILABLE);
                    if (full) phase = Phase.DIAGNOSIS;
                    analysis = null;
                    yield stage(round,available,reasoning.deadline(context));
                }
                case Analysis assessment -> {
                    analysis = assessment;
                    if (assessment.sufficiency() == Sufficiency.INSUFFICIENT) yield new Stop(Failure.UNAVAILABLE);
                    phase = assessment.sufficiency() == Sufficiency.NEED_MORE ? Phase.ORCHESTRATION : Phase.RESOLUTION;
                    yield Resume.PLANNING;
                }
                case Advice draft -> {
                    advice = draft;
                    phase = Phase.VALIDATION;
                    yield Resume.PLANNING;
                }
                case Review review -> {
                    if (review.verdict() == Disposition.ACCEPT) yield new Stop(Failure.NONE);
                    if (revision != null) yield new Stop(Failure.INVALID_OUTPUT);
                    if (!reasoning.canRevise(context)) yield new Stop(Failure.LIMIT);
                    revision = review;
                    phase = Phase.RESOLUTION;
                    yield Resume.PLANNING;
                }
                default -> new Stop(Failure.INVALID_OUTPUT);
            };
        }
    }

    private static Capability capability(Collector collector) {
        return new Capability(collector.name().toLowerCase(Locale.ROOT));
    }

    private static Next stage(CollectionDecision decision, EnumSet<Collector> available, Instant end) {
        if (decision.finish()) return new Stop(decision.evidenceIds().isEmpty() ? Failure.UNAVAILABLE : Failure.NONE);
        if (!Instant.now().isBefore(end)) return new Stop(Failure.DEADLINE);
        var steps = new ArrayList<Step>();
        for (var action : decision.actions()) {
            var collector = Collector.valueOf(action.name());
            // The service, window and collector arguments are immutable for this run.
            if (!available.remove(collector)) return new Stop(Failure.INVALID_OUTPUT);
            int outputs = switch (collector) {
                case METRICS, LOGS -> 6;
                case DATABASE -> 60;
            };
            steps.add(new Step(Role.COLLECTOR,capability(collector),new Execution.Budget(end,outputs)));
        }
        return new Stage(steps);
    }
}
