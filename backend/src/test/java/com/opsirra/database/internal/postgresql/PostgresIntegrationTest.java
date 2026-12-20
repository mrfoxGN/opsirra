package com.opsirra.database.internal.postgresql;

import com.opsirra.database.internal.*;
import com.opsirra.database.internal.DiagnosticsPort.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.net.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.time.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import static com.opsirra.database.DatabaseDiagnostics.*;
import static com.opsirra.database.DatabaseDiagnostics.Capability.*;
import static com.opsirra.database.DatabaseDiagnostics.Status.*;
import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PostgresIntegrationTest {
    @TempDir static Path folder;
    static final PostgreSQLContainer<?> server = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("fixture").withUsername("bootstrap").withPassword(UUID.randomUUID().toString())
            .withCommand("postgres","-c","shared_preload_libraries=pg_stat_statements")
            .withImagePullPolicy(image -> false);
    static final String secret = UUID.randomUUID().toString();
    static final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    static final String internal = "jdbc:postgresql://127.0.0.1:1/opsirra";
    static PostgresConnections connections;
    static PostgresProfiles.Profile profile;

    private static void certificate(String name, String ip) throws Exception {
        var process = new ProcessBuilder("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                "-days", "1", "-subj", "/CN=fixture", "-addext", "subjectAltName=IP:" + ip,
                "-keyout", folder.resolve(name + ".key").toString(), "-out", folder.resolve(name).toString())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        assertEquals(0, process.waitFor());
        Files.setPosixFilePermissions(folder.resolve(name), PosixFilePermissions.fromString("rw-------"));
    }

    @BeforeAll static void setup() throws Exception {
        certificate("CA", "127.0.0.1");
        certificate("OTHER", "127.0.0.2");
        var init = Files.writeString(folder.resolve("tls.sh"), """
                #!/bin/sh
                set -e
                cp /tmp/CA "$PGDATA/server.crt"
                cp /tmp/CA.key "$PGDATA/server.key"
                chmod 600 "$PGDATA/server.key"
                echo "ssl=on" >> "$PGDATA/postgresql.conf"
                """);
        for (String file : List.of("CA", "CA.key","OTHER","OTHER.key"))
            server.withCopyFileToContainer(MountableFile.forHostPath(folder.resolve(file), 0644), "/tmp/" + file);
        server.withCopyFileToContainer(MountableFile.forHostPath(init, 0755), "/docker-entrypoint-initdb.d/tls.sh");
        server.start();
        try (var admin = server.createConnection(""); var sql = admin.createStatement()) {
            sql.execute("create role opsirra_diag login password '" + secret + "'");
            sql.execute("create role opsirra_diag_limited login password '" + secret + "'");
            sql.execute("grant pg_read_all_stats to opsirra_diag");
            sql.execute("revoke create on schema public from public");
            sql.execute("revoke temporary on database fixture from public");
            sql.execute("create table private_records (payload text)");
            sql.execute("insert into private_records values ('DO_NOT_EXPORT')");
        }
        password(secret);
        connections = new PostgresConnections(new Secrets(folder), List.of(internal));
        profile = config("opsirra_diag", "CA", server.getFirstMappedPort());
    }

    static void password(String value) throws Exception {
        Files.writeString(folder.resolve("PASSWORD"), value);
        Files.setPosixFilePermissions(folder.resolve("PASSWORD"), PosixFilePermissions.fromString("rw-------"));
    }

    static PostgresProfiles.Profile config(String user, String ca, int port) {
        return new PostgresProfiles.Profile("lab","127.0.0.1",port,"fixture",user,"PASSWORD",ca);
    }

    @AfterAll static void close() {
        timer.shutdownNow();
        server.stop();
    }

    private List<Reading> run(PostgresProfiles.Profile p, Capability... requested) {
        var adapter = new PostgreSqlDiagnostics(new PostgresProfiles(Map.of("fixture", p)), connections);
        try (var budget = BudgetTestSupport.start(timer)) {
            return adapter.collect("fixture", Set.of(requested), budget);
        }
    }

    @Test void baseline() throws Exception {
        var rows = run(profile, CONNECTIVITY, AVAILABILITY, ACTIVE_CONNECTIONS, CONNECTION_SATURATION,
                ENGINE_METRICS, DEADLOCKS, LOCK_CONTENTION, LONG_RUNNING_TRANSACTIONS);
        assertEquals(8, rows.size());
        for (var row : rows) {
            assertEquals(SUCCESS, row.status());
            System.out.println(row.capability() + " " + row.facts().stream()
                    .map(f -> f.scope() + " " + f.value()).toList());
        }
        assertTrue(rows.stream().filter(r -> r.capability() == CONNECTION_SATURATION)
                .flatMap(r -> r.facts().stream()).allMatch(f -> f.scope() == Scope.INSTANCE));
        assertTrue(rows.stream().filter(r -> r.capability() == DEADLOCKS)
                .flatMap(r -> r.facts().stream()).allMatch(f -> ((Measurement) f.value()).kind() == Kind.COUNTER));
        var extra = run(profile, STORAGE_STATISTICS, INDEX_DIAGNOSTICS, RESOURCE_UTILIZATION,
                REPLICATION_HEALTH, SLOW_OPERATIONS);
        for (var row : extra) {
            System.out.println(row.capability() + " " + row.status() + " " + row.reason());
            assertEquals(switch (row.capability()) {
                case REPLICATION_HEALTH -> PARTIAL;
                case SLOW_OPERATIONS -> NOT_CONFIGURED;
                default -> SUCCESS;
            }, row.status());
        }
        assertFalse(extra.toString().contains("private_records"));
        assertFalse(rows.toString().contains(secret));
    }

    @Test void permissionAndReadOnly() throws Exception {
        var limited = config("opsirra_diag_limited","CA",profile.port());
        assertEquals(PERMISSION_DENIED, run(limited,LONG_RUNNING_TRANSACTIONS).getFirst().status());
        try (var budget = BudgetTestSupport.start(timer); var db = connections.open(profile,budget);
             var sql = db.createStatement()) {
            assertEquals("42501", assertThrows(SQLException.class,
                    () -> sql.execute("select * from public.private_records")).getSQLState());
            assertEquals("25006", assertThrows(SQLException.class,
                    () -> sql.execute("create table public.forbidden(id int)")).getSQLState());
        }
    }

    @Test void wrongPasswordAndRotation() throws Exception {
        try {
            password("INVALID_PASSWORD");
            var failure = assertThrows(Failure.class, () -> run(profile, CONNECTIVITY));
            assertEquals(AUTHENTICATION_FAILED, failure.status);
            assertFalse(failure.toString().contains("INVALID_PASSWORD"));
        } finally {
            password(secret);
        }
        assertEquals(SUCCESS, run(profile, CONNECTIVITY).getFirst().status());
    }

    @Test void rejectUntrustedCertificate() {
        var failure = assertThrows(Failure.class,
                () -> run(config("opsirra_diag", "OTHER", profile.port()), CONNECTIVITY));
        assertEquals(Reason.TLS, failure.reason);
    }

    @Test void connectBudgetIncludesHandshake() throws Exception {
        try (var stalled = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var start = System.nanoTime();
            var failure = assertThrows(Failure.class, () ->
                    run(config("opsirra_diag", "CA", stalled.getLocalPort()), CONNECTIVITY));
            assertEquals(TIMEOUT, failure.status);
            assertTrue(Duration.ofNanos(System.nanoTime()-start).toMillis() < 4000);
        } finally {
            Thread.interrupted();
        }
    }

    @Test void refusedConnectionAndRecovery() throws Exception {
        int port;
        try (var ephemeral = new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
            port = ephemeral.getLocalPort();
        }
        var failed = assertThrows(Failure.class, () -> run(config("opsirra_diag","CA",port),CONNECTIVITY));
        assertEquals(UNAVAILABLE,failed.status);
        assertEquals(SUCCESS,run(profile,CONNECTIVITY).getFirst().status());
    }

    @Test void queryDeadlineAndRecovery() throws Exception {
        long start = System.nanoTime();
        try (var budget = BudgetTestSupport.start(timer); var db = connections.open(profile,budget);
             var sql = db.createStatement()) {
            budget.query();
            assertThrows(SQLException.class, () -> sql.execute("select pg_sleep(6)"));
            assertTrue(Duration.ofNanos(System.nanoTime()-start).toMillis() < 3500);
        } finally {
            Thread.interrupted();
        }
        assertEquals(SUCCESS,run(profile,CONNECTIVITY).getFirst().status());
    }

    @Test @Order(2147483646) void optionalExtension() throws Exception {
        try (var admin = server.createConnection(""); var sql = admin.createStatement()) {
            sql.execute("create extension pg_stat_statements");
            sql.execute("select pg_sleep(1.1), 'PRIVATE_LITERAL'");
        }
        var row = run(profile,SLOW_OPERATIONS).getFirst();
        assertEquals(SUCCESS,row.status());
        assertTrue(((Measurement) row.facts().getFirst().value()).value().intValue() > 0);
        assertFalse(row.toString().contains("PRIVATE_LITERAL"));
        assertFalse(row.toString().contains("pg_sleep"));
    }

    @Test @Order(Integer.MAX_VALUE) void rejectTrustedCertificateForWrongIp() throws Exception {
        try (var admin = server.createConnection(""); var sql = admin.createStatement()) {
            var result = server.execInContainer("sh","-c",
                    "cat /tmp/OTHER > $PGDATA/server.crt && cat /tmp/OTHER.key > $PGDATA/server.key");
            assertEquals(0,result.getExitCode());
            sql.execute("select pg_reload_conf()");
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(4)).until(() -> {
                try { run(profile,CONNECTIVITY); return false; }
                catch (Failure e) { return e.reason == Reason.TLS; }
            });
            var failure = assertThrows(Failure.class, () ->
                    run(config("opsirra_diag","OTHER",profile.port()),CONNECTIVITY));
            assertTrue(failure.reason == Reason.TLS || failure.reason == Reason.CONNECTION);
        }
    }
}
