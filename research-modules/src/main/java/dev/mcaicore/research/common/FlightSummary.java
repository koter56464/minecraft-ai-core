package dev.mcaicore.research.common;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable compact payload ready for future FlightJournal v2 DecisionTrace ingestion.
 * Enforces BehaviorFlight's <= 120 character bound on every string field; uses zero logging frameworks.
 */
public record FlightSummary(
        String domain,
        String algorithm,
        String verdict,
        long controlEpoch,
        long snapshotRevision,
        String detail,
        Map<String, Object> fields) {

    public static final int MAX_STRING_LEN = 120;

    public FlightSummary {
        domain = clamp(Objects.requireNonNull(domain, "domain"));
        algorithm = clamp(Objects.requireNonNull(algorithm, "algorithm"));
        verdict = clamp(Objects.requireNonNull(verdict, "verdict"));
        detail = clamp(detail == null ? "NONE" : detail);
        Map<String, Object> copy = new LinkedHashMap<>();
        if (fields != null) {
            for (var e : fields.entrySet()) {
                String k = clamp(e.getKey());
                Object v = e.getValue();
                if (v instanceof String s) v = clamp(s);
                else if (v != null && !(v instanceof Number || v instanceof Boolean || v instanceof Enum<?>)) {
                    v = clamp(v.toString());
                }
                copy.put(k, v);
            }
        }
        fields = Collections.unmodifiableMap(copy);
    }

    public static String clamp(String value) {
        if (value == null || value.isEmpty()) return "NONE";
        return value.length() <= MAX_STRING_LEN ? value : value.substring(0, MAX_STRING_LEN);
    }
}
