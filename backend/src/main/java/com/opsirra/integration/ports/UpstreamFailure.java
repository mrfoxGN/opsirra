package com.opsirra.integration.ports;

public class UpstreamFailure extends RuntimeException {
    public enum Reason {
        AUTHENTICATION_FAILURE, CONNECTION_FAILURE, REQUEST_TIMEOUT, PROVIDER_UNAVAILABLE,
        INVALID_EXTERNAL_RESPONSE, INVALID_QUERY, MISSING_TELEMETRY, DESTINATION_DENIED
    }

    private final Reason reason;

    public UpstreamFailure() { this(Reason.INVALID_EXTERNAL_RESPONSE); }

    public UpstreamFailure(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() { return reason; }
}
