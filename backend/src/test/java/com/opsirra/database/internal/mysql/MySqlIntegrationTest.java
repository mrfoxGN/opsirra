package com.opsirra.database.internal.mysql;

import com.opsirra.database.internal.*;
import com.opsirra.database.internal.DiagnosticsPort.*;
import java.net.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.MountableFile;
import static com.opsirra.database.DatabaseDiagnostics.*;
import static com.opsirra.database.DatabaseDiagnostics.Capability.*;
import static com.opsirra.database.DatabaseDiagnostics.Status.*;
import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MySqlIntegrationTest {
    @TempDir static Path root;
    static final String password = UUID.randomUUID().toString();
    static final String trustPassword = UUID.randomUUID().toString();
    static final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    static final GenericContainer<?> server = new GenericContainer<>("mysql:8.4")
            .withImagePullPolicy(image -> false).withExposedPorts(3306)
            .withEnv("MYSQL_ROOT_PASSWORD",UUID.randomUUID().toString())
            .withCommand("--ssl-cert=/tmp/server.crt","--ssl-key=/tmp/server.key",
                    "--ssl-ca=/tmp/server.crt","--require-secure-transport=ON","--mysqlx=OFF");

    static void secure(Path file) throws Exception {
        Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));
    }

    static void certificate(String name) throws Exception {
        var cert = root.resolve(name+".crt");
        var proc = new ProcessBuilder("openssl","req","-x509","-nodes","-newkey","rsa:2048",
                "-subj","/CN=fixture","-addext","subjectAltName=IP:127.0.0."+(name.equals("other")?"2":"1"),"-days","1",
                "-keyout",root.resolve(name+".key").toString(),"-out",cert.toString())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        assertEquals(0,proc.waitFor());
        var ks = KeyStore.getInstance("PKCS12");
        ks.load(null,null);
        try (var in = Files.newInputStream(cert)) {
            ks.setCertificateEntry("server",CertificateFactory.getInstance("X.509").generateCertificate(in));
        }
        var file = root.resolve(name.toUpperCase(Locale.ROOT));
        try (var out = Files.newOutputStream(file)) { ks.store(out,trustPassword.toCharArray()); }
        secure(file);
    }

    @BeforeAll static void start() throws Exception {
        certificate("server");
        certificate("other");
        secure(Files.writeString(root.resolve("PASSWORD"),password));
        secure(Files.writeString(root.resolve("STORE_PASS"),trustPassword));
        secure(Files.writeString(root.resolve("BAD"),"INVALID_PASSWORD"));
        var init = Files.writeString(root.resolve("fixture.sql"),"""
                CREATE USER 'opsirra_diag'@'%%' IDENTIFIED BY '%1$s' REQUIRE SSL;
                CREATE USER 'opsirra_diag_limited'@'%%' IDENTIFIED BY '%1$s' REQUIRE SSL;
                CREATE USER 'opsirra_diag_extra'@'%%' IDENTIFIED BY '%1$s' REQUIRE SSL;
                GRANT SELECT ON performance_schema.global_status TO 'opsirra_diag'@'%%';
                GRANT SELECT ON performance_schema.events_errors_summary_global_by_error TO 'opsirra_diag'@'%%';
                GRANT CREATE ON *.* TO 'opsirra_diag_extra'@'%%';
                """.formatted(password));
        for (var name : List.of("server.crt","server.key"))
            server.withCopyFileToContainer(MountableFile.forHostPath(root.resolve(name),0444),"/tmp/"+name);
        server.withCopyFileToContainer(MountableFile.forHostPath(init,0444),"/docker-entrypoint-initdb.d/fixture.sql");
        server.start();
    }

    @AfterAll static void stop() { timer.shutdownNow(); server.stop(); }

    MySqlProfiles.Profile profile(String user,String secret,String trust) {
        return new MySqlProfiles.Profile("lab","127.0.0.1",server.getMappedPort(3306),user,secret,trust,"STORE_PASS");
    }

    MySqlDiagnostics adapter(MySqlProfiles.Profile p) {
        return new MySqlDiagnostics(new MySqlProfiles(Map.of("fixture",p)),new Secrets(root),
                List.of("jdbc:postgresql://127.0.0.1:1/opsirra"));
    }

    List<Reading> run(MySqlProfiles.Profile p, Capability... capabilities) {
        try (var budget = BudgetTestSupport.start(timer)) {
            return adapter(p).collect("fixture",Set.of(capabilities),budget);
        }
    }

    @Test void metrics() {
        var p = profile("opsirra_diag","PASSWORD","SERVER");
        assertTrue(adapter(p).approves("fixture","lab"));
        assertFalse(adapter(p).approves("fixture","prod"));
        assertFalse(adapter(p).approves("missing","lab"));
        for (var c : adapter(p).descriptor().capabilities()) {
            var row = run(p,c).getFirst();
            System.out.println(c+" "+row.status()+" "+row.facts().stream().map(Fact::value).toList());
            assertEquals(SUCCESS,row.status(),c.name());
            assertTrue(row.facts().stream().allMatch(f -> f.scope()==Scope.INSTANCE));
            assertFalse(row.toString().contains(password));
        }
        assertEquals(UNSUPPORTED,run(p,INDEX_DIAGNOSTICS).getFirst().status());
    }

    @Test void grantBoundaries() {
        var limited = profile("opsirra_diag_limited","PASSWORD","SERVER");
        assertEquals(PERMISSION_DENIED,run(limited,DEADLOCKS).getFirst().status());
        var extra = profile("opsirra_diag_extra","PASSWORD","SERVER");
        assertEquals(INVALID_CONFIGURATION,assertThrows(Failure.class,()->run(extra,CONNECTIVITY)).status);
    }

    @Test void tlsAndReadOnly() throws Exception {
        var p = profile("opsirra_diag","PASSWORD","SERVER");
        try (var budget = BudgetTestSupport.start(timer); var db = adapter(p).open(p,budget);
             var sql = db.createStatement()) {
            try (var r = sql.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'")) {
                assertTrue(r.next());
                assertFalse(r.getString(2).isBlank());
            }
            try (var r = sql.executeQuery("SELECT @@session.transaction_read_only")) {
                assertTrue(r.next());
                assertTrue(r.getBoolean(1));
            }
            assertTrue(db.isReadOnly());
            assertThrows(SQLException.class,()->sql.execute("create database forbidden"));
        }
    }

    @Test void trustAuthenticationAndRecovery() {
        var bad = profile("opsirra_diag","BAD","SERVER");
        var failure = assertThrows(Failure.class,()->run(bad,CONNECTIVITY));
        assertEquals(AUTHENTICATION_FAILED,failure.status);
        assertFalse(failure.toString().contains("INVALID_PASSWORD"));
        var other = profile("opsirra_diag","PASSWORD","OTHER");
        assertEquals(Reason.TLS,assertThrows(Failure.class,()->run(other,CONNECTIVITY)).reason);
        assertEquals(SUCCESS,run(profile("opsirra_diag","PASSWORD","SERVER"),CONNECTIVITY).getFirst().status());
    }

    @Test void handshakeDeadline() throws Exception {
        try (var stalled = new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
            var p = new MySqlProfiles.Profile("lab","127.0.0.1",stalled.getLocalPort(),"opsirra_diag",
                    "PASSWORD","SERVER","STORE_PASS");
            assertEquals(TIMEOUT,assertThrows(Failure.class,()->run(p,CONNECTIVITY)).status);
        } finally { Thread.interrupted(); }
    }

    @Test void invalidProfiles() {
        for (var host : List.of("jdbc:mysql://db", "10.0.0.1?sslMode=DISABLED", "169.254.169.254", "8.8.8.8"))
            assertFalse(new MySqlProfiles.Profile("prod",host,3306,"opsirra_diag","PASSWORD","SERVER","STORE_PASS").valid());
        assertFalse(profile("root","PASSWORD","SERVER").valid());
        assertFalse(profile("opsirra_diag","../PASSWORD","SERVER").valid());
        var internal = new MySqlProfiles.Profile("lab","127.0.0.1",1,"opsirra_diag","PASSWORD","SERVER","STORE_PASS");
        assertEquals(INVALID_CONFIGURATION,assertThrows(Failure.class,()->run(internal,CONNECTIVITY)).status);
    }

    @Test @Order(Integer.MAX_VALUE) void trustedCertificateWithWrongIp() throws Exception {
        for (var ext : List.of(".crt",".key"))
            server.copyFileToContainer(MountableFile.forHostPath(root.resolve("other"+ext),0444),"/tmp/server"+ext);
        var reload = server.execInContainer("sh","-c",
                "MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql -uroot -e 'ALTER INSTANCE RELOAD TLS'");
        assertEquals(0,reload.getExitCode());
        var mismatch = profile("opsirra_diag","PASSWORD","OTHER");
        assertEquals(Reason.TLS,assertThrows(Failure.class,()->run(mismatch,CONNECTIVITY)).reason);
    }
}
