package com.opsirra.integration.ports;

import com.opsirra.integration.Observability.*;
import com.opsirra.integration.domain.Source;
import java.time.Instant;
import java.util.List;

public interface MetricsPort {
    List<Sample> raw(Source source, Selection selection, Signal signal, int seconds, Instant end);
    List<String> labels(Source source);
    List<Candidate> targets(Source source);
    boolean matchesTarget(Source source, Selection selection);
    List<Sample> query(Source source, Selection selection, String metric, Instant start, Instant end);
}
