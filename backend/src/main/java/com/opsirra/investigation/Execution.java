package com.opsirra.investigation;

import com.opsirra.investigation.InvestigationAgent.*;
import java.time.*;
import java.util.*;

/** One independently correlated attempt. All collections are immutable snapshots. */
public final class Execution {
    private Execution() {}

    public record Attempt(UUID id, Investigation.Id investigationId, Metadata agent, Capability capability) {
        public Attempt {
            Objects.requireNonNull(id);
            Objects.requireNonNull(investigationId);
            if (!agent.capabilities().contains(capability))
                throw new IllegalArgumentException("Undeclared capability");
        }
    }

    public record Budget(Instant deadline, int maxOutputs) {
        public Budget {
            Objects.requireNonNull(deadline);
            if (maxOutputs < 1) throw new IllegalArgumentException("Empty output budget");
        }
    }

    public record Request(Investigation context, Attempt attempt, Budget budget, EvidenceSnapshot snapshot) {
        public Request(Investigation context, Attempt attempt, Budget budget, Map<UUID,Evidence> inputs) {
            this(context,attempt,budget,new EvidenceSnapshot(context.id(),inputs,new EvidenceSnapshot.Omissions(0,0,0)));
        }

        public Map<UUID,Evidence> inputs() { return snapshot.items(); }

        public Request {
            if (!attempt.investigationId().equals(context.id()) || budget.deadline().isAfter(context.deadline()))
                throw new IllegalArgumentException("Attempt outside investigation");
            if (!context.id().equals(snapshot.investigationId()))
                throw new IllegalArgumentException("Foreign snapshot");
            var inputs = snapshot.items();
            inputs.forEach((id, evidence) -> {
                var producer = evidence.provenance().producer();
                if (!id.equals(evidence.id()) || !producer.investigationId().equals(context.id())
                        || producer.id().equals(attempt.id()))
                    throw new IllegalArgumentException("Invalid input provenance");
            });
            if (attempt.agent().role() == Role.REASONER && inputs.isEmpty())
                throw new IllegalArgumentException("Reasoning requires evidence");
        }
    }

    public sealed interface Output permits Evidence, Conclusion {}

    public record Conclusion(String summary, Set<UUID> evidenceIds) implements Output {
        public Conclusion {
            evidenceIds = Set.copyOf(evidenceIds);
            if (summary == null || summary.isBlank() || evidenceIds.isEmpty())
                throw new IllegalArgumentException("Missing conclusion or citations");
        }
    }

    public enum Status { SUCCESS, PARTIAL, FAILED, CANCELLED, TIMEOUT }
    public enum Failure { NONE, UNAVAILABLE, PERMISSION_DENIED, UNSUPPORTED, INVALID_INPUT, INVALID_OUTPUT,
                          BUSY, LIMIT, DEADLINE, CANCELLED, INTERNAL_ERROR, OWNER_LOST }

    public record Result(Request request, Status status, Failure failure, Duration elapsed, List<Output> outputs) {
        public Result {
            Objects.requireNonNull(request);
            Objects.requireNonNull(failure);
            outputs = List.copyOf(outputs);
            boolean consistent = switch (status) {
                case SUCCESS -> failure == Failure.NONE;
                case PARTIAL -> failure != Failure.OWNER_LOST && failure != Failure.NONE && !outputs.isEmpty();
                case CANCELLED -> failure == Failure.CANCELLED && outputs.isEmpty();
                case TIMEOUT -> failure == Failure.DEADLINE && outputs.isEmpty();
                case FAILED -> failure != Failure.OWNER_LOST && failure != Failure.NONE && failure != Failure.CANCELLED
                        && failure != Failure.DEADLINE && outputs.isEmpty();
            };
            if (!consistent || elapsed.isNegative() || outputs.size() > request.budget().maxOutputs())
                throw new IllegalArgumentException("Invalid execution outcome");
            var ids = new HashSet<>(request.inputs().keySet());
            for (var output : outputs) {
                boolean valid = switch (output) {
                    case Evidence e -> e.provenance().producer().equals(request.attempt()) && ids.add(e.id());
                    case Conclusion c -> request.attempt().agent().role() == Role.REASONER
                            && request.inputs().keySet().containsAll(c.evidenceIds());
                };
                if (!valid) throw new IllegalArgumentException("Invalid output provenance");
            }
        }
    }
}
