package com.opsirra.database.internal.mysql;

import com.opsirra.database.ProviderId;
import com.opsirra.database.internal.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import javax.net.ssl.SSLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import static com.opsirra.database.DatabaseDiagnostics.*;
import static com.opsirra.database.DatabaseDiagnostics.Capability.*;
import static com.opsirra.database.DatabaseDiagnostics.Status.*;

@Component
@EnableConfigurationProperties(MySqlProfiles.class)
final class MySqlDiagnostics implements DiagnosticsPort {
    private record Metric(String variable, Kind kind, Unit unit) {}
    private static Metric counter(String name) { return new Metric(name,Kind.COUNTER,Unit.COUNT); }
    private static final Map<Capability,List<Metric>> METRICS = Map.of(
            ACTIVE_CONNECTIONS,List.of(new Metric("Threads_connected",Kind.GAUGE,Unit.COUNT),
                    new Metric("Threads_running",Kind.GAUGE,Unit.COUNT)),
            CONNECTION_SATURATION,List.of(new Metric("Threads_connected",Kind.GAUGE,Unit.COUNT)),
            LOCK_CONTENTION,List.of(new Metric("Innodb_row_lock_current_waits",Kind.GAUGE,Unit.COUNT)),
            SLOW_OPERATIONS,List.of(counter("Slow_queries")),
            RESOURCE_UTILIZATION,List.of(new Metric("Bytes_received",Kind.COUNTER,Unit.BYTES),
                    new Metric("Bytes_sent",Kind.COUNTER,Unit.BYTES)),
            ENGINE_METRICS,List.of(counter("Connections"),counter("Aborted_connects")));
    private static final Descriptor DESCRIPTOR = new Descriptor(new ProviderId("mysql"),Set.of(Category.RELATIONAL),
            Set.of(CONNECTIVITY,AVAILABILITY,ACTIVE_CONNECTIONS,CONNECTION_SATURATION,DEADLOCKS,
                    LOCK_CONTENTION,SLOW_OPERATIONS,RESOURCE_UTILIZATION,ENGINE_METRICS));
    private final MySqlProfiles profiles;
    private final Secrets secrets;
    private final List<String> internal;

    @Autowired MySqlDiagnostics(MySqlProfiles profiles, @Value("${spring.datasource.url:}") String core,
                               @Value("${spring.flyway.url:}") String migrations) {
        this(profiles,new Secrets(Path.of("/run/secrets/opsirra-db")),
                migrations.isBlank() ? List.of(core) : List.of(core,migrations));
    }

    MySqlDiagnostics(MySqlProfiles profiles, Secrets secrets, List<String> internal) {
        this.profiles = profiles;
        this.secrets = secrets;
        this.internal = internal;
    }

    public Descriptor descriptor() { return DESCRIPTOR; }

    public boolean approves(String ref, String environment) {
        var p = profiles.profiles().get(ref);
        return p != null && p.valid() && p.environment().equals(environment);
    }

    Connection open(MySqlProfiles.Profile p, Budget budget) throws SQLException, IOException {
        budget.connect();
        if (p == null || !p.valid()) throw invalid();
        DiagnosticDestination.check(internal,p.address(),p.port(),null);
        var settings = new Properties();
        try {
            settings.setProperty("user",p.user());
            settings.setProperty("password",secrets.password(p.credentialRef()));
            settings.setProperty("sslMode","VERIFY_IDENTITY");
            settings.setProperty("trustCertificateKeyStoreUrl",secrets.file(p.trustStoreRef()).toUri().toString());
            settings.setProperty("trustCertificateKeyStoreType","PKCS12");
            settings.setProperty("trustCertificateKeyStorePassword",secrets.password(p.trustPasswordRef()));
        } catch (IOException e) {
            throw invalid();
        }
        for (var key : List.of("fallbackToSystemTrustStore","fallbackToSystemKeyStore","allowMultiQueries",
                "allowLoadLocalInfile","allowUrlInLocalInfile","allowPublicKeyRetrieval","autoReconnect"))
            settings.setProperty(key,"false");
        settings.setProperty("connectTimeout","3000");
        settings.setProperty("socketTimeout","3000");
        settings.setProperty("sessionVariables","transaction_read_only=1,max_execution_time=2000,lock_wait_timeout=1");
        return MySqlSockets.open(p,settings,budget);
    }

    public List<Reading> collect(String ref, Set<Capability> requested, Budget budget) {
        var profile = profiles.profiles().get(ref);
        try (var db = open(profile,budget)) {
            budget.overall();
            boolean instrumented = verify(db,profile.user(),budget);
            var rows = new ArrayList<Reading>();
            for (var capability : requested) {
                try {
                    rows.add(read(db,capability,instrumented,budget));
                } catch (SQLException e) {
                    budget.check();
                    var failure = classify(e);
                    if (failure.status != PERMISSION_DENIED && failure.status != NOT_CONFIGURED) throw failure;
                    rows.add(Reading.failure(capability,failure.status,failure.reason));
                }
            }
            budget.overall();
            return rows;
        } catch (SQLException | IOException e) {
            budget.check();
            throw classify(e);
        }
    }

