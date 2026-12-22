package com.opsirra.investigation.internal;

import com.opsirra.investigation.*;
import com.opsirra.investigation.Investigations.Recorded;
import com.opsirra.shared.Snapshots;
import java.sql.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
final class ExecutionHistory {
    private final JdbcClient db;
    private final Snapshots snapshots;
    private final Set<String> codes;
    private final Map<InvestigationAgent.Id, EvidencePolicy> policies;

    ExecutionHistory(JdbcClient db, Snapshots snapshots, Set<String> codes) {
        this(db, snapshots, codes, List.of());
    }

    @Autowired
    ExecutionHistory(JdbcClient db, Snapshots snapshots,
                     @Value("${opsirra.investigation.storage-codes:}") Set<String> codes,
                     List<EvidencePolicy> policies) {
        this.db = db;
        this.snapshots = snapshots;
        this.codes = Set.copyOf(codes);
        var index = new HashMap<InvestigationAgent.Id, EvidencePolicy>();
        for (var policy : policies)
            for (var producer : policy.producers())
                if (index.putIfAbsent(producer.id(), policy) != null)
                    throw new IllegalArgumentException("Duplicate producer policy");
        this.policies = Map.copyOf(index);
    }

    private void approved(String value) {
        if (!codes.contains(value)) throw new IllegalArgumentException("Unapproved persistence code");
    }

    void validate(Execution.Attempt attempt) {
        var agent = attempt.agent();
        var policy = policies.get(agent.id());
        if (policy == null) {
            approved(agent.id().value());
            approved(agent.version());
            agent.capabilities().forEach(c -> approved(c.value()));
        } else if (!policy.producers().contains(agent)) {
            throw new IllegalArgumentException("Unapproved producer metadata");
        }
        if (agent.capabilities().size() > 32) throw new IllegalArgumentException("Too many capabilities");
        if (snapshots.encode(attempt).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 4096)
            throw new IllegalArgumentException("Attempt metadata too large");
    }

    void validate(Evidence e) {
        var p = e.provenance();
        var measurement = e.value() instanceof Evidence.Measurement m ? m : null;
        var agent = p.producer().agent();
        var policy = policies.get(agent.id());
        if (policy == null) {
            approved(p.operation());
            approved(e.key());
            approved(measurement == null ? ((Evidence.State)e.value()).code() : measurement.unit());
        } else if (!policy.producers().contains(agent) || !policy.permits(e)) {
            throw new IllegalArgumentException("Unapproved producer evidence");
        }
        if (measurement != null) {
            var n = measurement.amount();
            if (n.precision() > 38 || n.scale() < 0 || n.scale() > 12)
                throw new IllegalArgumentException("Measurement outside storage bounds");
        }
    }

    // The caller holds the investigation row lock until the attempt and all observations commit.
    void append(Execution.Result result) {
        var attempt = result.request().attempt();
        validate(attempt);
        var id = attempt.investigationId().value();
        var evidence = result.outputs().stream().filter(Evidence.class::isInstance).map(Evidence.class::cast).toList();
        boolean full = db.sql("""
                select count(distinct x.id)>=64 or count(e.id)+?>100
                from investigation_execution x left join investigation_evidence e on e.execution_id=x.id
                where x.investigation_id=?
                """).params(evidence.size(),id).query(Boolean.class).single();
        if (full) throw new IllegalStateException("Investigation history limit");
        // Only immutable attempt identifiers and approved metadata enter the snapshot.
        db.sql("""
                insert into investigation_execution(id,investigation_id,attempt,status,failure,elapsed_nanos)
                values (?,?,?,?,?,?)
                """).params(attempt.id(),id,snapshots.encode(attempt),result.status().name(),
                result.failure().name(),result.elapsed().toNanos()).update();
        int ordinal = 0;
        for (var e : evidence) {
            var p = e.provenance();
            validate(e);
            var measurement = e.value() instanceof Evidence.Measurement m ? m : null;
            var state = e.value() instanceof Evidence.State s ? s.code() : null;
            db.sql("""
                    insert into investigation_evidence(id,execution_id,ordinal,source_id,operation,
                        observed_at,collected_at,metric,amount,unit,state) values (?,?,?,?,?,?,?,?,?,?,?)
                    """).params(e.id(),attempt.id(),ordinal++,p.sourceId(),p.operation(),
                    Timestamp.from(p.observedAt()),Timestamp.from(p.collectedAt()),e.key(),
                    measurement == null ? null : measurement.amount(),measurement == null ? null : measurement.unit(),
                    state).update();
        }
    }

