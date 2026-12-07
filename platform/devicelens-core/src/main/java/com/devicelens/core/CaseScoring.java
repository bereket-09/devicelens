package com.devicelens.core;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * When does a subscriber deserve a fraud analyst's time?
 *
 * <p>One SIM swap is not fraud: people lose phones and replace SIMs every day. A case is worth opening when
 * risk <em>builds up</em> around one SIM or one device within a few days: a SIM swap followed by a new phone,
 * a SIM hopping across handsets, a number change right after a swap. So every event earns points, points are
 * summed over a rolling window per subject, known combinations earn a bonus, and a case opens only when the
 * total reaches the threshold. Very strong signals (a black-listed device, a SIM box) carry enough points on
 * their own.
 *
 * <p>The settings live in the rule set ({@code caseScoring}), are edited in the console's rule engine and
 * reach the intelligence service through {@code dmc.rules}. This class is the single implementation of the
 * maths, used by the case service and by the rule engine's preview.
 */
public final class CaseScoring {

    /** A pattern worth more than the sum of its parts: all {@code types} seen in the window add {@code bonus}. */
    public record Combo(String name, List<String> types, int bonus) {
    }

    /** One scored event. */
    public record Signal(String type, String severity, Instant at, String eventId) {
    }

    /** The outcome for one subject: score, whether it opens a case, and the reasons in plain words. */
    public record Result(int score, boolean opensCase, String severity, String leadType, List<Map<String, Object>> reasons) {
    }

    public record Config(int windowDays, int threshold, int maxPerType, Map<String, Integer> points, List<Combo> combos) {
    }

    public static final Config DEFAULT = new Config(3, 80, 3, defaultPoints(), List.of(
            new Combo("SIM swap, then a different phone", List.of("SIM_SWAP", "DEVICE_CHANGE"), 30),
            new Combo("SIM swap and a number change", List.of("SIM_SWAP", "MSISDN_CHANGE"), 25),
            new Combo("Counterfeit IMEI on a hopping SIM", List.of("INVALID_IMEI", "SIM_HOPPING"), 30),
            new Combo("Stolen IoT SIM moving between phones", List.of("IOT_SIM_IN_HANDSET", "SIM_HOPPING"), 30)));

    private static Map<String, Integer> defaultPoints() {
        Map<String, Integer> p = new LinkedHashMap<>();
        p.put("SIM_SWAP", 40);
        p.put("SIM_HOPPING", 50);
        p.put("IMEI_SHARED", 45);
        p.put("SIM_BOX_SUSPECT", 100);
        p.put("IOT_SIM_IN_HANDSET", 70);
        p.put("BLOCKED_DEVICE", 100);
        p.put("INVALID_IMEI", 30);
        p.put("MSISDN_CHANGE", 20);
        p.put("NUMBER_RECYCLED", 15);
        p.put("DEVICE_CHANGE", 15);
        p.put("NEW_SIM_IN_DEVICE", 10);
        p.put("CUSTOM_RULE", 50);
        return p;
    }

    /**
     * Summary patterns already contain their parts: SIM hopping is several device changes, a SIM box is many
     * SIMs on one IMEI. When the summary is present, its parts do not score again.
     */
    public static final Map<String, Set<String>> SUPERSEDES = Map.of(
            "SIM_HOPPING", Set.of("DEVICE_CHANGE", "NEW_SIM_IN_DEVICE"),
            "SIM_BOX_SUSPECT", Set.of("IMEI_SHARED", "NEW_SIM_IN_DEVICE"),
            "IOT_SIM_IN_HANDSET", Set.of("NEW_SIM_IN_DEVICE"));

    /** Signals keyed by device rather than by SIM. */
    public static final Set<String> DEVICE_KEYED = Set.of("IMEI_SHARED", "SIM_BOX_SUSPECT");

    private CaseScoring() {
    }

    /** Points one event earns before window and caps (CRITICAL events weigh half again as much). */
    public static int points(Config c, String type, String severity) {
        int p = c.points().getOrDefault(type, 0);
        return "CRITICAL".equals(severity) ? (int) Math.round(p * 1.5) : p;
    }

