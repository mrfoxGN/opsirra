package com.opsirra.database.internal.postgresql;

import com.opsirra.database.DatabaseOperations.Column;
import com.opsirra.database.DatabaseOperations.Definition;
import com.opsirra.database.internal.Budget;
import java.math.BigDecimal;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import static com.opsirra.database.DatabaseDiagnostics.*;
import static com.opsirra.database.DatabaseDiagnostics.Capability.*;
import static com.opsirra.database.DatabaseDiagnostics.Kind.*;
import static com.opsirra.database.DatabaseDiagnostics.Scope.*;
import static com.opsirra.database.DatabaseDiagnostics.Status.*;
import static com.opsirra.database.DatabaseDiagnostics.Unit.*;
import static com.opsirra.database.internal.DiagnosticsPort.*;

/** Approved, single-row operations only. No caller-controlled SQL or identifiers. */
final class PostgresOperations {
    private static final Fact IDENTITY = new Fact("pg.identity", DATABASE, null, null, new State(StateCode.REACHABLE));
    private record Operation(String id, Scope scope, String sql, List<Column> columns) {}

    private static Column count(String key) { return new Column(key, GAUGE, COUNT); }
    private static Column counter(String key) { return new Column(key, COUNTER, COUNT); }

    private static final Map<Capability, Operation> OPERATIONS = Map.ofEntries(
        Map.entry(ACTIVE_CONNECTIONS, new Operation("pg.activity", DATABASE, """
            select count(*), count(*) filter (where state='active')
            from pg_catalog.pg_stat_activity
            where datname=current_database() and backend_type='client backend' and pid<>pg_backend_pid()
            """, List.of(count("connections.current"), count("connections.active")))),
        Map.entry(CONNECTION_SATURATION, new Operation("pg.capacity", INSTANCE, """
            select count(*), current_setting('max_connections')::int,
                   round(count(*)::numeric/current_setting('max_connections')::int,6),
                   current_setting('superuser_reserved_connections')::int,
                   current_setting('reserved_connections')::int
            from pg_catalog.pg_stat_activity where backend_type='client backend' and pid<>pg_backend_pid()
            """, List.of(count("connections.current"), count("connections.limit"),
                new Column("connections.utilization", RATIO, FRACTION),
                count("postgresql.superuser_reserved"), count("postgresql.reserved")))),
        Map.entry(LOCK_CONTENTION, new Operation("pg.locks", INSTANCE, """
            select count(*) from pg_catalog.pg_locks where not granted
            """, List.of(count("postgresql.locks.waiting_requests")))),
        Map.entry(LONG_RUNNING_TRANSACTIONS, new Operation("pg.transactions", DATABASE, """
            select count(*), round(max(extract(epoch from (statement_timestamp()-xact_start)))*1000)
            from pg_catalog.pg_stat_activity
            where datname=current_database() and backend_type='client backend' and pid<>pg_backend_pid()
              and xact_start <= statement_timestamp() - interval '30 seconds'
            """, List.of(count("transactions.over_30s"), new Column("transactions.oldest_ms", DURATION, MILLISECONDS)))),
        Map.entry(DEADLOCKS, new Operation("pg.deadlocks", DATABASE, """
            select deadlocks, stats_reset from pg_catalog.pg_stat_database where datname=current_database()
            """, List.of(counter("postgresql.deadlocks.total")))),
        Map.entry(ENGINE_METRICS, new Operation("pg.transactions.total", DATABASE, """
            select xact_commit, xact_rollback, stats_reset from pg_catalog.pg_stat_database where datname=current_database()
            """, List.of(counter("postgresql.commits.total"), counter("postgresql.rollbacks.total")))),
        Map.entry(RESOURCE_UTILIZATION, new Operation("pg.io", DATABASE, """
            select blks_read, blks_hit, temp_bytes, stats_reset
            from pg_catalog.pg_stat_database where datname=current_database()
            """, List.of(counter("postgresql.blocks_read.total"), counter("postgresql.blocks_hit.total"),
                new Column("postgresql.temp_bytes.total", COUNTER, BYTES)))),
        Map.entry(STORAGE_STATISTICS, new Operation("pg.size", DATABASE, """
            select pg_catalog.pg_database_size(current_database())
            """, List.of(new Column("storage.database", GAUGE, BYTES)))),
        Map.entry(INDEX_DIAGNOSTICS, new Operation("pg.indexes", DATABASE, """
            select count(*), sum(idx_scan) from pg_catalog.pg_stat_user_indexes
            """, List.of(count("postgresql.user_indexes"), counter("postgresql.index_scans.total")))),
        Map.entry(SLOW_OPERATIONS, new Operation("pg.statements", DATABASE, """
            select count(*), sum(calls), round(max(mean_exec_time)::numeric,3)
            from public.pg_stat_statements
            where dbid=(select oid from pg_catalog.pg_database where datname=current_database())
              and mean_exec_time >= 1000
            """, List.of(count("postgresql.slow_statement_groups"), counter("postgresql.slow_group_calls.total"),
                new Column("postgresql.slowest_group_mean_ms", DURATION, MILLISECONDS))))
    );

    private static boolean cumulative(Capability c) {
        return c == ENGINE_METRICS || c == DEADLOCKS || c == RESOURCE_UTILIZATION;
    }

