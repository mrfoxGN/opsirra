package com.opsirra.registry;

import com.opsirra.integration.Observability.Selection;
import com.opsirra.integration.Observability.Verification;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class MappingRepository {
    private final JdbcClient db;

    MappingRepository(JdbcClient db) { this.db = db; }

    private static Selection selector(ResultSet row, String prefix) throws SQLException {
        return new Selection(row.getString(prefix + "_service"), row.getString(prefix + "_environment"),
                row.getString(prefix + "_service_label"), row.getString(prefix + "_environment_label"));
    }

    private static final RowMapper<Mapping> ROW = (row, index) -> new Mapping(
            row.getObject("id", UUID.class), row.getString("name"), row.getString("environment"),
            row.getObject("metrics_id", UUID.class), row.getObject("logs_id", UUID.class),
            selector(row, "metrics"), selector(row, "logs"), Verification.valueOf(row.getString("verification")));

    void insert(Mapping mapping) {
        var metrics = mapping.metricsSelector();
        var logs = mapping.logsSelector();
        db.sql("""
                insert into monitored_service (id, name, environment, metrics_id, logs_id,
                    metrics_service, metrics_environment, metrics_service_label, metrics_environment_label,
                    logs_service, logs_environment, logs_service_label, logs_environment_label, verification)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """).params(mapping.id(), mapping.name(), mapping.environment(), mapping.metricsId(), mapping.logsId(),
                metrics.service(), metrics.environment(), metrics.serviceLabel(), metrics.environmentLabel(),
                logs.service(), logs.environment(), logs.serviceLabel(), logs.environmentLabel(),
                mapping.verification().name()).update();
    }

    List<Mapping> list() {
        return db.sql("select * from monitored_service").query(ROW).list();
    }

    Mapping get(UUID id) {
        return db.sql("select * from monitored_service where id=?").param(id).query(ROW).optional().orElseThrow();
    }
}