    void checkpoint(Investigation.Id id, UUID owner, int ordinal, Investigations.Decision decision) {
        db.sql("""
                insert into investigation_reasoning(investigation_id,ordinal,owner_id,decision)
                values (?,?,?,?)
                """).params(id.value(),ordinal,owner,snapshots.encode(decision)).update();
    }

    <T extends Investigations.Decision> List<T> decisions(Investigation.Id id, Class<T> type) {
        return db.sql("select decision from investigation_reasoning where investigation_id=? order by ordinal")
                .param(id.value()).query(String.class).list().stream().map(s -> snapshots.decode(s,type)).toList();
    }

    void validateOutcome(Investigation.Id id, Investigations.Status status) {
        if (status == Investigations.Status.PARTIAL && !db.sql("""
                select exists(select from investigation_execution where investigation_id=? and status in ('SUCCESS','PARTIAL'))
                """).param(id.value()).query(Boolean.class).single())
            throw new IllegalStateException("Partial outcome requires a retained result");
        if (status == Investigations.Status.COMPLETED && db.sql("""
                select exists(select from investigation_execution where investigation_id=? and status<>'SUCCESS')
                """).param(id.value()).query(Boolean.class).single())
            throw new IllegalStateException("Unsuccessful attempts require an explicit outcome");
    }

    List<Recorded> list(Investigation.Id id) {
        return db.sql("""
                select x.id as attempt_id,x.attempt,x.status,x.failure,x.elapsed_nanos,x.recorded_at,e.*
                from investigation_execution x left join investigation_evidence e on x.id=e.execution_id
                where x.investigation_id=? order by x.recorded_at,x.id,e.ordinal
                """).param(id.value()).query((org.springframework.jdbc.core.ResultSetExtractor<List<Recorded>>) rs -> {
            var results = new ArrayList<Recorded>();
            if (rs.next()) {
                boolean more;
                do {
                    var attempt = snapshots.decode(rs.getString("attempt"),Execution.Attempt.class);
                    var status = Execution.Status.valueOf(rs.getString("status"));
                    var failure = Execution.Failure.valueOf(rs.getString("failure"));
                    var elapsed = java.time.Duration.ofNanos(rs.getLong("elapsed_nanos"));
                    var at = rs.getTimestamp("recorded_at").toInstant();
                    var observations = new ArrayList<Evidence>();
                    do {
                        if (rs.getObject("id") != null) observations.add(read(rs,attempt));
                        more = rs.next();
                    } while (more && rs.getObject("attempt_id").equals(attempt.id()));
                    results.add(new Recorded(attempt,status,failure,elapsed,at,observations));
                } while (more);
            }
            return List.copyOf(results);
        });
    }

    private static Evidence read(ResultSet rs, Execution.Attempt attempt) throws SQLException {
        var provenance = new Evidence.Provenance(attempt,rs.getObject("source_id",UUID.class),
                rs.getString("operation"),rs.getTimestamp("observed_at").toInstant(),
                rs.getTimestamp("collected_at").toInstant());
        Evidence.Value value = rs.getString("state") == null ?
                new Evidence.Measurement(rs.getBigDecimal("amount"),rs.getString("unit")) :
                new Evidence.State(rs.getString("state"));
        return new Evidence(rs.getObject("id",UUID.class),provenance,rs.getString("metric"),value);
    }
}
