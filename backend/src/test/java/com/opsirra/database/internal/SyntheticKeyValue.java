package com.opsirra.database.internal;

import com.opsirra.database.ProviderId;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static com.opsirra.database.DatabaseDiagnostics.*;

public class SyntheticKeyValue implements DiagnosticsPort {
    public final CountDownLatch entered = new CountDownLatch(4);
    public final CountDownLatch resume = new CountDownLatch(1);

    public Descriptor descriptor() {
        return new Descriptor(new ProviderId("key-value"), Set.of(Category.KEY_VALUE),
                Set.of(Capability.CONNECTIVITY));
    }

    public boolean approves(String ref, String environment) {
        return ref.matches("cache-[0-4]") && environment.equals("lab")
                || ref.equals("remote") && environment.equals("prod");
    }

    public List<Reading> collect(String ref, Set<Capability> capabilities, Budget budget) {
        if (!ref.equals("cache-0")) {
            entered.countDown();
            try {
                resume.await(8, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new Failure(Status.UNAVAILABLE, Reason.CONNECTION);
        }
        var fact = new Fact("cache.ping", Scope.NODE, null, null, new State(StateCode.REACHABLE));
        return List.of(new Reading(Capability.CONNECTIVITY, Status.SUCCESS, Reason.NONE, Instant.now(), List.of(fact)));
    }
}
