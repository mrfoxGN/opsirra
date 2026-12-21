package com.opsirra.investigation.internal;

import com.opsirra.investigation.*;
import com.opsirra.investigation.InvestigationAgent.*;
import com.opsirra.investigation.InvestigationEngine.*;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    prefix = "opsirra.investigation",
    name = "probe",
    havingValue = "true"
)
final class InvestigationProbe {

    private final InvestigationEngine engine;
    private final Investigations investigations;
    private final UUID serviceId;
    private final UUID incidentId;

    InvestigationProbe(
            InvestigationEngine engine,
            Investigations investigations,
            @Value("${opsirra.investigation.probe-service-id}") UUID serviceId,
            @Value("${opsirra.investigation.probe-incident-id}") UUID incidentId) {
        this.engine = engine;
        this.investigations = investigations;
        this.serviceId = serviceId;
        this.incidentId = incidentId;
    }

    @EventListener(ApplicationReadyEvent.class)
    void ready() {
        Thread.startVirtualThread(this::run);
    }

    void run() {
        var log = LoggerFactory.getLogger(InvestigationProbe.class);

        try {
            var now = Instant.now();
            var deadline = now.plusSeconds(60);
            var id = new Investigation.Id(UUID.randomUUID());

            var context = new Investigation(
                id,
                UUID.randomUUID(),
                incidentId,
                serviceId,
                "lab",
                now.minusSeconds(120),
                now,
                deadline
            );

            var steps = List.of(
                step("metrics", deadline, 10),
                step("logs", deadline, 10),
                step("database", deadline, 60)
            );

            var plan = new StagedPlan(
                UUID.randomUUID(),
                context,
                List.of(new Stage(steps))
            );

            var result = engine.execute(plan, () -> false);
            var persisted = investigations.get(id);
            var history = investigations.history(id);
            var snapshot = investigations.snapshot(id);

            for (var record : history) {
                log.info(
                    "INVESTIGATION_COLLECTOR name={} status={} failure={} evidence={} elapsedMs={}",
                    record.attempt().agent().id().value(),
                    record.status(),
                    record.failure(),
                    record.evidence().size(),
                    record.elapsed().toMillis()
                );
            }

            var databaseSources = history.stream()
                .filter(r -> r.attempt().agent().id().value().equals("database"))
                .flatMap(r -> r.evidence().stream())
                .map(e -> e.provenance().sourceId())
                .collect(Collectors.toSet());

            var expectedDatabases = Set.of(
                UUID.fromString("1fea2067-e9b9-498b-b5cc-d63a6e49c883"),
                UUID.fromString("0d57f042-91a1-4588-8107-80f7e277cf9c")
            );

            boolean passed =
                result.equals(persisted)
                && (result.status() == Investigations.Status.COMPLETED
                    || result.status() == Investigations.Status.PARTIAL)
                && result.leaseUntil() == null
                && history.size() == 3
                && history.stream().allMatch(r -> !r.evidence().isEmpty())
                && databaseSources.equals(expectedDatabases)
                && !snapshot.items().isEmpty()
                && !snapshot.truncated();

            log.info(
                "INVESTIGATION_PROBE passed={} id={} status={} executions={} evidence={} databaseSources={}",
                passed,
                id.value(),
                result.status(),
                history.size(),
                snapshot.items().size(),
                databaseSources.size()
            );

        } catch (RuntimeException ignored) {
            log.warn(
                "INVESTIGATION_PROBE passed=false status=INTERNAL_ERROR"
            );
        }
    }

    private Step step(String capability, Instant deadline, int budget) {
        return new Step(
            Role.COLLECTOR,
            new Capability(capability),
            new Execution.Budget(deadline, budget)
        );
    }
}
