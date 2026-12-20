package com.opsirra.investigation.internal;

import com.opsirra.investigation.InvestigationEngine.Busy;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** One monitor reserves all three limits atomically. No submitted work waits in an executor. */
@Component
final class AgentCapacity {
    private final int investigations;
    private final int perRun;
    private final int global;
    private int admitted;
    private final Set<Thread> workers = new HashSet<>();
    private volatile boolean closing;

    AgentCapacity(@Value("${opsirra.investigation.max-concurrent:2}") int investigations,
                  @Value("${opsirra.investigation.max-agents-per-run:3}") int perRun,
                  @Value("${opsirra.investigation.max-agents-global:4}") int global) {
        if (investigations < 1 || perRun < 1 || global < 1)
            throw new IllegalArgumentException("Investigation limits must be positive");
        this.investigations = investigations;
        this.perRun = perRun;
        this.global = global;
    }

    synchronized Admission admit() {
        if (closing || admitted >= investigations) throw new Busy();
        admitted++;
        return new Admission();
    }

    boolean closing() { return closing; }

    final class Admission implements AutoCloseable {
        private int active;
        private boolean finished;

        Thread launch(Runnable work) {
            synchronized (AgentCapacity.this) {
                if (closing || finished || active >= perRun || workers.size() >= global) return null;
                var worker = Thread.ofVirtual().unstarted(() -> {
                    try {
                        work.run();
                    } finally {
                        exited(Thread.currentThread());
                    }
                });
                workers.add(worker);
                active++;
                try {
                    worker.start();
                    return worker;
                } catch (RuntimeException | Error failure) {
                    exited(worker);
                    throw failure;
                }
            }
        }

        private void exited(Thread worker) {
            synchronized (AgentCapacity.this) {
                workers.remove(worker);
                active--;
                if (finished && active == 0) admitted--;
                AgentCapacity.this.notifyAll();
            }
        }

        @Override public void close() {
            synchronized (AgentCapacity.this) {
                if (finished) return;
                finished = true;
                if (active == 0) admitted--;
                AgentCapacity.this.notifyAll();
            }
        }
    }

    void shutdown() {
        List<Thread> threads;
        synchronized (this) {
            closing = true;
            threads = List.copyOf(workers);
        }
        threads.forEach(Thread::interrupt);
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        synchronized (this) {
            while (admitted > 0) {
                long remaining = end - System.nanoTime();
                if (remaining <= 0) break;
                try {
                    TimeUnit.NANOSECONDS.timedWait(this,remaining);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }
}
