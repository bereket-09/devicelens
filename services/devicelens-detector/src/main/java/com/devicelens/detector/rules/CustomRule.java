package com.devicelens.detector.rules;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.devicelens.proto.v1.Severity;

import java.util.Map;
import java.util.Set;

/**
 * An operator-defined rule (RULES.md §5): a condition over the facts of one subscriber step, evaluated
 * after the built-in rules, raising a CUSTOM_RULE event at most once per subject and day.
 *
 * <p>Conditions are data, not code: {@code {"all":[…]}}, {@code {"any":[…]}}, {@code {"not":{…}}} or a
 * leaf {@code {"field":"brand","op":"in","value":["Tecno","itel"]}}. Fields: imsi, msisdn, imei, tac,
 * brand, model, deviceType, releaseYear, nr, lte, rat, roaming, iot, area, cell, visitedPlmn, apn,
 * source, events (built-in event types raised in this step), deviceChanges12m, hour. Operators: eq, ne,
 * in, notIn, prefix, gt, gte, lt, lte, contains, exists.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class CustomRule {

    public String id;
    public String name;
    public int version = 1;
    public RuleSet.Mode mode = RuleSet.Mode.ALERT;
    public Severity severity = Severity.MEDIUM;
    /** EVENT: evaluate only when a built-in event was raised in this step; CHANGE: when the triplet/state changed; ANY: every observation. */
    public String trigger = "CHANGE";
    public Map<String, Object> when = Map.of();

    public static final Set<String> FIELDS = com.devicelens.core.Conditions.FIELDS;
    public static final Set<String> OPS = com.devicelens.core.Conditions.OPS;

    public static int validate(Object node, int depth) {
        return com.devicelens.core.Conditions.validate(node, depth);
    }

    public static boolean eval(Object node, Map<String, Object> facts) {
        return com.devicelens.core.Conditions.eval(node, facts);
    }
}
