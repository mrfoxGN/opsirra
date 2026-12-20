package com.opsirra.database.internal.postgresql;

import com.opsirra.database.internal.Secrets;
import com.opsirra.database.internal.DiagnosticsPort.Failure;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.junit.jupiter.api.Assertions.*;

class PostgresSecurityTest {
    @EnableConfigurationProperties(PostgresProfiles.class)
    static class Config {}

    @Test void rejectsUnknownDriverSettings() {
        var runner = new ApplicationContextRunner().withUserConfiguration(Config.class)
                .withPropertyValues("opsirra.database.postgresql.profiles.pg.address=10.2.3.4");
        runner.run(ctx -> assertNull(ctx.getStartupFailure()));
        for (var key : List.of("url","sslmode","socketFactory","options","password"))
            runner.withPropertyValues("opsirra.database.postgresql.profiles.pg."+key+"=bad")
                    .run(ctx -> assertNotNull(ctx.getStartupFailure()));
    }

    private PostgresProfiles.Profile profile(String address,String database,String ref) {
        return new PostgresProfiles.Profile("prod",address,5432,database,"opsirra_diag",ref,"ROOT_CA");
    }

    @Test void onlyApprovedPrivateAddresses() {
        var connection = new PostgresConnections(null,List.of("jdbc:postgresql://10.1.1.1/core"));
        connection.checkDestination(profile("10.1.1.2","inventory","PASSWORD"));
        for (var host : List.of("10.1.1.1","127.0.0.1","0.0.0.0","169.254.169.254","8.8.8.8","db",
                "jdbc:postgresql://10.1.1.2/inventory","10.1.1.2?sslmode=disable","10.01.1.2"))
            assertThrows(Failure.class, () -> connection.checkDestination(profile(host,"inventory","PASSWORD")));
        for (var name : List.of("opsirra","core","db?options=bad","db/other"))
            assertThrows(Failure.class, () -> connection.checkDestination(profile("10.1.1.2",name,"PASSWORD")));
    }

    @Test void rejectsTraversalLinksOversizeAndPublicSecrets(@TempDir Path root) throws Exception {
        var secrets = new Secrets(root);
        for (var ref : List.of("../PASSWORD","/etc/passwd","A/B","bad","A.B",""))
            assertThrows(IOException.class, () -> secrets.password(ref));
        var file = Files.writeString(root.resolve("PASSWORD"),"example");
        Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-r--r--"));
        assertThrows(IOException.class, () -> secrets.password("PASSWORD"));
        Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));
        Files.createSymbolicLink(root.resolve("LINK"),file);
        assertThrows(IOException.class, () -> secrets.password("LINK"));
        Files.writeString(file,"a".repeat(1025));
        assertThrows(IOException.class, () -> secrets.password("PASSWORD"));
    }
}
