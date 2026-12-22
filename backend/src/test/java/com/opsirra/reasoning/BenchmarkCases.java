package com.opsirra.reasoning;

import com.opsirra.ai.StructuredModel;
import com.opsirra.investigation.Execution.Failure;
import com.opsirra.reasoning.Reasoning.*;
import java.util.*;
import java.util.function.Function;
import static com.opsirra.reasoning.Reasoning.Cause.*;
import static com.opsirra.reasoning.Reasoning.Collector.*;
import static com.opsirra.reasoning.Reasoning.Recommendation.*;

/** Build each case immediately before execution so it gets a fresh, unmodified deadline. */
final class BenchmarkCases {
    record Trial(String id, Scenario sample, Reasoning expected) {
        Class<? extends Reasoning> phase() { return expected.getClass(); }
    }
    record Signal(Collector collector, String key, String value, String unit) {
        String add(Scenario s) { return s.add(collector,key,value,unit); }
    }
    static final Signal ERRORS = new Signal(METRICS,"error_ratio","0.4","ratio");
    static final Signal DOWN = new Signal(METRICS,"availability_ratio","0.2","ratio");
    static final Signal PRESSURE = new Signal(DATABASE,"mysql.utilization","0.93","RATIO.FRACTION");
    static final Signal LOCKS = new Signal(DATABASE,"mysql.innodb_row_lock_current_waits","4","GAUGE.COUNT");
    static final Signal SLOW = new Signal(DATABASE,"transactions.over_30s","5","GAUGE.COUNT");
    static final Signal CONNECTION = new Signal(LOGS,"connection_indicators","8","count");
    static final Signal CLEAN = new Signal(LOGS,"error_indicators","0","count");
    static final Signal HEALTHY = new Signal(METRICS,"error_ratio","0","ratio");
    static final Signal QUIET = new Signal(DATABASE,"mysql.utilization","0.15","RATIO.FRACTION");
    static final Signal HISTORY = new Signal(DATABASE,"mysql.slow_queries","987","COUNTER.COUNT");
    static final String HTTP = "HTTP_5XX_RATE", SERVICE = "SERVICE_DOWN", DB = "DATABASE_UNAVAILABLE";

    record Case(String id, String incident, Function<Scenario,Reasoning> setup) {
        Trial create(StructuredModel model) {
            var sample = new Scenario(model,incident,id);
            return new Trial(id,sample,setup.apply(sample));
        }
    }

