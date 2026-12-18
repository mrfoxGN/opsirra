package com.opsirra.integration.api;

import com.opsirra.integration.Observability.Candidate;
import com.opsirra.integration.application.Hub;
import com.opsirra.integration.domain.Source;
import com.opsirra.shared.Identifier;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/data-sources")
public class DataSources {
    private final Hub hub;

    public DataSources(Hub hub) { this.hub = hub; }

    public record Registration(@NotNull @Pattern(regexp = Identifier.VALID) String name,
                               @NotNull Source.Type integrationType,
                               @NotBlank @Size(max = 512) String endpoint,
                               @Pattern(regexp = "[A-Z0-9_]{1,64}") String authenticationReference) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Source add(@Valid @RequestBody Registration request) {
        return hub.add(new Source(request.name(), request.integrationType(),
                request.endpoint(), request.authenticationReference()));
    }

    @GetMapping List<Source> list() { return hub.list(); }

    @GetMapping("/{id}") Source get(@PathVariable UUID id) { return hub.get(id); }

    record ProbeResult(@com.fasterxml.jackson.annotation.JsonUnwrapped Source source, String error) {}

    @PostMapping("/{id}/test-connection")
    ProbeResult test(@PathVariable UUID id) {
        var probe = hub.test(id);
        return new ProbeResult(probe.source(), probe.error() == null ? null : probe.error().name());
    }

    @GetMapping("/{id}/labels")
    List<String> labels(@PathVariable UUID id) { return hub.labels(hub.get(id)); }

    @GetMapping("/{id}/targets")
    List<Candidate> targets(@PathVariable UUID id) { return hub.targets(id); }
}
