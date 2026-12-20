package com.opsirra.registry;

import com.opsirra.integration.application.Hub;
import com.opsirra.integration.domain.Source;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import com.opsirra.integration.ports.*;
import com.opsirra.integration.Observability.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.utility.MountableFile;
import org.springframework.jdbc.core.simple.JdbcClient;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "opsirra.destinations=PROMETHEUS=http://metrics,LOKI=http://logs")
@Testcontainers(disabledWithoutDocker = true)
class PersistenceTest {
    @MockitoBean MetricsPort metricsPort;
    @MockitoBean LogsPort logsPort;

    private static final String RUNTIME = UUID.randomUUID().toString();
    private static final String MIGRATION = UUID.randomUUID().toString();

    @Container static PostgreSQLContainer<?> database = new PostgreSQLContainer<>("postgres:17-alpine")
            .withEnv("CORE_APP_PASSWORD", RUNTIME)
            .withEnv("CORE_MIGRATION_PASSWORD", MIGRATION)
            .withCopyFileToContainer(MountableFile.forHostPath("../deployment/roles.sql"),
                    "/docker-entrypoint-initdb.d/roles.sql");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", database::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "opsirra_app");
        registry.add("spring.datasource.password", () -> RUNTIME);
        registry.add("spring.flyway.url", database::getJdbcUrl);
        registry.add("spring.flyway.user", () -> "opsirra_migrate");
        registry.add("spring.flyway.password", () -> MIGRATION);
    }

    @Test void diagnosticsDefaultOff(@Autowired com.opsirra.database.DatabaseCatalog catalog) {
        assertEquals(com.opsirra.database.DatabaseDiagnostics.Status.DISABLED,
                catalog.testConnection(UUID.randomUUID()).status());
    }

    @Test void runtimeIsRestricted(@Autowired JdbcClient db) {
        assertTrue(db.sql("""
                select current_user = 'opsirra_app'
                    and not (select rolsuper from pg_roles where rolname=current_user)
                    and not has_schema_privilege('public','CREATE')
                    and not has_table_privilege('monitored_service','DELETE')
                    and not has_table_privilege('flyway_schema_history','UPDATE')
                    and has_table_privilege('data_source','UPDATE')
                """).query(Boolean.class).single());
    }

    @Test void storesMappings(@Autowired Hub hub, @Autowired Registry registry) {
        var metrics = hub.add(new Source("metrics", Source.Type.PROMETHEUS, "http://metrics", null));
        var logs = hub.add(new Source("logs", Source.Type.LOKI, "http://logs", null));
        var mapping = registry.register(new Registry.Registration("checkout", "test", metrics.getId(), logs.getId()));
        assertEquals(mapping, registry.get(mapping.id()));
        assertEquals(Verification.UNVERIFIED, mapping.verification());
        assertEquals(new Selection("checkout", "test"), mapping.metricsSelector());
        var custom = registry.register(new Registry.Registration("inventory", "test", metrics.getId(), logs.getId(),
                new Selection("stock", "test", "app", "env"), new Selection("warehouse", "qa")));
        assertEquals(custom, registry.get(custom.id()));
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () ->
                registry.register(new Registry.Registration("duplicate", "test", metrics.getId(), logs.getId(),
                        custom.metricsSelector(), null)));
        assertEquals(2, hub.list().size());
        assertThrows(IllegalArgumentException.class, () -> hub.verifyMapping(logs.getId(), metrics.getId()));
    }
}
