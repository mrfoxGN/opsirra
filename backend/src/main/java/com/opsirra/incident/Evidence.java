package com.opsirra.incident;

import java.time.Instant;
import java.util.UUID;

public record Evidence(UUID providerId, Instant start, Instant end, int windowSeconds,
                       long requestCount, long errorCount, Double errorRate,
                       double openingThreshold, double recoveryThreshold,
                       int targets, int available) {}
