package com.opsirra.investigation.internal;

import com.opsirra.investigation.*;
import com.opsirra.investigation.Execution.*;
import com.opsirra.investigation.InvestigationAgent.*;
import com.opsirra.investigation.Investigations.Run;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.opsirra.investigation.Investigations.Status.*;

@Service
final class StagedEngine implements InvestigationEngine, AutoCloseable {
    private final AgentCapacity capacity;
    private final InvestigationStore runs;
    private final AgentRegistry registry;
    private final ExecutionHistory history;

    StagedEngine(InvestigationStore runs, AgentRegistry registry, ExecutionHistory history, AgentCapacity capacity) {
        this.capacity = capacity;
        this.runs = runs;
        this.registry = registry;
        this.history = history;
    }

    public List<Metadata> candidates(Role role, Capability capability) {
        return registry.matching(role, capability).stream().map(AgentRegistry.Entry::metadata).toList();
    }

    @Override public void close() { capacity.shutdown(); }

    public Run execute(StagedPlan plan, Cancellation cancellation) {
        Objects.requireNonNull(cancellation);
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Dispatch requires a transaction-free caller");
        try (var admission = capacity.admit()) {
            return coordinate(plan,cancellation,admission);
        }
    }

    private Run coordinate(StagedPlan plan, Cancellation cancellation, AgentCapacity.Admission admission) {
        var run = runs.create(plan.requestId(), plan.context());
        if (run.status() != PENDING) return run;
        var id = run.context().id();
        try {
            run = runs.start(id);
        } catch (InvestigationStore.ClaimConflict conflict) {
            return runs.expirePendingOrRead(id);
        }
        var session = new Session(run.context(), cancellation);
        try {
            return session.execute(plan.stages(),admission);
        } catch (InvestigationStore.ClaimConflict conflict) {
            // Neither renew nor finalize on behalf of a lost owner.
            return runs.timeoutOwnedOrRead(id);
        } finally {
            if (session.interrupted) Thread.currentThread().interrupt();
        }
    }

    private final class Session {
        private final Investigation context;
        private final Cancellation cancellation;
        private final Set<UUID> committedIds = new HashSet<>();
        private EvidenceSnapshot snapshot;
        private Failure firstFailure = Failure.NONE;
        private boolean retained;
        private boolean interrupted;

        Session(Investigation context, Cancellation cancellation) {
            this.context = context;
            this.snapshot = EvidenceSnapshot.aggregate(context.id(),List.of());
            this.cancellation = cancellation;
        }

        private long renewal;
        private Failure stop = Failure.NONE;

        Run execute(List<Stage> stages, AgentCapacity.Admission admission) {
            for (var stage : stages) {
                if (stopping()) return stopped(stop);
                var jobs = stage.steps().stream().map(this::prepare).toList();
                coordinateStage(jobs,admission);
                Failure barrier = Failure.NONE;
                boolean stageRetained = false;
                for (var job : jobs) {
                    if (job.result == null) {
                        issue(job.skipped);
                        continue;
                    }
                    if (!stopping()) heartbeat();
                    var result = validate(job.result);
                    runs.record(result);
                    for (var output : result.outputs())
                        if (output instanceof Evidence e) committedIds.add(e.id());
                    stageRetained |= result.status() == Status.SUCCESS || result.status() == Status.PARTIAL;
                    issue(result.failure());
                    if (barrier == Failure.NONE && (result.failure() == Failure.CANCELLED ||
                            result.failure() == Failure.DEADLINE)) barrier = result.failure();
                }
                if (stopping()) return stopped(stop);
                if (barrier != Failure.NONE)
                    return stageRetained ? runs.finish(context.id(),PARTIAL,firstFailure) : stopped(barrier);
                retained |= stageRetained;
                if (jobs.stream().anyMatch(j -> j.result != null && !j.result.outputs().isEmpty()
                        && j.request.attempt().agent().role() == Role.COLLECTOR))
                    snapshot = runs.snapshot(context.id());
            }
            if (stopping()) return stopped(stop);
            return runs.finish(context.id(),firstFailure == Failure.NONE ? COMPLETED : retained ? PARTIAL : FAILED,
                    firstFailure);
        }

        private Job prepare(Step step) {
            var matches = registry.matching(step.role(),step.capability());
            if (matches.isEmpty()) return new Job(Failure.UNSUPPORTED);
            if (step.role() == Role.REASONER && snapshot.items().isEmpty())
                return new Job(snapshot.truncated() ? Failure.LIMIT : Failure.INVALID_INPUT);
            var entry = matches.getFirst();
            var attempt = new Attempt(UUID.randomUUID(),context.id(),entry.metadata(),step.capability());
            try {
                history.validate(attempt);
            } catch (IllegalArgumentException unapproved) {
                return new Job(Failure.INVALID_INPUT);
            }
            var budget = step.budget().deadline().isAfter(context.deadline())
                    ? new Budget(context.deadline(),step.budget().maxOutputs()) : step.budget();
            return new Job(entry.agent(),new Request(context,attempt,budget,snapshot));
        }

