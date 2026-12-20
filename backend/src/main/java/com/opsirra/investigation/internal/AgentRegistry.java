package com.opsirra.investigation.internal;

import com.opsirra.investigation.InvestigationAgent;
import com.opsirra.investigation.InvestigationAgent.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
final class AgentRegistry {
    record Entry(Metadata metadata, InvestigationAgent agent) {}

    private final List<Entry> entries;

    AgentRegistry(List<InvestigationAgent> agents) {
        var sorted = new TreeMap<String, Entry>();
        for (var agent : agents) {
            var metadata = Objects.requireNonNull(agent.metadata());
            if (sorted.putIfAbsent(metadata.id().value(), new Entry(metadata, agent)) != null)
                throw new IllegalStateException("Duplicate investigation agent ID");
        }
        entries = List.copyOf(sorted.values());
    }

    List<Entry> matching(Role role, Capability capability) {
        return entries.stream().filter(e -> e.metadata().role() == role
                && e.metadata().capabilities().contains(capability)).toList();
    }
}
