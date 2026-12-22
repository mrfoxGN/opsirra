package com.opsirra.database;

import java.util.List;
import java.util.UUID;

/** Trusted operator operations. No HTTP or model-facing entry point. */
public interface DatabaseCatalog {
    enum Relationship { PRIMARY_STORE, READ_REPLICA, CACHE, SEARCH, ANALYTICS, OTHER }
    record Registration(String name, String environment, ProviderId provider, String profileRef) {}
    record Target(UUID id, String name, String environment, ProviderId provider, boolean enabled, long revision) {}
    record Binding(Target target, Relationship relationship, boolean enabled) {}

    Target register(Registration registration);
    Target enabled(UUID targetId, boolean enabled);
    void bind(UUID serviceId, UUID targetId, Relationship relationship, boolean enabled);
    boolean eligible(UUID serviceId, String environment);
    List<Binding> forService(UUID serviceId);
    DatabaseDiagnostics.Result testConnection(UUID targetId);
}