        // Only the coordinator writes results. Completion order never selects an evidence ID winner.
        private Result validate(Result result) {
            for (var output : result.outputs()) {
                if (output instanceof Evidence e && committedIds.contains(e.id()))
                    return new Result(result.request(),Status.FAILED,Failure.INVALID_OUTPUT,result.elapsed(),List.of());
            }
            return result;
        }

        private void coordinateStage(List<Job> jobs, AgentCapacity.Admission admission) {
            // Recheck the database claim before each stage, even after a short prior stage.
            renewal = 0;
            long saturatedSince = 0;
            try {
                while (!stopping()) {
                    heartbeat();
                    boolean pending = false;
                    boolean running = false;
                    for (var job : jobs) {
                        if (job.skipped != Failure.NONE || job.result != null) continue;
                        if (stopping()) break;
                        job.poll();
                        if (job.result != null) continue;
                        if (job.thread == null) job.thread = admission.launch(job::run);
                        if (job.thread == null) pending = true;
                        else running = true;
                    }
                    if (!running && !pending) break;
                    if (running) saturatedSince = 0;
                    else if (saturatedSince == 0) saturatedSince = System.nanoTime();
                    else if (System.nanoTime()-saturatedSince >= TimeUnit.MILLISECONDS.toNanos(250)) {
                        for (var job : jobs)
                            if (job.thread == null && job.skipped == Failure.NONE && job.result == null)
                                job.reject(Failure.BUSY);
                        break;
                    }
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                }
            } finally {
                for (var job : jobs)
                    if (job.thread != null && job.result == null)
                        job.reject(stop == Failure.NONE ? Failure.CANCELLED : stop);
            }
        }

        private void heartbeat() {
            if (renewal == 0 || System.nanoTime() - renewal >= 0) {
                renewal = System.nanoTime() + runs.renewalInterval().toNanos();
                runs.renew(context.id());
            }
        }

        private void issue(Failure reason) {
            if (firstFailure == Failure.NONE) firstFailure = reason;
        }

        private Run stopped(Failure reason) {
            return runs.finish(context.id(),reason == Failure.CANCELLED ? CANCELLED : TIMED_OUT,reason);
        }

        private boolean stopping() {
            interrupted |= Thread.interrupted();
            if (stop == Failure.NONE) {
                if (interrupted || capacity.closing() || cancellation.requested()) stop = Failure.CANCELLED;
                else if (!Instant.now().isBefore(context.deadline())) stop = Failure.DEADLINE;
            }
            return stop != Failure.NONE;
        }
    }

    // A worker can only publish a candidate. It has no reference to the session's mutable evidence.
    private final class Job {
        final InvestigationAgent agent;
        final Request request;
        final Failure skipped;
        final long start = System.nanoTime();
        Thread thread;
        Result result;
        volatile Result candidate;
        volatile boolean cancelled;

        Job(Failure skipped) {
            this.skipped = skipped;
            this.agent = null;
            this.request = null;
        }

        Job(InvestigationAgent agent, Request request) {
            this.agent = agent;
            this.request = request;
            this.skipped = Failure.NONE;
        }

        boolean expired() { return !Instant.now().isBefore(request.budget().deadline()); }

        void poll() {
            result = candidate;
            if (result == null && expired()) reject(Failure.DEADLINE);
        }

        void reject(Failure reason) {
            cancelled = true;
            if (thread != null) thread.interrupt();
            result = failure(request,reason,start);
        }

        private boolean stopped() { return cancelled || capacity.closing() || expired(); }

        void run() {
            if (stopped()) return;
            Result completed;
            try {
                completed = checked(agent.execute(request,this::stopped));
            } catch (Throwable failed) {
                // A worker must not leak the provider exception to an uncaught-exception logger.
                completed = failure(request,Failure.INTERNAL_ERROR,start);
                if (failed instanceof VirtualMachineError fatal) {
                    candidate = completed;
                    throw fatal;
                }
            }
            if (!stopped()) candidate = completed;
        }

        private Result checked(Result response) {
            if (response == null || !request.equals(response.request()))
                return failure(request,Failure.INVALID_OUTPUT,start);
            try {
                for (var output : response.outputs())
                    if (output instanceof Evidence e) history.validate(e);
                return new Result(request,response.status(),response.failure(),elapsed(start),response.outputs());
            } catch (IllegalArgumentException invalid) {
                return failure(request,Failure.INVALID_OUTPUT,start);
            }
        }
    }

    private static Duration elapsed(long start) {
        return Duration.ofNanos(System.nanoTime() - start);
    }

    private static Result failure(Request request, Failure reason, long start) {
        var status = switch (reason) {
            case CANCELLED -> Status.CANCELLED;
            case DEADLINE -> Status.TIMEOUT;
            default -> Status.FAILED;
        };
        return new Result(request,status,reason,elapsed(start),List.of());
    }
}
