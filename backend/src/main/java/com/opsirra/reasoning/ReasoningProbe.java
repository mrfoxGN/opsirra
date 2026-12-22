package com.opsirra.reasoning;

import com.opsirra.incident.Incidents;
import com.opsirra.investigation.Investigation;
import com.opsirra.investigation.Investigations;
import java.time.Instant;
import java.util.EnumSet;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Operator-selected lab exercise only. A stable request ID fences startup replays. */
@Component
@ConditionalOnProperty(prefix="opsirra.reasoning",name="probe",havingValue="true")
final class ReasoningProbe {
    private final Incidents incidents;
    private final Investigations runs;
    private final Orchestrator orchestrator;
    private final UUID incidentId, requestId;
    private final Instant end;

    ReasoningProbe(Incidents incidents, Investigations runs, Orchestrator orchestrator,
                   @Value("${opsirra.reasoning.probe-incident-id}") UUID incidentId,
                   @Value("${opsirra.reasoning.probe-request-id}") UUID requestId,
                   @Value("${opsirra.reasoning.probe-window-end}") Instant end) {
        this.incidents = incidents;
        this.runs = runs;
        this.orchestrator = orchestrator;
        this.incidentId = incidentId;
        this.requestId = requestId;
        this.end = end;
    }

    @EventListener(ApplicationReadyEvent.class)
    void ready() { Thread.startVirtualThread(this::run); }

    private void run() {
        var log = LoggerFactory.getLogger(ReasoningProbe.class);
        try {
            var incident = incidents.opening(incidentId);
            if (!"lab".equals(incident.scope().environment()) || !incidentId.equals(incident.incidentId())
                    || end.isAfter(Instant.now())) throw new IllegalArgumentException();
            var context = new Investigation(new Investigation.Id(requestId),requestId,incidentId,
                    incident.scope().serviceId(),"lab",end.minusSeconds(120),end,end.plusSeconds(300));
            var run = orchestrator.investigate(requestId,context,incident,EnumSet.allOf(Reasoning.Collector.class),()->false);
            var report = InvestigationReport.load(runs,run.context().id());
            log.info("REASONING_PROBE id={} status={} failure={} phases={} observations={} validated={}",
                    requestId,run.status(),run.failure(),report.decisions().stream()
                            .map(InvestigationReport.Entry::phase).toList(),report.observations().size(),report.validated());
        } catch (RuntimeException failed) {
            log.warn("REASONING_PROBE id={} validated=false failure=INTERNAL_ERROR",requestId);
        }
    }
}
