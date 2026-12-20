package com.opsirra.database.internal;

import com.opsirra.database.DatabaseDiagnostics.*;
import java.util.concurrent.*;
import static java.util.concurrent.TimeUnit.*;

/** A monotonic request deadline, shortened for a single blocking operation at a time. */
public final class Budget implements AutoCloseable {
    private final long end;
    private final ScheduledExecutorService clock;
    private ScheduledFuture<?> timer;
    private long generation;
    private Runnable abort;
    private Thread worker;
    private long limit;
    private volatile boolean expired;

    Budget(long nanos, ScheduledExecutorService clock) {
        this.end = System.nanoTime() + nanos;
        this.clock = clock;
        limit = end;
    }

    synchronized void start() {
        worker = Thread.currentThread();
        overall();
    }

    public synchronized void onAbort(Runnable action) {
        abort = action;
        check();
    }

    public synchronized void connect() { arm(Math.min(end, System.nanoTime() + SECONDS.toNanos(3))); }
    public synchronized void query() { arm(Math.min(end, System.nanoTime() + SECONDS.toNanos(2))); }
    public synchronized void overall() { arm(end); }

    private void arm(long deadline) {
        check();
        limit = deadline;
        if (timer != null) timer.cancel(false);
        long ticket = ++generation;
        timer = clock.schedule(() -> expire(ticket), deadline - System.nanoTime(), NANOSECONDS);
    }

    private synchronized void expire(long ticket) {
        if (ticket != generation) return;
        expired = true;
        worker.interrupt();
        if (abort != null) abort.run();
    }

    public void check() {
        if (expired || System.nanoTime() >= limit)
            throw new DiagnosticsPort.Failure(Status.TIMEOUT, Reason.DEADLINE);
        if (Thread.currentThread().isInterrupted())
            throw new DiagnosticsPort.Failure(Status.CANCELLED, Reason.EXECUTION);
    }

    long remaining() { return end - System.nanoTime(); }
    boolean expired() { return expired || remaining() <= 0; }
    synchronized void cancel() {
        expired = true;
        // A caller may time out before its worker starts. In that case start() fails closed.
        if (worker != null) {
            long ticket = generation;
            clock.execute(() -> expire(ticket));
        }
    }

    @Override public synchronized void close() {
        generation++;
        if (timer != null) timer.cancel(false);
        worker = null;
        abort = null;
    }
}
