package com.opsirra.monitoring;

import com.opsirra.database.*;
import com.opsirra.database.internal.SyntheticKeyValue;
import com.opsirra.database.DatabaseDiagnostics.*;
import com.opsirra.database.DatabaseCatalog.*;
import com.opsirra.ai.Agent;
import com.opsirra.ai.StructuredModel;
import com.opsirra.monitoring.Rule.*;
import com.opsirra.incident.Incidents.*;
import java.time.Instant;
import java.util.List;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.event.*;
import org.springframework.transaction.support.TransactionTemplate;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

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

@org.springframework.context.annotation.Import(SyntheticKeyValue.class)
@SpringBootTest(properties = {"opsirra.database.enabled=true", "spring.datasource.hikari.maximum-pool-size=2",
        "opsirra.destinations=PROMETHEUS=http://metrics,LOKI=http://logs",
        "opsirra.ai.enabled=true", "opsirra.ai.model=probe:1", "opsirra.ai.url=http://127.0.0.1:1"})
@Testcontainers(disabledWithoutDocker = true)
@RecordApplicationEvents
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
class LifecycleTest {
    @MockitoBean Evaluator evaluator;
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

    @Autowired Rules rules;
    @Autowired JdbcClient db;
    @Autowired MockMvc mvc;
    @Autowired ApplicationEvents events;

    Rule create(String name, UUID metrics, UUID logs) {
        UUID service = UUID.randomUUID();
        db.sql("""
            insert into monitored_service(id,name,environment,metrics_id,logs_id,metrics_service,
              metrics_environment,logs_service,logs_environment,verification)
            values (?,?,'lab',?,?,?,'lab',?,'lab','VERIFIED')
            """).params(service,name,metrics,logs,name,name).update();
        return rules.create(service,new Config(Type.SERVICE_AVAILABILITY,true,null,null,null,null,null,null,null));
    }

    void evaluate(Rule rule, int n, String value) {
        var mapping = rules.mapping(rule.serviceId());
        var at = Instant.EPOCH.plusSeconds(30L*n);
        var point = new Sample(java.util.Map.of("__name__","up","service",mapping.name(),"environment","lab",
                "job","demo","instance","a"),at,value,mapping.metricsId(),mapping.metricsSelector());
        rules.apply(rule,mapping,at,Detector.classify(rule.config(),mapping,at,List.of(point)),30);
    }

    @Autowired DatabaseCatalog catalog;
    @Autowired DatabaseDiagnostics diagnostics;
    @Autowired SyntheticKeyValue cache;

    private Request ping(UUID service, UUID target) {
        return new Request(UUID.randomUUID(), UUID.randomUUID(), service, target,
                java.util.Set.of(Capability.CONNECTIVITY, Capability.DEADLOCKS), null);
    }

    private void checkBindings(UUID first, UUID second) {
        var provider = new ProviderId("key-value");
        assertEquals(2, diagnostics.providers().size());
        assertThrows(IllegalArgumentException.class, () -> catalog.register(
                new Registration("missing","lab",new ProviderId("postgresql"),"cache-0")));
        var remote = catalog.register(new Registration("remote","prod",provider,"remote"));
        assertThrows(IllegalArgumentException.class, () -> catalog.bind(first,remote.id(),Relationship.CACHE,true));
        var id = catalog.register(new Registration("cache","lab",provider,"cache-0")).id();
        assertEquals(Status.DISABLED, catalog.testConnection(id).status());
        catalog.enabled(id,true);
        assertEquals(Status.PERMISSION_DENIED, diagnostics.diagnose(ping(first,id)).status());
        catalog.bind(first,id,Relationship.CACHE,true);
        catalog.bind(second,id,Relationship.CACHE,false);
        assertEquals(Status.PERMISSION_DENIED, diagnostics.diagnose(ping(second,id)).status());
        catalog.bind(second,id,Relationship.CACHE,true);
        var result = diagnostics.diagnose(ping(second,id));
        assertEquals(Status.PARTIAL,result.status());
        assertEquals(DatabaseDiagnostics.Scope.NODE,result.findings().getFirst().evidence().getFirst().provenance().scope());
        assertEquals(Status.UNSUPPORTED,result.findings().getLast().assessment().status());
        assertEquals(1,catalog.forService(second).size());
    }

