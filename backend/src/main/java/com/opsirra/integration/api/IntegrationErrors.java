package com.opsirra.integration.api;

import com.opsirra.integration.ports.UpstreamFailure;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
class IntegrationErrors {
    @ExceptionHandler(UpstreamFailure.class)
    ResponseEntity<Map<String,String>> unavailable(UpstreamFailure failure) {
        int status = switch (failure.reason()) {
            case INVALID_QUERY -> 400;
            case REQUEST_TIMEOUT -> 504;
            case PROVIDER_UNAVAILABLE -> 503;
            case MISSING_TELEMETRY -> 404;
            default -> 502;
        };
        return ResponseEntity.status(status).body(Map.of("code", failure.reason().name()));
    }
}
