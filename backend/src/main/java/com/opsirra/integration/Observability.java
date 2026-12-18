package com.opsirra.integration;

import com.opsirra.shared.Identifier;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface Observability {
    record Candidate(String job, String instance, String service, String environment, String health) {}
    record Sample(Map<String,String> labels, Instant time, String value, UUID sourceId, Selection selection) {}
    record Entry(Instant time, String message, UUID sourceId, Selection selection) {}
    enum Verification { VERIFIED, UNVERIFIED }

    record Selection(String service, String environment, String serviceLabel, String environmentLabel) {
        public Selection(String service, String environment) {
            this(service, environment, null, null);
        }

        public Selection {
            if (serviceLabel == null) serviceLabel = "service";
            if (environmentLabel == null) environmentLabel = "environment";
            if (service == null || environment == null || !service.matches(Identifier.VALID)
                    || !environment.matches(Identifier.VALID) || serviceLabel.equals(environmentLabel)
                    || !validLabel(serviceLabel) || !validLabel(environmentLabel))
                throw new IllegalArgumentException("Invalid selector");
        }

        private static boolean validLabel(String key) {
            return !key.startsWith("__") && key.matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}");
        }

        public String selector() {
            return serviceLabel + "=\"" + service + "\"," + environmentLabel + "=\"" + environment + "\"";
        }
    }

    enum Signal { UP, HTTP }
    List<Sample> raw(UUID id, Selection selection, Signal signal, int seconds, Instant end);
    void verifyMapping(UUID metrics, UUID logs);
    Verification inspect(UUID metrics, Selection metricSelection, UUID logs, Selection logSelection);
    List<Sample> metrics(UUID id, Selection selection, String metric, Instant start, Instant end);
    List<Entry> logs(UUID id, Selection selection, Instant start, Instant end);
}
