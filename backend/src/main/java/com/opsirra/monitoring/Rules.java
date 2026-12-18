package com.opsirra.monitoring;

import com.opsirra.incident.Incidents;
import com.opsirra.monitoring.Rule.*;
import com.opsirra.registry.*;
import com.opsirra.shared.Snapshots;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class Rules {
    private final RegistryService registry;
    private final JdbcClient db;
    private final Snapshots json;
    private final Incidents incidents;
    private final RowMapper<Rule> row;

    Rules(RegistryService registry, JdbcClient db, Snapshots json, Incidents incidents) {
        this.registry = registry;
        this.db = db;
        this.json = json;
        this.incidents = incidents;
        row = (rs, i) -> new Rule(rs.getObject("id", UUID.class), rs.getObject("service_id", UUID.class),
                json.decode(rs.getString("config"), Config.class), rs.getLong("revision"),
                json.decode(rs.getString("state"), State.class));
    }

    Mapping mapping(UUID service) {
        try { return registry.get(service); }
        catch (NoSuchElementException absent) { return null; }
    }

    Rule get(UUID id, boolean lock) {
        return db.sql("select * from monitoring_rule where id=?" + (lock ? " for update" : ""))
                .param(id).query(row).optional().orElseThrow();
    }

    List<Rule> list(UUID service) {
        registry.get(service);
        return db.sql("select * from monitoring_rule where service_id=? order by kind").param(service).query(row).list();
    }

    List<Rule> due(Instant cutoff) {
        return db.sql("""
                select * from monitoring_rule where enabled and (evaluated_at is null or evaluated_at<=?)
                order by evaluated_at nulls first,id limit 32
                """).param(Timestamp.from(cutoff)).query(row).list();
    }

    @Transactional
    public Rule create(UUID service, Config config) {
        registry.get(service);
        UUID id = UUID.randomUUID();
        db.sql("insert into monitoring_rule(id,service_id,kind,enabled,config,state) values (?,?,?,?,?,?)")
                .params(id, service, config.type().name(), config.enabled(), json.encode(config),
                        json.encode(State.paused(config.enabled() ? "PENDING" : "DISABLED"))).update();
        return get(id, false);
    }

    @Transactional
    public Rule change(UUID id, Config config) {
        var old = get(id, true);
        if (old.config().type() != config.type()) throw new IllegalArgumentException();
        if (!old.config().equals(config))
            db.sql("update monitoring_rule set config=?,enabled=?,revision=revision+1,state=?,evaluated_at=null where id=?")
                    .params(json.encode(config), config.enabled(),
                            json.encode(State.paused(config.enabled() ? "PENDING" : "DISABLED")), id).update();
        return get(id, false);
    }

    @Transactional
    public void apply(Rule input, Mapping mapping, Instant at, Reading reading, int period) {
        var rule = get(input.id(), true);
        var config = rule.config();
        if (!config.enabled() || rule.revision() != input.revision()
                || !rule.state().equals(input.state()) || !Objects.equals(mapping, mapping(rule.serviceId()))) return;
        var last = rule.state().evaluatedAt();
        if (last != null && at.isBefore(last.plusSeconds(period))) return;
        var state = rule.state().next(at, reading, period);
        db.sql("update monitoring_rule set state=?, evaluated_at=? where id=?")
                .params(json.encode(state), Timestamp.from(at), rule.id()).update();
        if (reading.outcome() == Outcome.UNKNOWN || reading.outcome() == Outcome.PAUSED) return;
        var scope = new Incidents.Scope(rule.id(), rule.serviceId(), mapping.name(), mapping.environment(),
                config.type().name(), config.severity());
        incidents.observe(scope, reading.evidence(), state.failing() >= config.violations(),
                state.healthy() >= config.recoveries());
    }
}
