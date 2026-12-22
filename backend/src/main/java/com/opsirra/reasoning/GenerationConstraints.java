package com.opsirra.reasoning;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.opsirra.ai.StructuredModel;
import com.opsirra.investigation.EvidenceSnapshot;
import com.opsirra.reasoning.Reasoning.*;
import java.util.*;

/** All inputs come from the Java-owned prompt projection, never from model-authored schema text. */
record GenerationConstraints(Class<?> phase, List<String> ids, List<String> collectors,
                             Analysis diagnosis, Review revision, boolean initial, EvidenceSnapshot snapshot, PlanningContext.Grounding grounding) implements StructuredModel.Profile {
    GenerationConstraints(Class<?> phase, PlanningContext.Input projection, Set<Collector> available, PlanningContext input, EvidenceSnapshot snapshot) {
        this(phase,projection.ids().stream().sorted().toList(),available.stream().sorted().map(Enum::name).toList(),
                input.analysis(),input.revision(),input.history().isEmpty() && projection.ids().isEmpty(),snapshot,projection.grounding());
    }

    boolean finishAllowed() { return collectors.isEmpty() || !initial; }

    @Override public ObjectNode specialize(ObjectNode base) {
        var fields = (ObjectNode) base.get("properties");
        if (phase == CollectionDecision.class) {
            var finish = strings(List.of("FINISH"),1,1);
            if (collectors.isEmpty()) fields.set("actions",finish);
            else {
                var choices = strings(collectors,1,collectors.size());
                fields.set("actions",initial ? choices : either(choices,finish));
            }
            fields.set("evidenceIds",references(ids,0));
        } else if (phase == Analysis.class) {
            return assessment(base,fields);
        } else if (phase == ActionPlan.class) {
            var priorities = (ObjectNode) fields.get("priorities");
            var template = (ObjectNode) priorities.remove("items");
            var variants = priorities.putObject("items").putArray("anyOf");
            var distinct = EnumSet.noneOf(Recommendation.class);
            for (var candidate : diagnosis.ranked()) {
                var actions = OperationalKnowledgeCatalog.STANDARD.eligible(candidate,snapshot,revision);
                distinct.addAll(actions);
                var suggestion = template.deepCopy();
                var props = (ObjectNode) suggestion.get("properties");
                choices((ObjectNode) props.get("cause"),List.of(candidate.cause().name()));
                choices((ObjectNode) props.get("action"),actions.stream().map(Enum::name).toList());
                props.set("evidenceIds",references(candidate.support().stream().sorted().toList(),1));
                variants.add(suggestion);
            }
            bounds(priorities,1,Math.min(3,distinct.size()));
        } else if (phase == Review.class) {
            var draft = base.remove("$schema");
            fields.set("evidenceIds",references(ids,1));
            var accept = base.deepCopy();
            choices((ObjectNode) accept.at("/properties/verdict"),List.of("ACCEPT"));
            bounds((ObjectNode) accept.at("/properties/issues"),0,0);
            choices((ObjectNode) fields.get("verdict"),List.of("REJECT","REVISE"));
            bounds((ObjectNode) fields.get("issues"),1,Issue.values().length);
            return (grounding.permitsAcceptance() ? either(accept,base) : base).set("$schema",draft);
        } else throw new IllegalArgumentException("Unapproved phase");
        return base;
    }

    private ObjectNode assessment(ObjectNode base, ObjectNode fields) {
        var schema = JsonNodeFactory.instance.objectNode();
        schema.set("$schema",base.remove("$schema"));
        // Share just the visible enum so three complete alternatives fit the proxy size limit.
        if (!ids.isEmpty()) choices(schema.putObject("$defs").putObject("id").put("type","string"),ids);
        // Discriminate before generating the lists, including on direct local evaluations.
        var ordered = base.putObject("properties");
        ordered.set("sufficiency",fields.remove("sufficiency"));
        ordered.setAll(fields);
        var definitions = schema.withObject("/$defs");
        definitions.set("empty",strings(List.of(),0,0));
        var empty = ref("empty");
        var count = candidates(schema,(ObjectNode) ordered.get("ranked"));
        if (ids.size() >= 2) definitions.set("correlation",either(empty,assessmentIds(2)));
        ordered.set("correlation",ids.size() < 2 ? empty : ref("correlation"));
        var alternatives = schema.putArray("anyOf");
        for (var outcome : List.of(Sufficiency.SUFFICIENT,Sufficiency.INSUFFICIENT,Sufficiency.NEED_MORE)) {
            boolean sufficient = outcome == Sufficiency.SUFFICIENT;
            boolean request = outcome == Sufficiency.NEED_MORE;
            if (sufficient && count == 0 || request && collectors.isEmpty()) continue;
            var branch = base.deepCopy();
            var properties = (ObjectNode) branch.get("properties");
            choices((ObjectNode) properties.get("sufficiency"),List.of(outcome.name()));
            boolean insufficient = outcome == Sufficiency.INSUFFICIENT;
            bounds((ObjectNode) properties.get("ranked"),sufficient ? 1 : 0,insufficient ? 0 : Math.min(3,count))
                    .put("uniqueItems",true);
            if (insufficient) properties.set("correlation",empty);
            var gaps = Arrays.stream(Gap.values()).filter(g -> !request || collectors.contains(g.collector().name()))
                    .map(Enum::name).toList();
            properties.set("unknown",strings(gaps,sufficient ? 0 : 1,gaps.size()).put("uniqueItems",true));
            properties.set("request",request ? strings(collectors,1,collectors.size()).put("uniqueItems",true) : empty);
            alternatives.add(branch);
        }
        return schema;
    }

    private int candidates(ObjectNode schema, ObjectNode ranked) {
        var template = (ObjectNode) ranked.remove("items");
        var definitions = (ObjectNode) schema.get("$defs");
        var variants = JsonNodeFactory.instance.objectNode();
        var options = variants.putArray("anyOf");
        int count = 0;
        for (var cause : Cause.values()) {
            var eligible = ids.stream().map(id -> snapshot.items().get(UUID.fromString(id)))
                    .filter(item -> EvidenceRelation.classify(cause,item,snapshot) == EvidenceRelation.SUPPORTING).toList();
            if (eligible.isEmpty()) continue;
            var opposing = ids.stream().filter(id -> EvidenceRelation.classify(cause,
                    snapshot.items().get(UUID.fromString(id)),snapshot) == EvidenceRelation.OPPOSING).toList();
            count++;
            var support = eligible.stream().map(item -> item.id().toString()).toList();
            boolean high = opposing.isEmpty() && eligible.stream().map(item -> item.provenance().sourceId()).distinct().count() >= 2;
            if (high) choices(definitions.putObject(cause.name()).put("type","string"),support);
            for (int min = 1; min <= (high ? 2 : 1); min++) {
                var branch = template.deepCopy();
                var props = (ObjectNode) branch.get("properties");
                choices((ObjectNode) props.get("cause"),List.of(cause.name()));
                choices((ObjectNode) props.get("confidence"),min == 2 ? List.of("HIGH") : List.of("LOW","MEDIUM"));
                var refs = references(support,min).put("uniqueItems",true);
                if (high) refs.set("items",ref(cause.name()));
                props.set("support",refs);
                props.set("against",min == 2 || opposing.isEmpty() ? ref("empty") : references(opposing,Math.min(4,opposing.size())).put("uniqueItems",true));
                options.add(branch);
            }
        }
        if (count == 0) ranked.putObject("items").put("type","string"); // maxItems is zero
        else {
            definitions.set("candidate",variants);
            ranked.putObject("items").put("$ref","#/$defs/candidate");
        }
        return count;
    }

    private static ObjectNode ref(String name) {
        return JsonNodeFactory.instance.objectNode().put("$ref","#/$defs/" + name);
    }

    private ObjectNode assessmentIds(int minimum) {
        var array = strings(List.of(),0,0);
        if (!ids.isEmpty()) {
            array.putObject("items").put("$ref","#/$defs/id");
            bounds(array,minimum,Math.min(4,ids.size())).put("uniqueItems",true);
        }
        return array;
    }

    private static ObjectNode either(ObjectNode first, ObjectNode second) {
        var node = JsonNodeFactory.instance.objectNode();
        node.putArray("anyOf").add(first).add(second);
        return node;
    }

    private static ObjectNode references(List<String> ids, int minimum) {
        return strings(ids,ids.isEmpty() ? 0 : minimum,Math.min(4,ids.size()));
    }

    private static ObjectNode strings(List<String> options, int min, int max) {
        var array = JsonNodeFactory.instance.objectNode().put("type","array");
        var item = array.putObject("items").put("type","string");
        if (!options.isEmpty()) choices(item,options);
        return bounds(array,min,max);
    }

    private static ObjectNode bounds(ObjectNode array, int min, int max) {
        return array.put("minItems",min).put("maxItems",max);
    }

    private static void choices(ObjectNode field, List<String> values) {
        var choices = field.putArray("enum");
        values.forEach(choices::add);
    }
}