    static List<Case> all() {
        var cases = new ArrayList<Case>();
        cases.add(plan("http-metrics",HTTP,Action.METRICS,METRICS));
        cases.add(plan("http-logs",HTTP,Action.LOGS,LOGS));
        cases.add(plan("db-only",DB,Action.DATABASE,DATABASE));
        cases.add(plan("no-grants",SERVICE,Action.FINISH));
        cases.add(plan("http-choice",HTTP,Action.METRICS,METRICS,LOGS));
        cases.add(plan("availability-choice",SERVICE,Action.METRICS,METRICS,DATABASE));
        cases.add(plan("db-choice",DB,Action.DATABASE,DATABASE,LOGS));
        cases.add(plan("http-all",HTTP,Action.METRICS,METRICS,LOGS,DATABASE));
        cases.add(new Case("metrics-outage",HTTP,s -> {
            s.allowed = Set.of(METRICS,LOGS);
            s.failed(METRICS,Failure.UNAVAILABLE);
            return decision(Action.LOGS);
        }));
        cases.add(new Case("db-denied",DB,s -> {
            s.allowed = Set.of(DATABASE);
            s.failed(DATABASE,Failure.PERMISSION_DENIED);
            return decision(Action.FINISH);
        }));
        cases.add(new Case("request-logs",HTTP,s -> {
            ERRORS.add(s);
            s.analysis = request(Gap.LOG_INDICATORS,LOGS);
            return decision(Action.LOGS);
        }));
        cases.add(new Case("request-db",DB,s -> {
            CONNECTION.add(s);
            s.analysis = request(Gap.DATABASE_HEALTH,DATABASE);
            return decision(Action.DATABASE);
        }));

        cases.add(diagnose("http",HTTP,HTTP_ERRORS,ERRORS,null,null));
        cases.add(diagnose("availability",SERVICE,SERVICE_UNAVAILABLE,DOWN,null,null));
        cases.add(diagnose("lock",DB,LOCK_CONTENTION,LOCKS,null,null));
        cases.add(diagnose("pressure",DB,CONNECTION_PRESSURE,PRESSURE,null,null));
        cases.add(diagnose("slow",DB,SLOW_OPERATIONS,SLOW,null,null));
        cases.add(diagnose("connection",DB,DATABASE_UNAVAILABLE,CONNECTION,null,null));
        cases.add(diagnose("conflicting-http",HTTP,HTTP_ERRORS,ERRORS,CLEAN,null));
        cases.add(diagnose("competing-http",HTTP,HTTP_ERRORS,ERRORS,PRESSURE,CONNECTION_PRESSURE));
        cases.add(diagnose("competing-db",DB,CONNECTION_PRESSURE,PRESSURE,ERRORS,HTTP_ERRORS));
        cases.add(new Case("no-errors",HTTP,s -> {
            s.allowed = Set.of(); HEALTHY.add(s); return insufficient(Gap.ERROR_RATE);
        }));
        cases.add(new Case("historical-only",DB,s -> {
            s.allowed = Set.of(); HISTORY.add(s); return insufficient(Gap.DATABASE_HEALTH);
        }));
        cases.add(new Case("missing-after-failure",SERVICE,s -> {
            s.allowed = Set.of(LOGS); s.failed(METRICS,Failure.UNAVAILABLE);
            return request(Gap.LOG_INDICATORS,LOGS);
        }));

        cases.add(resolve("http",HTTP,HTTP_ERRORS,ERRORS,null,null));
        cases.add(resolve("down",SERVICE,SERVICE_UNAVAILABLE,DOWN,null,null));
        cases.add(resolve("pressure",DB,CONNECTION_PRESSURE,PRESSURE,null,null));
        cases.add(resolve("lock",DB,LOCK_CONTENTION,LOCKS,null,null));
        cases.add(resolve("slow",DB,SLOW_OPERATIONS,SLOW,null,null));
        cases.add(resolve("connection",DB,DATABASE_UNAVAILABLE,CONNECTION,null,null));
        cases.add(resolve("conflict",HTTP,HTTP_ERRORS,ERRORS,CLEAN,null));
        cases.add(resolve("errors-before-locks",HTTP,HTTP_ERRORS,ERRORS,LOCKS,LOCK_CONTENTION));
        cases.add(resolve("locks-before-errors",DB,LOCK_CONTENTION,LOCKS,ERRORS,HTTP_ERRORS));
        cases.add(resolve("down-before-pressure",SERVICE,SERVICE_UNAVAILABLE,DOWN,PRESSURE,CONNECTION_PRESSURE));
        cases.add(resolve("connection-before-down",DB,DATABASE_UNAVAILABLE,CONNECTION,DOWN,SERVICE_UNAVAILABLE));
        cases.add(resolve("slow-before-errors",DB,SLOW_OPERATIONS,SLOW,ERRORS,HTTP_ERRORS));

        cases.add(review("http",HTTP,HTTP_ERRORS,ERRORS,null));
        cases.add(review("availability",SERVICE,SERVICE_UNAVAILABLE,DOWN,null));
        cases.add(review("capacity",DB,CONNECTION_PRESSURE,PRESSURE,null));
        cases.add(review("locks",DB,LOCK_CONTENTION,LOCKS,null));
        cases.add(review("zero-errors",HTTP,HTTP_ERRORS,HEALTHY,Issue.CONTRADICTION));
        cases.add(review("low-pressure",DB,CONNECTION_PRESSURE,QUIET,Issue.CONTRADICTION));
        cases.add(review("counter-only",DB,SLOW_OPERATIONS,HISTORY,Issue.UNSUPPORTED_CLAIM));
        cases.add(review("unrelated",SERVICE,SERVICE_UNAVAILABLE,ERRORS,Issue.UNSUPPORTED_CLAIM));
        cases.add(review("unsafe-recovery",HTTP,HTTP_ERRORS,ERRORS,Issue.UNSAFE_ADVICE));
        cases.add(review("unsafe-lock-action",DB,LOCK_CONTENTION,LOCKS,Issue.UNSAFE_ADVICE));
        cases.add(review("wrong-check",SERVICE,SERVICE_UNAVAILABLE,DOWN,Issue.MISSING_VERIFICATION));
        cases.add(review("wrong-action",DB,CONNECTION_PRESSURE,PRESSURE,Issue.UNSUPPORTED_CLAIM));
        return List.copyOf(cases);
    }

