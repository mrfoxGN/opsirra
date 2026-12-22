package com.opsirra.investigation;

import java.time.*;
import java.util.*;
import com.opsirra.investigation.Investigation.Id;
import com.opsirra.investigation.Execution.Failure;

/** Durable lifecycle. Only the instance that starts a run may renew, append or finish it. */
public interface Investigations {
    enum Status { PENDING, RUNNING, COMPLETED, PARTIAL, FAILED, CANCELLED, TIMED_OUT, INTERRUPTED }

    record Run(UUID requestId, Investigation context, Status status, Failure failure,
               Instant createdAt, Instant startedAt, Instant completedAt, Instant leaseUntil) {}

    record Recorded(Execution.Attempt attempt, Execution.Status status, Failure failure,
                    Duration elapsed, Instant recordedAt, List<Evidence> evidence) {
        public Recorded { evidence = List.copyOf(evidence); }
    }

    interface Decision {}
    <T extends Decision> List<T> decisions(Id id, Class<T> type);

    Run create(UUID requestId, Investigation context);
    Run get(Id id);
    Run start(Id id);
    Run renew(Id id);
    void record(Execution.Result result);
    List<Recorded> history(Id id);
    default EvidenceSnapshot snapshot(Id id) {
        return EvidenceSnapshot.aggregate(id,history(id));
    }
    Run finish(Id id, Status status, Failure failure);
    Run recover(Id id);
}
