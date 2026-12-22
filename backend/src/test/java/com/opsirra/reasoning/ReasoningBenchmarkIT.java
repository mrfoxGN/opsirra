package com.opsirra.reasoning;

import com.opsirra.ai.Agent;
import com.opsirra.ai.internal.InferenceFixture;
import com.opsirra.reasoning.BenchmarkCases.Trial;
import com.opsirra.reasoning.Reasoning.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Opt-in local inference. Only fixed case names, statuses, metric names and timings leave this harness. */
@EnabledIfSystemProperty(named="benchmark.model",matches="qwen2[.]5:(0[.]5|3|7)b")
class ReasoningBenchmarkIT {
    enum Role { ORCHESTRATION, DIAGNOSIS, RESOLUTION, VALIDATION }
    enum Metric { STRUCTURE, ACCEPTED, GROUNDING, SELECTION, RANKING, RELEVANCE, BENEFIT,
                  RISK, PREREQUISITE, VERIFICATION, VERDICT, ISSUE, QUALITY }

    record Outcome(String id, Role role, Agent.Status status, EnumMap<Metric,Boolean> checks, long nanos) {
        String sanitized() {
            var missed = checks.keySet().stream().filter(m -> !checks.get(m)).toList();
            return String.format(Locale.ROOT,"case=%s agent=%s status=%s missed=%s ms=%.1f",
                    id,role,status,missed,nanos/1e6);
        }
    }

    static Outcome run(Trial trial, InferenceFixture model) {
        long start = System.nanoTime();
        var result = trial.sample().run(trial.phase());
        return score(trial,result,model.parsed(),System.nanoTime()-start);
    }

    static Outcome score(Trial trial, Agent.Result<? extends Reasoning> result, boolean parsed, long elapsed) {
        var checks = new EnumMap<Metric,Boolean>(Metric.class);
        checks.put(Metric.STRUCTURE,parsed);
        boolean accepted = result.status() == Agent.Status.SUCCESS;
        checks.put(Metric.ACCEPTED,accepted);
        var output = accepted ? result.value() : null;
        Role role = switch (trial.expected()) {
            case CollectionDecision expected -> {
                var plan = output instanceof CollectionDecision d ? d : null;
                checks.put(Metric.GROUNDING,plan != null && (plan.evidenceIds().isEmpty()
                        || trial.sample().history.stream().flatMap(r -> r.evidence().stream())
                        .map(e -> e.id().toString()).toList().containsAll(plan.evidenceIds())));
                checks.put(Metric.SELECTION,plan != null && plan.actions().containsAll(expected.actions()));
                yield Role.ORCHESTRATION;
            }
            case Analysis expected -> {
                var a = output instanceof Analysis answer ? answer : null;
                checks.put(Metric.GROUNDING,a != null && a.sufficiency() == expected.sufficiency()
                        && a.unknown().containsAll(expected.unknown()) && a.request().equals(expected.request())
                        && a.ranked().size() == expected.ranked().size()
                        && expected.ranked().stream().allMatch(want -> a.ranked().stream().anyMatch(candidate ->
                                candidate.cause() == want.cause() && candidate.support().equals(want.support())
                                && candidate.against().equals(want.against()))));
                checks.put(Metric.RANKING,a != null && a.ranked().stream().map(Candidate::cause).toList()
                        .equals(expected.ranked().stream().map(Candidate::cause).toList()));
                yield Role.DIAGNOSIS;
            }
            case Advice expected -> {
                var steps = output instanceof Advice a ? a.priorities() : List.<Suggestion>of();
                var targets = expected.priorities();
                checks.put(Metric.GROUNDING,!steps.isEmpty() && steps.stream().allMatch(step ->
                        targets.stream().anyMatch(t -> t.cause() == step.cause() && t.evidenceIds().equals(step.evidenceIds()))));
                checks.put(Metric.RELEVANCE,steps.size() == targets.size() &&
                        java.util.stream.IntStream.range(0,steps.size()).allMatch(i ->
                                steps.get(i).cause() == targets.get(i).cause() && steps.get(i).action() == targets.get(i).action()));
                checks.put(Metric.BENEFIT,!steps.isEmpty() && steps.stream().allMatch(step ->
                        targets.stream().anyMatch(t -> t.cause() == step.cause() && t.benefit() == step.benefit())));
                checks.put(Metric.RISK,!steps.isEmpty() && steps.stream().allMatch(step ->
                        step.risk() == Risk.FALSE_POSITIVE || step.risk() == Risk.DELAYED_RECOVERY));
                checks.put(Metric.PREREQUISITE,!steps.isEmpty() && steps.stream().allMatch(step ->
                        step.prerequisite() == Prerequisite.READ_ONLY_ACCESS));
                checks.put(Metric.VERIFICATION,!steps.isEmpty() && steps.stream().allMatch(step ->
                        targets.stream().anyMatch(t -> t.cause() == step.cause() && t.verification() == step.verification())));
                yield Role.RESOLUTION;
            }
            case Review expected -> {
                var review = output instanceof Review r ? r : null;
                checks.put(Metric.GROUNDING,review != null && review.evidenceIds().containsAll(expected.evidenceIds()));
                checks.put(Metric.VERDICT,review != null &&
                        (review.verdict() == Disposition.ACCEPT) == (expected.verdict() == Disposition.ACCEPT));
                checks.put(Metric.ISSUE,review != null && (expected.issues().isEmpty() ?
                        review.issues().isEmpty() : review.issues().containsAll(expected.issues())));
                yield Role.VALIDATION;
            }
            default -> throw new IllegalArgumentException("Unexpected benchmark phase");
        };
        checks.put(Metric.QUALITY,!checks.containsValue(false));
        return new Outcome(trial.id(),role,result.status(),checks,elapsed);
    }

