package com.opsirra.investigation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.*;

/** A bounded view of committed observations. The durable history remains authoritative. */
public record EvidenceSnapshot(Investigation.Id investigationId, Map<UUID,Evidence> items, Omissions omissions) {
    public static final int MAX_ITEMS = 100;
    public static final int MAX_ITEM_BYTES = 2048;
    public static final int MAX_BYTES = 65536;
    private static final ObjectWriter JSON = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).writer();
    private static final Comparator<Evidence> ORDER = Comparator
            .comparing((Evidence e) -> e.provenance().observedAt())
            .thenComparing(e -> e.provenance().producer().id()).thenComparing(Evidence::id);

    public record Omissions(int oversized, int itemLimit, int byteLimit) {
        public Omissions {
            if (oversized < 0 || itemLimit < 0 || byteLimit < 0)
                throw new IllegalArgumentException("Invalid omission counts");
        }
    }

    public EvidenceSnapshot {
        Objects.requireNonNull(investigationId);
        Objects.requireNonNull(omissions);
        if (items.size() > MAX_ITEMS) throw new IllegalArgumentException("Too many inputs");
        var ordered = new LinkedHashMap<UUID,Evidence>();
        for (var e : items.values().stream().sorted(ORDER).toList()) {
            if (!e.equals(items.get(e.id())) || !investigationId.equals(e.provenance().producer().investigationId())
                    || checkedSize(e) > MAX_ITEM_BYTES || ordered.put(e.id(),e) != null)
                throw new IllegalArgumentException("Invalid evidence input");
        }
        if (bytes(ordered) > MAX_BYTES) throw new IllegalArgumentException("Oversized inputs");
        items = Collections.unmodifiableMap(ordered);
    }

    public boolean truncated() {
        return omissions.oversized() != 0 || omissions.itemLimit() != 0 || omissions.byteLimit() != 0;
    }

    public int serializedBytes() { return bytes(items); }

    /** Pure reduction by observation time and stable identities, independent of completion order. */
    public static EvidenceSnapshot aggregate(Investigation.Id id, List<Investigations.Recorded> history) {
        var attempts = new HashMap<UUID,Investigations.Recorded>();
        var observations = new HashMap<UUID,Evidence>();
        for (var row : history) {
            var attempt = row.attempt();
            if (!id.equals(attempt.investigationId())) throw new IllegalArgumentException("Foreign investigation");
            var previous = attempts.putIfAbsent(attempt.id(),row);
            if (previous != null && !previous.equals(row)) throw new IllegalArgumentException("Conflicting execution");
            if (attempts.size() > 64 || row.evidence().size() > MAX_ITEMS)
                throw new IllegalArgumentException("Invalid execution history size");
            if (previous != null) continue;
            if (row.status() == null || row.failure() == null ||
                    (row.status() == Execution.Status.SUCCESS) != (row.failure() == Execution.Failure.NONE) ||
                    row.failure() == Execution.Failure.OWNER_LOST || row.elapsed().isNegative())
                throw new IllegalArgumentException("Inconsistent execution outcome");
            if (row.status() != Execution.Status.SUCCESS && row.status() != Execution.Status.PARTIAL) {
                if (!row.evidence().isEmpty()) throw new IllegalArgumentException("Unexpected failed output");
                continue;
            }
            for (var e : row.evidence()) {
                if (!attempt.equals(e.provenance().producer())) throw new IllegalArgumentException("Foreign producer");
                var prior = observations.putIfAbsent(e.id(),e);
                if (prior != null && !prior.equals(e)) throw new IllegalArgumentException("Conflicting evidence ID");
            }
        }
        var selected = new LinkedHashMap<UUID,Evidence>();
        int oversized = 0, itemLimit = 0, byteLimit = 0;
        int used = 2; // JSON object braces
        for (var e : observations.values().stream().sorted(ORDER).toList()) {
            int size = checkedSize(e);
            // UUID keys are exactly 36 ASCII bytes plus quotes, colon and optional comma.
            int entry = size + 39 + (selected.isEmpty() ? 0 : 1);
            if (size > MAX_ITEM_BYTES) oversized++;
            else if (selected.size() == MAX_ITEMS) itemLimit++;
            else if (used + entry > MAX_BYTES) byteLimit++;
            else {
                selected.put(e.id(),e);
                used += entry;
            }
        }
        return new EvidenceSnapshot(id,selected,new Omissions(oversized,itemLimit,byteLimit));
    }

    private static int checkedSize(Evidence e) {
        var attempt = e.provenance().producer();
        if (attempt.agent().capabilities().size() > 32 || bytes(attempt) > 4096)
            throw new IllegalArgumentException("Invalid producer metadata");
        if (e.value() instanceof Evidence.Measurement m) {
            var n = m.amount();
            if (n.precision() > 38 || n.scale() < 0 || n.scale() > 12)
                throw new IllegalArgumentException("Invalid observation number");
        }
        return bytes(e);
    }

    private static int bytes(Object value) {
        try {
            return JSON.writeValueAsBytes(value).length;
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Cannot size evidence");
        }
    }
}
