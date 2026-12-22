package com.opsirra.reasoning;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.opsirra.investigation.Evidence;
import com.opsirra.investigation.EvidenceSnapshot;
import com.opsirra.investigation.Investigation;
import com.opsirra.investigation.Investigations.Recorded;
import com.opsirra.reasoning.Reasoning.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

record PlanningContext(String incidentType, List<Recorded> history, Analysis analysis, Advice advice, Review revision) {
    private static final ObjectMapper JSON = new ObjectMapper();

    PlanningContext(String incidentType, List<Recorded> history) {
        this(incidentType, history, null, null, null);
    }

    PlanningContext { history = List.copyOf(history); }

    record Grounding(boolean diagnosis, boolean advice) {
        boolean permitsAcceptance() { return diagnosis && advice; }
    }

    record Input(String json, Set<String> ids, Grounding grounding) {}

    Set<Collector> available(Set<Collector> granted, int rounds, int callsAfterThis, Class<?> phase) {
        if (rounds <= 0 || phase == Analysis.class && callsAfterThis <= 0) return Set.of();
        var choices = EnumSet.noneOf(Collector.class);
        choices.addAll(granted);
        if (analysis != null) choices.retainAll(analysis.request());
        for (var outcome : history)
            choices.removeIf(c -> c.name().equalsIgnoreCase(outcome.attempt().capability().value()));
        return Set.copyOf(choices);
    }

    Input input(Class<?> phase, Investigation context, EvidenceSnapshot snapshot,
                       Set<Collector> grants, Instant end, int rounds, int callsAfterThis) {
        var root = JsonNodeFactory.instance.objectNode();
        root.put("phase",phase.getSimpleName()).put("incidentId",context.incidentId().toString()).put("incidentType",incidentType)
                .put("serviceId",context.serviceId().toString()).put("environment",context.environment())
                .put("windowStart",context.windowStart().toString()).put("windowEnd",context.windowEnd().toString());
        var available = root.putArray("availableCollectors");
        grants.stream().sorted().forEach(c -> available.add(c.name()));
        root.putObject("remaining").put("rounds",rounds).put("callsAfterThis",callsAfterThis)
                .put("milliseconds",Math.max(0,Duration.between(Instant.now(),end).toMillis()))
                .put("outputs",100 - history.stream().mapToInt(r -> r.evidence().size()).sum());
        var outcomes = root.putArray("outcomes");
        for (var record : history) {
            outcomes.addObject().put("collector",record.attempt().capability().value())
                    .put("status",record.status().name()).put("failure",record.failure().name())
                    .put("outputs",record.evidence().size());
        }
        var required = new LinkedHashSet<String>();
        if (analysis != null) {
            root.set("analysis",JSON.valueToTree(analysis));
            for (var candidate : analysis.ranked()) {
                required.addAll(candidate.support());
                required.addAll(candidate.against());
            }
            required.addAll(analysis.correlation());
        }
        if (advice != null) root.set("advice",JSON.valueToTree(advice));
        if (revision != null) {
            root.set("revision",JSON.valueToTree(revision));
            required.addAll(revision.evidenceIds());
        }
        var grounding = new Grounding(analysis != null && analysis.sufficiency() == Sufficiency.SUFFICIENT
                && DiagnosisAgent.supported(analysis,snapshot),
                analysis != null && advice != null && OperationalKnowledgeCatalog.STANDARD.violations(advice,analysis,snapshot,revision).isEmpty());
        if (phase == Review.class || phase == ActionPlan.class) root.set("grounding",JSON.valueToTree(grounding));
        var evidence = root.putArray("evidence");
        root.put("omitted",false);
        var ids = new LinkedHashSet<String>();
        // Interleave attempts so a large database sample cannot crowd out every other source.
        var groups = new LinkedHashMap<UUID,Deque<Evidence>>();
        for (var key : required) {
            var item = snapshot.items().get(UUID.fromString(key));
            if (item == null) throw new IllegalArgumentException("Foreign evidence");
            add(evidence,item,snapshot);
            ids.add(key);
        }
        if (ids.size() > 16 || root.toString().length() > 3400) return null;
        for (var item : snapshot.items().values()) {
            if (ids.contains(item.id().toString())) continue;
            groups.computeIfAbsent(item.provenance().producer().id(), id -> new ArrayDeque<>()).add(item);
        }
        while (!groups.isEmpty() && ids.size() < 16) {
            for (var group : groups.values()) {
                var item = group.removeFirst();
                add(evidence,item,snapshot);
                if (root.toString().length() > 3400) evidence.remove(evidence.size()-1);
                else ids.add(item.id().toString());
                if (ids.size() == 16) break;
            }
            groups.values().removeIf(Deque::isEmpty);
        }
        root.put("omitted",snapshot.truncated() || ids.size() < snapshot.items().size());
        return new Input(root.toString(),Set.copyOf(ids),grounding);
    }

    private static void add(com.fasterxml.jackson.databind.node.ArrayNode evidence, Evidence item, EvidenceSnapshot snapshot) {
        var p = item.provenance();
        var row = evidence.addObject().put("id",item.id().toString()).put("source",p.sourceId().toString())
                .put("operation",p.operation()).put("key",item.key()).put("observedAt",p.observedAt().toString());
        EvidenceRelation.sampleSize(item,snapshot).ifPresent(size -> row.put("sampleSize",size));
        for (var cause : Cause.values()) {
            switch (EvidenceRelation.classify(cause,item,snapshot)) {
                case SUPPORTING -> row.withArray("supporting").add(cause.name());
                case OPPOSING -> row.withArray("opposing").add(cause.name());
                case NEUTRAL -> { }
            }
        }
        switch (item.value()) {
            case Evidence.Measurement m -> row.put("value",m.amount()).put("unit",m.unit());
            case Evidence.State s -> row.put("state",s.code());
        }
    }
}
