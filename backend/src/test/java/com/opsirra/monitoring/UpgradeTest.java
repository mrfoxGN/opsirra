package com.opsirra.monitoring;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.utility.MountableFile;
import java.sql.DriverManager;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class UpgradeTest {
    static final String PASSWORD = UUID.randomUUID().toString();
    @Container static PostgreSQLContainer<?> database = new PostgreSQLContainer<>("postgres:17-alpine")
            .withEnv("CORE_APP_PASSWORD", PASSWORD)
            .withEnv("CORE_MIGRATION_PASSWORD", PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath("../deployment/roles.sql"),
                    "/docker-entrypoint-initdb.d/roles.sql");

    @Test void upgradesV3() throws Exception {
        var url = database.getJdbcUrl();
        Flyway.configure().dataSource(url,"opsirra_migrate",PASSWORD).target("3").load().migrate();
        try (var connection = DriverManager.getConnection(url,"opsirra_app",PASSWORD);
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                insert into data_source(id,name,integration_type,endpoint,connection_status,created_at,updated_at)
                values (gen_random_uuid(),'existing','PROMETHEUS','http://metrics','UNKNOWN',now(),now())
                """);
            assertEquals(1,Flyway.configure().dataSource(url,"opsirra_migrate",PASSWORD).target("4").load().migrate().migrationsExecuted);
            try (var rows = statement.executeQuery("""
                    select name,has_table_privilege('monitoring_rule','UPDATE'),
                      has_table_privilege('incident','DELETE') from data_source
                    """)) {
                assertTrue(rows.next());
                assertEquals("existing",rows.getString(1));
                assertTrue(rows.getBoolean(2));
                assertFalse(rows.getBoolean(3));
            }
            assertEquals(1, Flyway.configure().dataSource(url,"opsirra_migrate",PASSWORD)
                    .target("5").load().migrate().migrationsExecuted);
            try (var rows = statement.executeQuery("""
                    select name, has_column_privilege('database_target','profile_ref','INSERT'),
                      has_column_privilege('database_target','enabled','UPDATE'),
                      has_column_privilege('database_target','profile_ref','UPDATE'),
                      has_table_privilege('service_database_binding','DELETE'),
                      has_table_privilege('incident','DELETE'),
                      has_column_privilege('database_target','enabled','INSERT') from data_source
                    """)) {
                assertTrue(rows.next());
                assertEquals("existing", rows.getString(1));
                assertTrue(rows.getBoolean(2));
                assertTrue(rows.getBoolean(3));
                assertFalse(rows.getBoolean(4));
                assertFalse(rows.getBoolean(5));
                assertFalse(rows.getBoolean(6));
                assertFalse(rows.getBoolean(7));
            }
        }
    }
}
