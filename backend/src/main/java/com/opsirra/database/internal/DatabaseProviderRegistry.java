package com.opsirra.database.internal;

import com.opsirra.database.ProviderId;
import com.opsirra.database.DatabaseDiagnostics.Descriptor;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
final class DatabaseProviderRegistry {
    private final Map<ProviderId, DiagnosticsPort> adapters;

    DatabaseProviderRegistry(List<DiagnosticsPort> providers) {
        var index = new LinkedHashMap<ProviderId, DiagnosticsPort>();
        for (var provider : providers)
            if (index.putIfAbsent(provider.descriptor().id(), provider) != null)
                throw new IllegalStateException("Duplicate database provider");
        adapters = Map.copyOf(index);
    }

    List<Descriptor> descriptors() {
        return adapters.values().stream().map(DiagnosticsPort::descriptor)
                .sorted(Comparator.comparing(d -> d.id().value())).toList();
    }

    DiagnosticsPort find(ProviderId provider) { return adapters.get(provider); }
}
