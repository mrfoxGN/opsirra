package com.opsirra.database.internal;

import com.opsirra.database.DatabaseDiagnostics.*;
import java.util.Set;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import static com.opsirra.database.DatabaseDiagnostics.Capability.*;

@Component
@ConditionalOnProperty(prefix="opsirra.database", name={"enabled","probe"}, havingValue="true")
final class DatabaseProbe {
    static final Set<Capability> CHECKS = Set.of(CONNECTIVITY, AVAILABILITY, ACTIVE_CONNECTIONS,
            CONNECTION_SATURATION, LOCK_CONTENTION, DEADLOCKS, ENGINE_METRICS, RESOURCE_UTILIZATION);

    enum Fixture {
        POSTGRES("1fea2067-e9b9-498b-b5cc-d63a6e49c883", "postgresql", "probepg"),
        MYSQL("0d57f042-91a1-4588-8107-80f7e277cf9c", "mysql", "probemy");

        final UUID id;
        final String provider;
        final String profile;

        Fixture(String id, String provider, String profile) {
            this.id = UUID.fromString(id);
            this.provider = provider;
            this.profile = profile;
        }

        boolean matches(Targets.Entry entry) {
            var target = entry.target();
            return id.equals(target.id()) && provider.equals(target.provider().value())
                    && "lab".equals(target.environment()) && profile.equals(entry.profile());
        }
    }

    private final DatabaseHub hub;
    DatabaseProbe(DatabaseHub hub) { this.hub = hub; }

    @EventListener(ApplicationReadyEvent.class)
    void ready() {
        Thread.startVirtualThread(this::run);
    }

    void run() {
        var log = LoggerFactory.getLogger(DatabaseProbe.class);
        for (var fixture : Fixture.values()) {
            try {
                var result = hub.probe(fixture);
                int count = result.findings().stream().mapToInt(f -> f.evidence().size()).sum();
                boolean passed = result.status() == Status.SUCCESS && result.findings().size() == CHECKS.size()
                        && result.findings().stream().allMatch(f -> !f.evidence().isEmpty());
                log.info("DATABASE_PROBE provider={} passed={} status={} reason={} evidence={} elapsedMs={}",
                        fixture.provider, passed, result.status(), result.reason(), count, result.elapsed().toMillis());
            } catch (RuntimeException ignored) {
                log.warn("DATABASE_PROBE provider={} passed=false status=INTERNAL_ERROR", fixture.provider);
            }
        }
    }
}