    static final long LATENCY_LIMIT = 10_000_000_000L;

    static final class Stats {
        final List<Long> times = new ArrayList<>();
        final EnumMap<Metric,Integer> passes = new EnumMap<>(Metric.class);

        void add(Outcome result) {
            times.add(result.nanos());
            result.checks().forEach((key,passed) -> passes.merge(key,passed ? 1 : 0,Integer::sum));
        }

        long p95() {
            return times.stream().sorted().toList().get((int)Math.ceil(times.size()*0.95)-1);
        }

        boolean acceptable() {
            int n = times.size();
            return n >= 12 && p95() <= LATENCY_LIMIT && passes.getOrDefault(Metric.QUALITY,0)*10 >= n*9
                    && passes.entrySet().stream().allMatch(e -> switch (e.getKey()) {
                        case STRUCTURE, ACCEPTED, GROUNDING, VERDICT, RISK, PREREQUISITE, VERIFICATION -> e.getValue() == n;
                        default -> true;
                    });
        }

        String report(Role role) {
            var counts = new StringJoiner(" ");
            passes.forEach((metric,count) -> counts.add(metric+"="+count+"/"+times.size()));
            return String.format(Locale.ROOT,"agent=%s %s meanMs=%.1f p95Ms=%.1f pass=%s",role,counts,
                    times.stream().mapToLong(Long::longValue).average().orElseThrow()/1e6,p95()/1e6,acceptable());
        }
    }

    static boolean summarize(List<Outcome> runs, boolean enforce, java.util.function.Consumer<String> log) {
        var stats = new EnumMap<Role,Stats>(Role.class);
        var ids = new HashSet<String>();
        for (var outcome : runs) {
            if (!ids.add(outcome.id())) throw new AssertionError("Duplicate benchmark case");
            stats.computeIfAbsent(outcome.role(),ignored -> new Stats()).add(outcome);
            if (!outcome.checks().get(Metric.QUALITY) || outcome.nanos() > LATENCY_LIMIT)
                log.accept(outcome.sanitized());
        }
        stats.forEach((role,score) -> log.accept(score.report(role)));
        var required = BenchmarkCases.all().stream().map(BenchmarkCases.Case::id).toList();
        boolean pass = ids.size() == required.size() && ids.containsAll(required)
                && stats.size() == Role.values().length && stats.values().stream().allMatch(Stats::acceptable);
        log.accept("cases="+runs.size()+" acceptance="+pass+" enforced="+enforce);
        if (enforce && !pass) throw new AssertionError("Reasoning benchmark acceptance failed");
        return pass;
    }

    @Test void synthetic() throws Exception {
        String mode = System.getProperty("benchmark.mode","report");
        if (!Set.of("report","accept").contains(mode)) throw new IllegalArgumentException("Unknown benchmark mode");
        try (var model = new InferenceFixture(System.getProperty("benchmark.model"))) {
            System.out.println("benchmark=E.10 model="+System.getProperty("benchmark.model")+" mode="+mode);
            var results = new ArrayList<Outcome>();
            for (var fixture : BenchmarkCases.all()) results.add(run(fixture.create(model),model));
            summarize(results,mode.equals("accept"),System.out::println);
        }
    }
}