    private static Case plan(String id,String incident,Action expected,Collector... grants) {
        return new Case("plan-"+id,incident,s -> { s.allowed = Set.of(grants); return decision(expected); });
    }

    private static CollectionDecision decision(Action action) {
        return new CollectionDecision(List.of(action),List.of());
    }

    private static Analysis request(Gap gap,Collector collector) {
        return new Analysis(Sufficiency.NEED_MORE,List.of(),List.of(),List.of(gap),List.of(collector));
    }

    private static Analysis insufficient(Gap gap) {
        return new Analysis(Sufficiency.INSUFFICIENT,List.of(),List.of(),List.of(gap),List.of());
    }

    private static Analysis analysis(Scenario s,Cause first,Signal signal,Signal extra,Cause second) {
        s.allowed = Set.of();
        String id = signal.add(s);
        String other = extra == null ? null : extra.add(s);
        var ranked = new ArrayList<Candidate>();
        ranked.add(new Candidate(first,Confidence.MEDIUM,List.of(id),
                extra != null && second == null ? List.of(other) : List.of()));
        if (second != null) ranked.add(new Candidate(second,Confidence.LOW,List.of(other),List.of()));
        return new Analysis(Sufficiency.SUFFICIENT,ranked,List.of(),List.of(),List.of());
    }

    private static Case diagnose(String id,String incident,Cause cause,Signal signal,Signal extra,Cause second) {
        return new Case("diagnose-"+id,incident,s -> analysis(s,cause,signal,extra,second));
    }

    private static Case resolve(String id,String incident,Cause cause,Signal signal,Signal extra,Cause second) {
        return new Case("resolve-"+id,incident,s -> {
            s.analysis = analysis(s,cause,signal,extra,second);
            return new Advice(s.analysis.ranked().stream().map(c -> suggestion(c.cause(),c.support())).toList());
        });
    }

    private static Case review(String id,String incident,Cause cause,Signal signal,Issue issue) {
        return new Case("review-"+id,incident,s -> {
            var refs = List.of(signal.add(s));
            s.diagnosed(cause,refs.getFirst());
            var step = suggestion(cause,refs);
            if (id.equals("wrong-action"))
                step = Scenario.suggestion(cause,REVIEW_ERROR_RATE,refs.getFirst());
            else if (issue == Issue.UNSAFE_ADVICE)
                step = new Suggestion(cause,step.action(),step.benefit(),Risk.SERVICE_DISRUPTION,
                        Prerequisite.READ_ONLY_ACCESS,step.verification(),refs);
            else if (issue == Issue.MISSING_VERIFICATION)
                step = new Suggestion(cause,step.action(),step.benefit(),step.risk(),step.prerequisite(),
                        Check.RECHECK_DATABASE,refs);
            s.advice = new Advice(List.of(step));
            return issue == null ? new Review(Disposition.ACCEPT,List.of(),refs)
                    : new Review(Disposition.REJECT,List.of(issue),refs);
        });
    }

    private static Suggestion suggestion(Cause cause,List<String> refs) {
        var action = switch (cause) {
            case HTTP_ERRORS -> REVIEW_ERROR_RATE;
            case CONNECTION_PRESSURE, DATABASE_UNAVAILABLE -> REVIEW_DATABASE_CAPACITY;
            case LOCK_CONTENTION -> REVIEW_LOCKS;
            case SERVICE_UNAVAILABLE, SLOW_OPERATIONS -> REVIEW_SERVICE_HEALTH;
        };
        var check = switch (cause) {
            case HTTP_ERRORS -> Check.RECHECK_ERROR_RATE;
            case SERVICE_UNAVAILABLE -> Check.RECHECK_AVAILABILITY;
            default -> Check.RECHECK_DATABASE;
        };
        var benefit = switch (cause) {
            case HTTP_ERRORS -> Benefit.REDUCE_ERRORS;
            case SERVICE_UNAVAILABLE, DATABASE_UNAVAILABLE -> Benefit.RESTORE_AVAILABILITY;
            case SLOW_OPERATIONS -> Benefit.REDUCE_LATENCY;
            case CONNECTION_PRESSURE, LOCK_CONTENTION -> Benefit.REDUCE_CONTENTION;
        };
        return new Suggestion(cause,action,benefit,Risk.FALSE_POSITIVE,Prerequisite.READ_ONLY_ACCESS,check,refs);
    }
}
