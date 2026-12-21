package com.opsirra.integration;

import com.opsirra.integration.ports.UpstreamFailure;

public enum TelemetryFailure {
    DENIED, TIMEOUT, INVALID_QUERY, INVALID_RESPONSE, UNAVAILABLE;

    public static TelemetryFailure classify(RuntimeException error) {
        if (!(error instanceof UpstreamFailure failure)) return UNAVAILABLE;
        return switch (failure.reason()) {
            case AUTHENTICATION_FAILURE, DESTINATION_DENIED -> DENIED;
            case REQUEST_TIMEOUT -> TIMEOUT;
            case INVALID_QUERY -> INVALID_QUERY;
            case INVALID_EXTERNAL_RESPONSE -> INVALID_RESPONSE;
            case CONNECTION_FAILURE, PROVIDER_UNAVAILABLE, MISSING_TELEMETRY -> UNAVAILABLE;
        };
    }
}
