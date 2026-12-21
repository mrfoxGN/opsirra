package com.opsirra.database.internal.postgresql;

import com.opsirra.database.ProviderId;
import com.opsirra.database.DatabaseOperations;
import com.opsirra.database.internal.*;
import java.nio.file.Path;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import static com.opsirra.database.DatabaseDiagnostics.*;
import static com.opsirra.database.DatabaseDiagnostics.Capability.*;
import static com.opsirra.database.DatabaseDiagnostics.Status.*;

@Component
@EnableConfigurationProperties(PostgresProfiles.class)
final class PostgreSqlDiagnostics implements DiagnosticsPort, DatabaseOperations {
    public List<Definition> definitions() { return PostgresOperations.definitions(); }

    private static final Descriptor DESCRIPTOR = new Descriptor(new ProviderId("postgresql"),
            Set.of(Category.RELATIONAL), EnumSet.of(CONNECTIVITY, AVAILABILITY, ACTIVE_CONNECTIONS,
                    CONNECTION_SATURATION, SLOW_OPERATIONS, LOCK_CONTENTION, DEADLOCKS,
                    LONG_RUNNING_TRANSACTIONS, RESOURCE_UTILIZATION, STORAGE_STATISTICS,
                    REPLICATION_HEALTH, INDEX_DIAGNOSTICS, ENGINE_METRICS));
    private final PostgresProfiles profiles;
    private final PostgresConnections connections;

    @Autowired
    PostgreSqlDiagnostics(PostgresProfiles profiles, @Value("${spring.datasource.url:}") String core,
                          @Value("${spring.flyway.url:}") String migrations) {
        this(profiles, new PostgresConnections(new Secrets(Path.of("/run/secrets/opsirra-db")),
                migrations.isBlank() ? List.of(core) : List.of(core, migrations)));
    }

    PostgreSqlDiagnostics(PostgresProfiles profiles, PostgresConnections connections) {
        this.profiles = profiles;
        this.connections = connections;
    }

    public Descriptor descriptor() { return DESCRIPTOR; }

    public boolean approves(String ref, String environment) {
        var p = profiles.profiles().get(ref);
        return p != null && p.valid() && p.environment().equals(environment);
    }

    public List<Reading> collect(String ref, Set<Capability> requested, Budget budget) {
        var profile = profiles.profiles().get(ref);
        if (profile == null) throw new Failure(INVALID_CONFIGURATION, Reason.PROFILE);
        try (var db = connections.open(profile, budget)) {
            budget.overall();
            var stats = identity(db, profile, budget);
            var readings = new ArrayList<Reading>();
            for (var capability : EnumSet.copyOf(requested)) {
                try {
                    readings.add(PostgresOperations.read(db, capability, stats, budget));
                } catch (SQLException error) {
                    budget.check();
                    var failure = PostgresConnections.classify(error);
                    if (failure.status == UNAVAILABLE || failure.status == TIMEOUT) throw failure;
                    readings.add(Reading.failure(capability, failure.status, failure.reason));
                }
            }
            budget.overall();
            return readings;
        } catch (SQLException error) {
            budget.check();
            throw PostgresConnections.classify(error);
        }
    }

    private PostgresOperations.Visibility identity(Connection db, PostgresProfiles.Profile profile, Budget budget) throws SQLException {
        budget.query();
        try (var statement = db.createStatement(); var rs = statement.executeQuery("""
                select current_database(), current_user, session_user,
                       current_setting('transaction_read_only')::boolean,
                       current_setting('server_version_num')::integer / 10000,
                       pg_has_role('pg_read_all_stats','USAGE'),
                       rolsuper or rolcreaterole or rolcreatedb or rolreplication or rolbypassrls
                       or pg_has_role('pg_write_all_data','MEMBER') or pg_has_role('pg_read_all_data','MEMBER')
                       or pg_has_role('pg_execute_server_program','MEMBER')
                       or pg_has_role('pg_read_server_files','MEMBER') or pg_has_role('pg_write_server_files','MEMBER'),
                       current_setting('track_counts')::boolean, current_setting('track_activities')::boolean
                from pg_catalog.pg_roles where rolname=current_user
                """)) {
            if (!rs.next() || !profile.database().equals(rs.getString(1)) ||
                    !profile.user().equals(rs.getString(2)) || !profile.user().equals(rs.getString(3))
                    || !rs.getBoolean(4) || rs.getBoolean(7))
                throw new Failure(INVALID_CONFIGURATION, Reason.PROFILE);
            if (rs.getInt(5) != 17) throw new Failure(UNSUPPORTED, Reason.VERSION);
            return new PostgresOperations.Visibility(rs.getBoolean(6), rs.getBoolean(8), rs.getBoolean(9));
        } finally {
            budget.overall();
        }
    }
}
