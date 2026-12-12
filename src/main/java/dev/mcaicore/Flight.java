package dev.mcaicore;

/** Passive tap shared with the client diagnostics. No return value can grant control. */
public final class Flight {
    private Flight() {}

    public interface Sink {
        long record(String kind, String source, long parent, Object[] fields);
        void fault();
    }

    private static volatile Sink sink;
    public static void attach(Sink observer) { sink = observer; }
    public static boolean enabled() { return sink != null; }

    /** Fields are alternating literal keys and immutable diagnostic values. */
    public static long event(String kind, String source, Object... fields) {
        return linked(kind, source, 0, fields);
    }

    public static long linked(String kind, String source, long parent, Object... fields) {
        Sink current = sink;
        if (current != null) {
            try {
                return current.record(kind, source, parent, fields);
            } catch (RuntimeException ignored) {
                try { current.fault(); } catch (RuntimeException unavailable) { /* detached diagnostics */ }
            }
        }
        return 0;
    }

    public static long plan(String rule, Object... fields) {
        return event("DecisionPlanned", rule, fields);
    }

    public static long attempt(String site, Object... fields) {
        if (!enabled()) return 0;
        long decision = plan(site, fields);
        return linked("ActionAttempt", site, decision, "authorization",
                site.equals("MeleeExecutor.attack") ? "VALIDATED" : "UNAVAILABLE");
    }

    public static void returned(String site, long attempt) {
        if (attempt != 0) linked("ActionEnded", site, attempt, "result", "RETURNED", "effect", "UNKNOWN");
    }

    /** Accept only internally generated codes. External reason strings are never logged. */
    public static String code(String value) {
        if (value == null || value.isEmpty() || value.length() > 64) return "UNAVAILABLE";
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!(c >= 'A' && c <= 'Z') && c != '_' && !(c >= '0' && c <= '9')) return "UNAVAILABLE";
        }
        return value;
    }
}
