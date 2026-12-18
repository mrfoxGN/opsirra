package com.opsirra.integration.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "data_source")
public class Source {
    public enum Type { PROMETHEUS, LOKI }
    public enum Status { UNKNOWN, CONNECTED, FAILED }

    @Id private UUID id;
    private String name;
    @Enumerated(EnumType.STRING) private Type integrationType;
    private String endpoint;
    private String authenticationReference;
    @Enumerated(EnumType.STRING) private Status connectionStatus;
    private Instant createdAt;
    private Instant updatedAt;

    protected Source() {}

    public Source(String name, Type type, String endpoint, String reference) {
        this.id = UUID.randomUUID();
        this.name = name;
        this.integrationType = type;
        this.endpoint = endpoint;
        this.authenticationReference = reference;
        this.createdAt = Instant.now();
        record(Status.UNKNOWN);
    }

    public void record(Status status) {
        connectionStatus = status;
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public Type getIntegrationType() { return integrationType; }
    public String getEndpoint() { return endpoint; }
    @JsonIgnore public String getAuthenticationReference() { return authenticationReference; }
    public Status getConnectionStatus() { return connectionStatus; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