    /**
     * Scores one subject's signals. The window ends at the newest signal (not "now"), so a replay of old
     * events scores exactly as it did live.
     */
    public static Result score(Config c, List<Signal> signals) {
        if (signals.isEmpty()) {
            return new Result(0, false, null, null, List.of());
        }
        Instant end = signals.stream().map(Signal::at).max(Comparator.naturalOrder()).orElseThrow();
        Instant start = end.minusSeconds(c.windowDays() * 86_400L);
        Map<String, List<Signal>> byType = new LinkedHashMap<>();
        signals.stream().filter(s -> !s.at().isBefore(start) && c.points().getOrDefault(s.type(), 0) > 0)
                .sorted(Comparator.comparing(Signal::at))
                .forEach(s -> byType.computeIfAbsent(s.type(), k -> new ArrayList<>()).add(s));
        int score = 0;
        String lead = null;
        int leadPts = -1;
        List<Map<String, Object>> reasons = new ArrayList<>();
        Set<String> superseded = new LinkedHashSet<>();
        SUPERSEDES.forEach((summary, parts) -> {
            if (byType.containsKey(summary)) {
                superseded.addAll(parts);
            }
        });
        for (var e : byType.entrySet()) {
            List<Signal> counted = e.getValue().subList(Math.max(0, e.getValue().size() - c.maxPerType()), e.getValue().size());
            boolean partOfSummary = superseded.contains(e.getKey());
            // the first occurrence counts in full, each repeat adds half: the same behaviour re-reported is not new risk
            int pts = 0;
            for (int i = 0; i < counted.size() && !partOfSummary; i++) {
                int p = points(c, e.getKey(), counted.get(i).severity());
                pts += i == 0 ? p : p / 2;
            }
            score += pts;
            if (pts > leadPts) {
                leadPts = pts;
                lead = e.getKey();
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("type", e.getKey());
            r.put("count", e.getValue().size());
            r.put("points", pts);
            if (partOfSummary) {
                r.put("note", "included in a summary pattern above");
            }
            r.put("last", counted.get(counted.size() - 1).at().toString());
            reasons.add(r);
        }
        Set<String> seen = new LinkedHashSet<>(byType.keySet());
        for (Combo combo : c.combos()) {
            if (!combo.types().isEmpty() && seen.containsAll(combo.types())) {
                score += combo.bonus();
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("combo", combo.name());
                r.put("points", combo.bonus());
                reasons.add(r);
            }
        }
        String severity = score >= c.threshold() * 2 ? "CRITICAL" : score >= Math.round(c.threshold() * 1.25) ? "HIGH" : "MEDIUM";
        return new Result(score, score >= c.threshold(), severity, lead, reasons);
    }

    /** Reads {@code caseScoring} from a rule set; anything missing or invalid falls back to the defaults. */
    @SuppressWarnings("unchecked")
    public static Config fromMap(Map<String, Object> m) {
        if (m == null || m.isEmpty()) {
            return DEFAULT;
        }
        int window = clamp(num(m.get("windowDays"), DEFAULT.windowDays()), 1, 30);
        int threshold = clamp(num(m.get("threshold"), DEFAULT.threshold()), 10, 1000);
        int maxPerType = clamp(num(m.get("maxPerType"), DEFAULT.maxPerType()), 1, 20);
        Map<String, Integer> points = new LinkedHashMap<>(DEFAULT.points());
        if (m.get("points") instanceof Map<?, ?> p) {
            p.forEach((k, v) -> points.put(String.valueOf(k), clamp(num(v, 0), 0, 1000)));
        }
        List<Combo> combos = DEFAULT.combos();
        if (m.get("combos") instanceof List<?> l) {
            combos = new ArrayList<>();
            for (Object o : l) {
                if (o instanceof Map<?, ?> cm && cm.get("types") instanceof List<?> ts) {
                    combos.add(new Combo(String.valueOf(cm.get("name")), ts.stream().map(String::valueOf).toList(), clamp(num(cm.get("bonus"), 0), 0, 1000)));
                }
            }
        }
        return new Config(window, threshold, maxPerType, points, combos);
    }

    public static Map<String, Object> toMap(Config c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("windowDays", c.windowDays());
        m.put("threshold", c.threshold());
        m.put("maxPerType", c.maxPerType());
        m.put("points", c.points());
        m.put("combos", c.combos().stream().map(x -> Map.of("name", x.name(), "types", x.types(), "bonus", x.bonus())).toList());
        return m;
    }

    private static int num(Object o, int dflt) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        try {
            return o == null ? dflt : Integer.parseInt(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return dflt;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
