package com.opsirra.integration.ports;

import com.opsirra.integration.Observability.*;
import com.opsirra.integration.domain.Source;
import java.time.Instant;
import java.util.List;

public interface LogsPort {
    List<String> labels(Source source);
    boolean matchesStream(Source source, Selection selection, Instant start, Instant end);
    List<Entry> search(Source source, Selection selection, Instant start, Instant end);
}