    static List<Definition> definitions() {
        var definitions = new ArrayList<Definition>();
        for (var capability : List.of(CONNECTIVITY, AVAILABILITY))
            definitions.add(new Definition(capability, IDENTITY.operation(), IDENTITY.scope(), List.of(),
                    Set.of(((State) IDENTITY.value()).value()), false));
        OPERATIONS.forEach((c, op) -> definitions.add(new Definition(c, op.id(), op.scope(),
                op.columns(), Set.of(), cumulative(c))));
        return List.copyOf(definitions);
    }

    record Visibility(boolean stats, boolean counts, boolean activities) {}

    static Reading read(Connection db, Capability c, Visibility visibility, Budget budget) throws SQLException {
        if (c == CONNECTIVITY || c == AVAILABILITY)
            return success(c, List.of(IDENTITY));
        if (c == SLOW_OPERATIONS) {
            var reason = instrumentation(db, budget);
            if (reason != Reason.NONE) return Reading.failure(c, NOT_CONFIGURED, reason);
        }
        if ((!visibility.counts() && Set.of(ENGINE_METRICS, DEADLOCKS, RESOURCE_UTILIZATION, INDEX_DIAGNOSTICS).contains(c))
                || (!visibility.activities() && Set.of(ACTIVE_CONNECTIONS, CONNECTION_SATURATION, LONG_RUNNING_TRANSACTIONS).contains(c)))
            return Reading.failure(c, NOT_CONFIGURED, Reason.INSTRUMENTATION);
        if (!visibility.stats() && (c == ACTIVE_CONNECTIONS || c == CONNECTION_SATURATION ||
                c == LONG_RUNNING_TRANSACTIONS || c == REPLICATION_HEALTH || c == SLOW_OPERATIONS))
            return Reading.failure(c, PERMISSION_DENIED, Reason.PRIVILEGE);
        if (c == REPLICATION_HEALTH) return replication(db, budget);
        var op = OPERATIONS.get(c);
        if (op == null) return Reading.failure(c, UNSUPPORTED, Reason.ADAPTER);
        budget.query();
        try (var statement = db.createStatement(); var rs = statement.executeQuery(op.sql())) {
            if (!rs.next()) return Reading.failure(c, INVALID_RESPONSE, Reason.EXECUTION);
            var reset = cumulative(c) ? rs.getTimestamp("stats_reset") : null;
            List<Fact> facts = new ArrayList<>();
            for (int i = 0; i < op.columns().size(); i++) {
                var column = op.columns().get(i);
                BigDecimal value = rs.getBigDecimal(i + 1);
                if (value == null) continue; // No age or mean exists for an empty population.
                facts.add(new Fact(op.id(), op.scope(), null, reset == null ? null : reset.toInstant(),
                        new Measurement(column.key(), value, column.kind(), column.unit())));
            }
            if (facts.isEmpty()) return Reading.failure(c, NOT_CONFIGURED, Reason.INSTRUMENTATION);
            return success(c, facts);
        } finally {
            budget.overall();
        }
    }

    private static Reason instrumentation(Connection db, Budget budget) throws SQLException {
        budget.query();
        try (var statement = db.createStatement(); var rs = statement.executeQuery("""
            select exists (
                select 1 from pg_catalog.pg_extension e join pg_catalog.pg_depend d on d.refobjid=e.oid
                where e.extname='pg_stat_statements' and d.deptype='e'
                  and d.refclassid='pg_extension'::regclass and d.classid='pg_class'::regclass
                  and d.objid=to_regclass('public.pg_stat_statements')
            ), current_setting('pg_stat_statements.track', true)
            """)) {
            rs.next();
            if (!rs.getBoolean(1)) return Reason.EXTENSION;
            return Set.of("top", "all").contains(Objects.toString(rs.getString(2), "")) ?
                    Reason.NONE : Reason.INSTRUMENTATION;
        } finally {
            budget.overall();
        }
    }

    private static Reading replication(Connection db, Budget budget) throws SQLException {
        budget.query();
        try (var statement = db.createStatement(); var rs = statement.executeQuery("""
            select pg_is_in_recovery(), count(*), count(*) filter (where state='streaming')
            from pg_catalog.pg_stat_replication
            """)) {
            rs.next();
            var role = rs.getBoolean(1) ? StateCode.STANDBY : StateCode.PRIMARY;
            List<Fact> facts = new ArrayList<>();
            facts.add(new Fact("pg.recovery", INSTANCE, null, null, new State(role)));
            facts.add(new Fact("pg.senders", INSTANCE, null, null,
                    new Measurement("postgresql.wal_senders", rs.getBigDecimal(2), GAUGE, COUNT)));
            facts.add(new Fact("pg.senders", INSTANCE, null, null,
                    new Measurement("postgresql.streaming_senders", rs.getBigDecimal(3), GAUGE, COUNT)));
            // No expected topology or upstream lag baseline is available.
            return new Reading(REPLICATION_HEALTH, PARTIAL, Reason.VISIBILITY, Instant.now(), facts);
        } finally {
            budget.overall();
        }
    }

    private static Reading success(Capability c, List<Fact> facts) {
        return new Reading(c, SUCCESS, Reason.NONE, Instant.now(), facts);
    }
}
