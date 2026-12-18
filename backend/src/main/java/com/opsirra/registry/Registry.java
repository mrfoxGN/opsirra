package com.opsirra.registry;

import com.opsirra.integration.Observability.*;
import com.opsirra.shared.Identifier;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/services")
class Registry {
    private final RegistryService service;

    Registry(RegistryService service) { this.service = service; }

    record Registration(@NotNull @Pattern(regexp = Identifier.VALID) String name,
                        @NotNull @Pattern(regexp = Identifier.VALID) String environment,
                        @NotNull UUID metricsId, @NotNull UUID logsId,
                        Selection metricsSelector, Selection logsSelector) {
        Registration(String name, String environment, UUID metricsId, UUID logsId) {
            this(name, environment, metricsId, logsId, null, null);
        }
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Mapping register(@RequestBody @Valid Registration request) {
        return service.register(request);
    }

    @GetMapping
    List<Mapping> list() { return service.list(); }

    @GetMapping("/{id}")
    Mapping get(@PathVariable UUID id) { return service.get(id); }

    record Result<T>(UUID serviceId, @com.fasterxml.jackson.annotation.JsonUnwrapped T telemetry) {}

    @GetMapping("/{id}/metrics")
    ResponseEntity<List<Result<Sample>>> metrics(@PathVariable UUID id, @RequestParam String metric,
                                         @RequestParam(required = false) Instant start,
                                         @RequestParam(required = false) Instant end) {
        return telemetry(id, service.metrics(id, metric, start, end));
    }

    @GetMapping("/{id}/logs")
    ResponseEntity<List<Result<Entry>>> logs(@PathVariable UUID id, @RequestParam Instant start,
                                      @RequestParam Instant end) {
        return telemetry(id, service.logs(id, start, end));
    }

    private <T> ResponseEntity<List<Result<T>>> telemetry(UUID id, List<T> rows) {
        return ResponseEntity.ok().header("X-Telemetry-Status",
                rows.isEmpty() ? "MISSING_TELEMETRY" : "AVAILABLE").body(rows.stream().map(row -> new Result<>(id, row)).toList());
    }
}
