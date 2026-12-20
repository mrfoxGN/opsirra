package com.opsirra.database.internal;

import java.util.concurrent.*;

public final class BudgetTestSupport {
    public static Budget start(ScheduledExecutorService timer) {
        var budget = new Budget(TimeUnit.SECONDS.toNanos(10), timer);
        budget.start();
        return budget;
    }
}
