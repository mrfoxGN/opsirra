package com.opsirra.reasoning;

import com.opsirra.ai.Agent;
import com.opsirra.ai.StructuredModel;
import com.opsirra.investigation.*;
import com.opsirra.investigation.InvestigationAgent.*;
import com.opsirra.reasoning.Reasoning.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.nio.charset.StandardCharsets;

/** Synthetic prompt data only. No application startup, store or collector access. */
final class Scenario {
    final Instant now;
    final Investigation scope;
    private final String seed;
    private int sequence;
    final List<Investigations.Recorded> history = new ArrayList<>();
    final ReasoningService service;
    final String incident;
    Set<Collector> allowed = EnumSet.allOf(Collector.class);
    Analysis analysis;
    Advice advice;
    Review revision;

    Scenario(StructuredModel model, String incident) {
        this(model,incident,null);
    }

    Scenario(StructuredModel model, String incident, String seed) {
        this.seed = seed;
        this.incident = incident;
        now = seed == null ? Instant.now() : Instant.parse("2025-01-01T00:01:00Z");
        scope = new Investigation(new Investigation.Id(nextId()),nextId(),nextId(),nextId(),"lab",
                now.minusSeconds(60),now,Instant.now().plusSeconds(120));
        service = new ReasoningService(model,3,8,120);
    }

    private UUID nextId() {
        return seed == null ? UUID.randomUUID() :
                UUID.nameUUIDFromBytes((seed + ":" + sequence++).getBytes(StandardCharsets.UTF_8));
    }

    private Execution.Attempt attempt(Collector collector) {
        String name = collector.name().toLowerCase(Locale.ROOT);
        var cap = new Capability(name);
        var meta = new Metadata(new Id(name),"1",Role.COLLECTOR,Set.of(cap));
        return new Execution.Attempt(nextId(),scope.id(),meta,cap);
    }

    void failed(Collector collector, Execution.Failure failure) {
        history.add(new Investigations.Recorded(attempt(collector),Execution.Status.FAILED,failure,
                Duration.ZERO,now,List.of()));
    }

    String add(Collector collector,String key,String amount,String unit) {
        var attempt = attempt(collector);
        var op = switch (collector) {
            case DATABASE -> switch (key) {
                case "mysql.utilization" -> "mysql.CONNECTION_SATURATION.INSTANCE.mysql.global_status.r1";
                case "mysql.innodb_row_lock_current_waits" -> "mysql.LOCK_CONTENTION.INSTANCE.mysql.global_status.r1";
                case "transactions.over_30s" -> "postgresql.LONG_RUNNING_TRANSACTIONS.DATABASE.pg.transactions.r1";
                default -> "mysql.SLOW_OPERATIONS.INSTANCE.mysql.global_status.r1";
            };
            case METRICS -> Set.of("error_ratio","http_5xx_count","observed_request_count","observed_http_5xx_count")
                    .contains(key) ? "HTTP" : "UP";
            case LOGS -> "logs";
        };
        var origin = new Evidence.Provenance(attempt,nextId(),op,scope.windowEnd(),now);
        var item = new Evidence(nextId(),origin,key,new Evidence.Measurement(new BigDecimal(amount),unit));
        history.add(new Investigations.Recorded(attempt,Execution.Status.SUCCESS,Execution.Failure.NONE,
                Duration.ZERO,now,List.of(item)));
        return item.id().toString();
    }

    void diagnosed(Cause cause,String id) {
        analysis = new Analysis(Sufficiency.SUFFICIENT,List.of(new Candidate(cause,Confidence.MEDIUM,
                List.of(id),List.of())),List.of(),List.of(),List.of());
    }

    static Reasoning modelOutput(Reasoning expected) {
        if (!(expected instanceof Advice advice)) return expected;
        return new ActionPlan(advice.priorities().stream()
                .map(s -> new Selection(s.cause(),s.action(),s.evidenceIds())).toList());
    }

    static Suggestion suggestion(Cause cause, Recommendation action, String id) {
        return new Suggestion(cause,action,Benefit.REDUCE_ERRORS,Risk.FALSE_POSITIVE,
                Prerequisite.READ_ONLY_ACCESS,Check.RECHECK_ERROR_RATE,List.of(id));
    }

    Agent.Result<? extends Reasoning> run(Class<? extends Reasoning> phase) {
        var snapshot = EvidenceSnapshot.aggregate(scope.id(),history);
        var input = new PlanningContext(incident,history,analysis,advice,revision);
        if (phase == CollectionDecision.class)
            return service.propose(scope,snapshot,allowed,CollectionDecision.class,()->false,input);
        if (phase == Analysis.class)
            return new DiagnosisAgent(service).analyze(scope,snapshot,allowed,()->false,input);
        if (phase == Advice.class)
            return new ResolutionAgent(service).recommend(scope,snapshot,()->false,input);
        if (phase == Review.class)
            return new ValidationAgent(service).review(scope,snapshot,()->false,input);
        throw new IllegalArgumentException();
    }
}