    private void duringOutage(UUID service, Runnable monitoring) throws Exception {
        try (var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = new java.util.ArrayList<java.util.concurrent.Future<Result>>();
            try {
                for (int i=1; i<=4; i++) {
                    var name = "cache-" + i;
                    var id = catalog.register(new Registration(name,"lab",new ProviderId("key-value"),name)).id();
                    catalog.enabled(id,true);
                    catalog.bind(service,id,Relationship.CACHE,true);
                    jobs.add(workers.submit(() -> diagnostics.diagnose(ping(service,id))));
                }
                assertTrue(cache.entered.await(4,java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(5,catalog.forService(service).size());
                assertEquals(Status.BUSY,catalog.testConnection(UUID.randomUUID()).status());
                monitoring.run();
                assertTrue(jobs.stream().noneMatch(java.util.concurrent.Future::isDone));
            } finally {
                cache.resume.countDown();
            }
            for (var job : jobs) assertEquals(Status.UNAVAILABLE,job.get().status());
        }
    }

    record Synthetic(String summary) {}

    @Test void lifecycle(@Autowired Hub hub, @Autowired TransactionTemplate tx,
                         @Autowired StructuredModel model) throws Exception {
        var context = new Agent.Context(UUID.randomUUID(), null, null, Instant.now().plusSeconds(5),
                java.util.Set.of());
        assertEquals(Agent.Status.UNAVAILABLE, model.generate(context, "Summarize", "Synthetic check",
                Synthetic.class, output -> false).status());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        var metrics = hub.add(new Source("metrics", Source.Type.PROMETHEUS, "http://metrics", null));
        var logs = hub.add(new Source("logs", Source.Type.LOKI, "http://logs", null));
        var rule = create("shop",metrics.getId(),logs.getId());
        var other = create("pay",metrics.getId(),logs.getId());
        checkBindings(rule.serviceId(),other.serviceId());
        var id = rule.id();
        evaluate(rule,1,"0");
        var second = rules.get(id,false);
        tx.executeWithoutResult(status -> {
            evaluate(second,2,"0");
            assertEquals(0,events.stream(IncidentOpened.class).count());
            status.setRollbackOnly();
        });
        assertEquals(0,events.stream(IncidentOpened.class).count());
        assertEquals(second,rules.get(id,false));
        duringOutage(rule.serviceId(), () -> {
            try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var a = pool.submit(() -> evaluate(second,2,"0"));
                var b = pool.submit(() -> evaluate(second,2,"0"));
                a.get();
                b.get();
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        evaluate(second,2,"0");
        evaluate(rules.get(id,false),3,"0");
        var open = db.sql("select id from incident").query(UUID.class).single();
        mvc.perform(get("/api/v1/incidents?status=OPEN&severity=CRITICAL&limit=1&serviceId="+rule.serviceId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].observations").value(2));
        mvc.perform(get("/api/v1/incidents?serviceId="+other.serviceId())).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/v1/incidents?limit=101")).andExpect(status().isBadRequest());
        var stale = rules.get(id,false);
        var disabled = rules.change(id,new Config(rule.config().type(),false,null,null,null,null,null,null,null));
        evaluate(stale,4,"1");
        assertEquals(disabled,rules.get(id,false));
        evaluate(rules.change(id,rule.config()),5,"1");
        evaluate(rules.get(id,false),6,"NaN");
        evaluate(rules.get(id,false),7,"1");
        assertEquals(0,events.stream(IncidentResolved.class).count());
        evaluate(rules.get(id,false),8,"1");
        assertEquals(1,events.stream(IncidentResolved.class).count());
        evaluate(rules.get(id,false),9,"0");
        evaluate(rules.get(id,false),10,"0");
        mvc.perform(get("/api/v1/incidents/"+open+"/history")).andExpect(jsonPath("$.length()").value(2));
        assertEquals(2,db.sql("select count(*) from incident").query(Integer.class).single());
        assertEquals(3,db.sql("select count(*) from incident_history").query(Integer.class).single());
        assertFalse(db.sql("select has_table_privilege('incident_history','UPDATE')").query(Boolean.class).single());
        assertEquals(other,rules.get(other.id(),false));
    }
}