    private boolean verify(Connection db, String user, Budget budget) throws SQLException {
        budget.query();
        boolean enabled;
        try (var s = db.createStatement(); var r = s.executeQuery("""
                SELECT VERSION(), SUBSTRING_INDEX(CURRENT_USER(),'@',1), @@session.transaction_read_only,
                       @@performance_schema, @@session.max_execution_time
                """)) {
            if (!r.next() || !user.equals(r.getString(2)) || !r.getBoolean(3) || r.getInt(5)!=2000) throw invalid();
            if (!r.getString(1).startsWith("8.4.")) throw new Failure(UNSUPPORTED,Reason.VERSION);
            enabled = r.getBoolean(4);
        }
        budget.query();
        try (var s = db.createStatement()) {
            s.setMaxRows(4);
            try (var r = s.executeQuery("SHOW GRANTS")) {
                int count = 0;
                while (r.next()) {
                    String grant = r.getString(1);
                    if (++count > 3 || !(grant.startsWith("GRANT USAGE ON *.* TO ") ||
                            grant.startsWith("GRANT SELECT ON `performance_schema`.`global_status` TO ") ||
                            grant.startsWith("GRANT SELECT ON `performance_schema`.`events_errors_summary_global_by_error` TO "))
                            || grant.contains("WITH GRANT OPTION")) throw invalid();
                }
                if (count == 0) throw invalid();
            }
        }
        budget.overall();
        return enabled;
    }

    private Reading read(Connection db, Capability c, boolean enabled, Budget budget) throws SQLException {
        if (c == CONNECTIVITY || c == AVAILABILITY)
            return new Reading(c,SUCCESS,Reason.NONE,Instant.now(),List.of(
                    new Fact("mysql.identity",Scope.INSTANCE,null,null,new State(StateCode.REACHABLE))));
        if (c == DEADLOCKS && enabled) {
            budget.query();
            try (var s = db.createStatement(); var r = s.executeQuery("""
                    SELECT SUM_ERROR_RAISED FROM performance_schema.events_errors_summary_global_by_error
                    WHERE ERROR_NUMBER=1213 LIMIT 1
                    """)) {
                if (!r.next()) return Reading.failure(c,NOT_CONFIGURED,Reason.INSTRUMENTATION);
                var value = new Measurement("mysql.deadlock_errors",r.getBigDecimal(1),Kind.COUNTER,Unit.COUNT);
                return new Reading(c,SUCCESS,Reason.NONE,Instant.now(),List.of(
                        new Fact("mysql.error_summary",Scope.INSTANCE,null,null,value)));
            } finally {
                budget.overall();
            }
        }
        if (c == DEADLOCKS) return Reading.failure(c,NOT_CONFIGURED,Reason.INSTRUMENTATION);
        var metrics = METRICS.get(c);
        if (metrics == null) return Reading.failure(c,UNSUPPORTED,Reason.ADAPTER);
        if (!enabled) return Reading.failure(c,NOT_CONFIGURED,Reason.INSTRUMENTATION);
        budget.query();
        var facts = new ArrayList<Fact>();
        try (var s = db.prepareStatement("""
                SELECT VARIABLE_NAME, VARIABLE_VALUE, @@global.max_connections
                FROM performance_schema.global_status WHERE VARIABLE_NAME IN (?,?) LIMIT 2
                """)) {
            s.setString(1,metrics.getFirst().variable());
            s.setString(2,metrics.getLast().variable());
            try (var r = s.executeQuery()) {
                while (r.next()) {
                    String name = r.getString(1);
                    var metric = metrics.stream().filter(m -> m.variable().equalsIgnoreCase(name)).findFirst().orElseThrow();
                    var value = r.getBigDecimal(2);
                    if (value == null) continue;
                    facts.add(fact(metric.variable().toLowerCase(Locale.ROOT),value,metric.kind(),metric.unit()));
                    if (c == CONNECTION_SATURATION) {
                        var limit = r.getBigDecimal(3);
                        facts.add(fact("max_connections",limit,Kind.GAUGE,Unit.COUNT));
                        facts.add(fact("utilization",value.divide(limit,6,RoundingMode.HALF_UP),Kind.RATIO,Unit.FRACTION));
                    }
                }
            }
        } finally {
            budget.overall();
        }
        if (facts.isEmpty()) return Reading.failure(c,NOT_CONFIGURED,Reason.INSTRUMENTATION);
        if (facts.size()<metrics.size()) return new Reading(c,PARTIAL,Reason.INSTRUMENTATION,Instant.now(),facts);
        return new Reading(c,SUCCESS,Reason.NONE,Instant.now(),facts);
    }

    private Fact fact(String key, BigDecimal value, Kind kind, Unit unit) {
        return new Fact("mysql.global_status",Scope.INSTANCE,null,null,new Measurement("mysql."+key,value,kind,unit));
    }

    private static Failure invalid() { return new Failure(INVALID_CONFIGURATION,Reason.PROFILE); }

    private static Failure classify(Exception error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SSLException || cause instanceof java.security.cert.CertificateException)
                return new Failure(INVALID_CONFIGURATION,Reason.TLS);
            if (cause instanceof SocketTimeoutException || cause instanceof SQLTimeoutException)
                return new Failure(TIMEOUT,Reason.DEADLINE);
        }
        if (error instanceof SQLException sql) {
            return switch (sql.getErrorCode()) {
                case 1045 -> new Failure(AUTHENTICATION_FAILED,Reason.LOGIN);
                case 1044,1142,1143,1227 -> new Failure(PERMISSION_DENIED,Reason.PRIVILEGE);
                case 1146 -> new Failure(NOT_CONFIGURED,Reason.INSTRUMENTATION);
                case 1205,3024 -> new Failure(TIMEOUT,Reason.DEADLINE);
                default -> Objects.toString(sql.getSQLState(),"").startsWith("08") ?
                        new Failure(UNAVAILABLE,Reason.CONNECTION) : new Failure(INVALID_RESPONSE,Reason.EXECUTION);
            };
        }
        return new Failure(UNAVAILABLE,Reason.CONNECTION);
    }
}
