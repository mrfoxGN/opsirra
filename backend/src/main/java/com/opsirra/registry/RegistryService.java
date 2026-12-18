package com.opsirra.registry;

import com.opsirra.integration.Observability;
import com.opsirra.integration.Observability.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class RegistryService {
    private final MappingRepository repository;
    private final Observability hub;

    RegistryService(MappingRepository repository, Observability hub) {
        this.repository = repository;
        this.hub = hub;
    }

    Mapping register(Registry.Registration request) {
        var identity = new Selection(request.name(), request.environment());
        var metrics = request.metricsSelector() == null ? identity : request.metricsSelector();
        var logs = request.logsSelector() == null ? identity : request.logsSelector();
        var verification = hub.inspect(request.metricsId(), metrics, request.logsId(), logs);
        var mapping = new Mapping(UUID.randomUUID(), request.name(), request.environment(),
                request.metricsId(), request.logsId(), metrics, logs, verification);
        repository.insert(mapping);
        return mapping;
    }

    List<Mapping> list() { return repository.list(); }
    public Mapping get(UUID id) { return repository.get(id); }

    List<Sample> metrics(UUID id, String metric, Instant start, Instant end) {
        Mapping mapping = get(id);
        return hub.metrics(mapping.metricsId(), mapping.metricsSelector(), metric, start, end);
    }

    List<Entry> logs(UUID id, Instant start, Instant end) {
        Mapping mapping = get(id);
        return hub.logs(mapping.logsId(), mapping.logsSelector(), start, end);
    }
}
