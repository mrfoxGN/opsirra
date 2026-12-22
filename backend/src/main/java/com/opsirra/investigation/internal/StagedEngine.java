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

    public boolean eligible(Investigation context, Role role, Capability capability) {
        var matches = registry.matching(role, capability);
        return matches.size() == 1 && matches.getFirst().agent().eligible(context);
    }

    public List<Metadata> candidates(Role role, Capability capability) {
        return registry.matching(role, capability).stream().map(AgentRegistry.Entry::metadata).toList();
    }

    @Override public void close() { capacity.shutdown(); }

    public Run execute(StagedPlan plan, Cancellation cancellation) {
        return dispatch(plan.requestId(),plan.context(),plan.stages(),null,cancellation);
    }

    public Run execute(UUID requestId, Investigation context, StagePlanner planner, Cancellation cancellation) {
        return dispatch(requestId,context,List.of(),Objects.requireNonNull(planner),cancellation);
    }

    private Run dispatch(UUID requestId, Investigation context, List<Stage> stages, StagePlanner planner,
                         Cancellation cancellation) {
        Objects.requireNonNull(cancellation);
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Dispatch requires a transaction-free caller");
        try (var admission = capacity.admit()) {
            var run = runs.create(requestId,context);
            return coordinate(run,stages,planner,cancellation,admission);
        }
    }

    private Run coordinate(Run run, List<Stage> stages, StagePlanner planner, Cancellation cancellation,
                           AgentCapacity.Admission admission) {
        if (run.status() != PENDING) return run;
        var id = run.context().id();
        try {
            run = runs.start(id);
        } catch (InvestigationStore.ClaimConflict conflict) {
            return runs.expirePendingOrRead(id);
        }
        var session = new Session(run.context(), cancellation);
        try {
            return session.execute(stages,planner,admission);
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

        Run execute(List<Stage> stages, StagePlanner planner, AgentCapacity.Admission admission) {
            int checkpoints = 0;
            var fixed = stages.iterator();
            var scheduled = new ArrayList<Step>();
            List<Investigations.Recorded> records = List.of();
            while (planner != null || fixed.hasNext()) {
                if (stopping()) return stopped(stop);
                Stage stage;
                if (planner == null) stage = fixed.next();
                else {
                    Next next = plan(planner,records,admission);
                    if (stopping()) return stopped(stop);
                    if (next instanceof Checkpoint checkpoint) {
                        if (++checkpoints > 8) return finishPlanning(Failure.LIMIT);
                        runs.checkpoint(context,checkpoints,checkpoint.decision());
                        next = checkpoint.next();
                        if (next == Resume.PLANNING) continue;
                    }
                    if (next == Resume.PLANNING) return finishPlanning(Failure.INVALID_OUTPUT);
                    if (next instanceof Stop end) return finishPlanning(end.failure());
                    stage = (Stage) next;
                    if (stage.steps().stream().anyMatch(step -> step.role() != Role.COLLECTOR)
                            || stage.steps().stream().map(Step::capability).distinct().count() != stage.steps().size())
                        return finishPlanning(Failure.INVALID_OUTPUT);
                    scheduled.addAll(stage.steps());
                    if (scheduled.size() > 64 || scheduled.stream().mapToLong(s -> s.budget().maxOutputs()).sum() > 100)
                        return finishPlanning(Failure.LIMIT);
                }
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
                if (planner != null) {
                    records = List.copyOf(runs.history(context.id()));
                    snapshot = EvidenceSnapshot.aggregate(context.id(),records);
                } else if (jobs.stream().anyMatch(j -> j.result != null && !j.result.outputs().isEmpty()
                        && j.request.attempt().agent().role() == Role.COLLECTOR))
                    snapshot = runs.snapshot(context.id());
            }
            if (stopping()) return stopped(stop);
            return runs.finish(context.id(),firstFailure == Failure.NONE ? COMPLETED : retained ? PARTIAL : FAILED,
                    firstFailure);
        }

        private Run finishPlanning(Failure reason) {
            if (reason == Failure.CANCELLED || reason == Failure.DEADLINE && !retained) return stopped(reason);
            if (reason == Failure.NONE && snapshot.items().isEmpty()) reason = Failure.UNAVAILABLE;
            issue(reason);
            return runs.finish(context.id(),firstFailure == Failure.NONE ? COMPLETED : retained ? PARTIAL : FAILED,
                    firstFailure);
        }

        // Keep claim renewal and cancellation on the coordinator while inference occupies a bounded worker.
        private Next plan(StagePlanner planner, List<Investigations.Recorded> records, AgentCapacity.Admission admission) {
            var current = snapshot;
            var task = new FutureTask<>(() -> planner.next(context,current,records,
                    () -> Thread.currentThread().isInterrupted() || capacity.closing()
                            || !Instant.now().isBefore(context.deadline())));
            var waitingSince = System.nanoTime();
            boolean launched = false;
            try {
                while (!stopping()) {
                    heartbeat();
                    if (!launched) {
                        launched = admission.launch(task) != null;
                        if (!launched) {
                            if (System.nanoTime() - waitingSince >= TimeUnit.MILLISECONDS.toNanos(250))
                                return new Stop(Failure.BUSY);
                            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                            continue;
                        }
                    }
                    try {
                        var next = task.get(10,TimeUnit.MILLISECONDS);
                        return next == null ? new Stop(Failure.INVALID_OUTPUT) : next;
                    } catch (TimeoutException pending) {
                        // Continue renewing even when a model takes longer than the owner lease.
                    }
                }
                return new Stop(stop);
            } catch (InterruptedException interruptedWait) {
                interrupted = true;
                return new Stop(Failure.CANCELLED);
            } catch (ExecutionException failed) {
                return new Stop(Failure.INTERNAL_ERROR);
            } finally {
                task.cancel(true);
            }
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
