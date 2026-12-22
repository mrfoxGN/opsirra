package com.opsirra.incident;

import com.opsirra.shared.Snapshots;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;

@Service
public class Incidents {
    public enum Severity { HIGH, CRITICAL }
    enum Status { OPEN, RESOLVED }
    public record Scope(UUID ruleId, UUID serviceId, String serviceName, String environment,
                        String ruleType, Severity severity) {}
    record Incident(UUID id, Scope scope, Status status, Instant openedAt, Instant lastObservedAt,
                    Instant resolvedAt, long observations, Evidence evidence) {}
    record Transition(Status previous, Status status, Instant at, String reason, Evidence evidence) {}
    public record IncidentOpened(UUID incidentId, Scope scope, Instant at) {}
    public record IncidentResolved(UUID incidentId, Scope scope, Instant at) {}

    private final JdbcClient db;
    private final Snapshots json;
    private final ApplicationEventPublisher events;

    Incidents(JdbcClient db, Snapshots json, ApplicationEventPublisher events) {
        this.db = db;
        this.json = json;
        this.events = events;
    }

    // Caller holds the rule lock through commit.
    @Transactional(propagation = Propagation.MANDATORY)
    public void observe(Scope scope, Evidence evidence, boolean open, boolean resolve) {
        var current = db.sql("select snapshot from incident where rule_id=? and status='OPEN' for update")
                .param(scope.ruleId()).query(String.class).optional();
        Instant now = evidence.end();
        if (current.isEmpty()) {
            if (!open) return;
            var item = new Incident(UUID.randomUUID(), scope, Status.OPEN, now, now, null, 1, evidence);
            db.sql("insert into incident(id,rule_id,service_id,severity,status,opened_at,snapshot) values (?,?,?,?,'OPEN',?,?)")
                    .params(item.id(), scope.ruleId(), scope.serviceId(), scope.severity().name(),
                            Timestamp.from(now), json.encode(item)).update();
            transition(item, new Transition(null, Status.OPEN, now, "SUSTAINED_FAILURE", evidence),
                    new IncidentOpened(item.id(), scope, now));
        } else {
            var old = json.decode(current.get(), Incident.class);
            if (!now.isAfter(old.lastObservedAt())) return;
            var next = new Incident(old.id(), old.scope(), resolve ? Status.RESOLVED : Status.OPEN,
                    old.openedAt(), now, resolve ? now : null, old.observations()+1, evidence);
            db.sql("update incident set snapshot=?,status=? where id=?")
                    .params(json.encode(next), next.status().name(), next.id()).update();
            if (resolve) transition(next, new Transition(Status.OPEN, Status.RESOLVED, now,
                    "SUSTAINED_RECOVERY", evidence), new IncidentResolved(next.id(), old.scope(), now));
        }
    }

    private void transition(Incident item, Transition change, Object event) {
        db.sql("insert into incident_history(incident_id,status,transition) values (?,?,?)")
                .params(item.id(), item.status().name(), json.encode(change)).update();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { events.publishEvent(event); }
        });
    }

    public IncidentOpened opening(UUID id) {
        var incident = get(id);
        return new IncidentOpened(incident.id(),incident.scope(),incident.openedAt());
    }

    Incident get(UUID id) {
        return json.decode(db.sql("select snapshot from incident where id=?").param(id)
                .query(String.class).optional().orElseThrow(), Incident.class);
    }

    List<Transition> history(UUID id) {
        get(id);
        return db.sql("select transition from incident_history where incident_id=? order by status")
                .param(id).query(String.class).list().stream().map(s -> json.decode(s, Transition.class)).toList();
    }

    List<Incident> list(Status status, UUID serviceId, Severity severity, int limit, int offset) {
        if (limit < 1 || limit > 100 || offset < 0 || offset > 100000) throw new IllegalArgumentException();
        String sql = "select snapshot from incident where true";
        var args = new ArrayList<Object>();
        if (status != null) { sql += " and status=?"; args.add(status.name()); }
        if (serviceId != null) { sql += " and service_id=?"; args.add(serviceId); }
        if (severity != null) { sql += " and severity=?"; args.add(severity.name()); }
        args.add(limit);
        args.add(offset);
        return db.sql(sql + " order by opened_at desc,id limit ? offset ?").params(args)
                .query(String.class).list().stream().map(s -> json.decode(s, Incident.class)).toList();
    }
}
