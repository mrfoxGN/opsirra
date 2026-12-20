package com.opsirra.ai.internal;

import com.opsirra.ai.Agent;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

final class SocketProbe {
    public static void main(String[] args) throws Exception {
        var s = new AiConfiguration.Settings(true, "ollama", "qwen2.5:0.5b",
                "http://127.0.0.1:11434", 1000, 30000, 4096, 2048, 1, 0, "unix");
        String path = System.getenv("PROBE_SOCKET");
        try (var service = path == null ? new AiConfiguration().execution(s)
                : new Execution(s, new LocalChat(s, Path.of(path)))) {
            var probe = new FoundationProbe(service);
            for (String expected : args) {
                var r = expected.equals("TIMEOUT") ? probe.execute(new Agent.Context(
                        UUID.randomUUID(), null, null, Instant.now().plusMillis(500), Set.of("demo")),
                        new FoundationProbe.Sample("Synthetic delay")) : probe.run();
                System.out.printf("%s in %d ms%n", r.status(), r.elapsedMillis());
                if (!r.status().name().equals(expected) ||
                        (r.value() != null && (r.value().signalType() != FoundationProbe.Kind.HEALTHY ||
                        !r.value().evidenceIds().equals(List.of("demo")) ||
                        !s.model().equals(r.model()))) ||
                        (r.value() != null) != expected.equals("SUCCESS") ||
                        (expected.equals("TIMEOUT") && r.elapsedMillis() > 1000))
                    throw new AssertionError(expected + " got " + r.status());
                if (System.in.read() < 0) throw new IllegalStateException();
            }
        }
    }
}
