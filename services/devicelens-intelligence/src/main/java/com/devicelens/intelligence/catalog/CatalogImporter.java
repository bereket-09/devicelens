package com.devicelens.intelligence.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads catalog files into {@link Device} rows (CATALOG.md §7):
 * <ul>
 *   <li>{@code lab}  — catalog.jsonl from tools/catalog-builder (open data, evidence inferred)</li>
 *   <li>{@code gsma} — the GSMA TAC export itself (CSV / pipe / tab), headers matched by alias like
 *       tools/catalog-builder/gsma_import.py, or that tool's JSONL output; evidence confirmed</li>
 * </ul>
 */
public final class CatalogImporter {

    /** A normalised catalog row. Null means "not known", never "no". */
    public record Device(String tac, String modelId, String brand, String name, String modelCode, String deviceType, String os,
                         Integer releaseYear, Boolean net2g, Boolean net3g, Boolean net4g, Boolean net5g, Boolean volte, Boolean vonr,
                         Boolean vowifi, Boolean esim, Boolean nfc, Boolean dualSim, String wifi, List<String> nrBands,
                         List<Integer> lteBands, List<String> tags, String evidence, String origin, Map<String, Object> sources) {
    }

    public record Result(int read, int skipped, List<String> unmappedColumns) {
    }

    static final Map<String, List<String>> GSMA_FIELDS = new LinkedHashMap<>();

    static {
        GSMA_FIELDS.put("tac", List.of("tac", "type allocation code", "tac code"));
        GSMA_FIELDS.put("marketing_name", List.of("marketing name", "marketingname", "device marketing name"));
        GSMA_FIELDS.put("model_name", List.of("model name", "modelname", "model"));
        GSMA_FIELDS.put("brand", List.of("brand name", "brandname", "brand"));
        GSMA_FIELDS.put("manufacturer", List.of("manufacturer", "manufacturer or applicant", "applicant", "organisation name", "oem"));
        GSMA_FIELDS.put("allocation_date", List.of("allocation date", "allocationdate", "date allocated"));
        GSMA_FIELDS.put("device_type", List.of("device type", "devicetype", "equipment type"));
        GSMA_FIELDS.put("os", List.of("operating system", "os", "operatingsystem"));
        GSMA_FIELDS.put("bands", List.of("bands", "band", "radio bands", "supported bands"));
        GSMA_FIELDS.put("nr_bands", List.of("5g bands", "nr bands", "5gbands"));
        GSMA_FIELDS.put("radio_interface", List.of("radio interface", "radiointerface"));
        GSMA_FIELDS.put("nfc", List.of("nfc"));
        GSMA_FIELDS.put("wlan", List.of("wlan", "wifi", "wi-fi"));
        GSMA_FIELDS.put("removable_euicc", List.of("removable euicc", "removableeuicc"));
        GSMA_FIELDS.put("nonremovable_euicc", List.of("nonremovable euicc", "non-removable euicc", "nonremovableeuicc"));
        GSMA_FIELDS.put("sim_slots", List.of("number of sim", "number of simcards", "simslots", "sim slots"));
        GSMA_FIELDS.put("volte", List.of("volte", "voice over lte"));
        GSMA_FIELDS.put("vowifi", List.of("vowifi", "voice over wifi", "wifi calling"));
    }

    static final Map<String, String> DEVICE_TYPES = Map.ofEntries(
            Map.entry("smartphone", "SMARTPHONE"), Map.entry("mobile phone/feature phone", "FEATURE_PHONE"),
            Map.entry("feature phone", "FEATURE_PHONE"), Map.entry("tablet", "TABLET"), Map.entry("modem", "MODEM"),
            Map.entry("dongle", "MODEM"), Map.entry("router", "ROUTER"), Map.entry("wlan router", "ROUTER"),
            Map.entry("module", "IOT_MODULE"), Map.entry("iot device", "IOT_DEVICE"), Map.entry("m2m", "IOT_MODULE"),
            Map.entry("wearable", "WEARABLE"), Map.entry("connected computer", "LAPTOP"), Map.entry("vehicle", "VEHICLE"));

    private final ObjectMapper json;

    public CatalogImporter(ObjectMapper json) {
        this.json = json;
    }

    public Result read(BufferedReader in, String format, Consumer<Device> sink) throws IOException {
        in.mark(1 << 16);
        int first = in.read();
        in.reset();
        if (first == '{') {
            return readJsonl(in, format, sink);
        }
        if (!"gsma".equals(format)) {
            throw new IllegalArgumentException("lab format must be JSONL from tools/catalog-builder");
        }
        return readGsmaDelimited(in, sink);
    }

    // ------------------------------------------------------------------------------------------ JSONL

    Result readJsonl(BufferedReader in, String format, Consumer<Device> sink) throws IOException {
        int read = 0, skipped = 0;
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode n = json.readTree(line);
            String tac = digits(text(n, "tac"));
            if (tac.length() != 8) {
                skipped++;
                continue;
            }
            read++;
            sink.accept("confirmed".equals(text(n, "evidence")) || "gsma".equals(format) && n.has("marketing_name") ? fromGsmaJson(tac, n) : fromLab(tac, n));
        }
        return new Result(read, skipped, List.of());
    }

    Device fromLab(String tac, JsonNode n) {
        List<String> tags = new ArrayList<>();
        n.path("tags").forEach(t -> tags.add(t.asText()));
        TreeSet<String> nr = new TreeSet<>(CatalogImporter::bandOrder);
        tags.stream().filter(t -> t.startsWith("5g-band:")).forEach(t -> nr.add(t.substring(8)));
        JsonNode bands = n.path("bands").path("value");
        bands.path("nr").forEach(b -> nr.add(b.asText()));
        List<Integer> lte = new ArrayList<>();
        bands.path("lte").forEach(b -> lte.add(b.asInt()));
        JsonNode radio = n.path("radio");
        Boolean g2 = bool(radio.path("net_2g").path("value"));
        Boolean g3 = bool(radio.path("net_3g").path("value"));
        Boolean g4 = tags.contains("lte") || tags.contains("volte") || !lte.isEmpty() ? Boolean.TRUE : bool(radio.path("net_4g").path("value"));
        Boolean g5 = tags.contains("5g") || !nr.isEmpty() ? Boolean.TRUE : bool(radio.path("net_5g").path("value"));
        if (bands.has("gsm") && bands.path("gsm").size() > 0) {
            g2 = true;
        }
        String os = tags.contains("ios") ? "iOS" : tags.contains("android") ? "Android" : null;
        String android = tags.stream().filter(t -> t.matches("android-\\d+")).findFirst().orElse(null);
        if (android != null) {
            os = "Android " + android.substring(8);
        }
        String wifi = tags.contains("wifi-7") ? "Wi-Fi 7" : tags.contains("wifi-6") ? "Wi-Fi 6" : null;
        boolean hasSpecs = n.has("model");
        String type = text(n, "device_type");
        if (type == null && hasSpecs) {
            type = text(n, "model").startsWith("smartphone:") ? "SMARTPHONE" : null;
        }
        Map<String, Object> sources = n.has("sources") ? json.convertValue(n.get("sources"), Map.class) : Map.of();
        String evidence = hasSpecs || !bands.isMissingNode() ? "inferred" : "observed";
        return new Device(tac, text(n, "model"), title(text(n, "brand")), text(n, "name"), text(n, "model_code"), type, os,
                n.path("year").isInt() ? n.path("year").asInt() : null, g2, g3, g4, g5,
                tags.contains("volte") ? Boolean.TRUE : null, tags.contains("vo5g") ? Boolean.TRUE : null, null,
                tags.contains("esim") ? Boolean.TRUE : null, tags.contains("nfc") ? Boolean.TRUE : null,
                tags.contains("dual-sim") ? Boolean.TRUE : null, wifi, new ArrayList<>(nr), lte, tags, evidence, "lab", sources);
    }

    Device fromGsmaJson(String tac, JsonNode n) {
        JsonNode bands = n.path("bands");
        TreeSet<String> nr = new TreeSet<>(CatalogImporter::bandOrder);
        bands.path("nr").forEach(b -> nr.add(b.asText()));
        List<Integer> lte = new ArrayList<>();
        bands.path("lte").forEach(b -> lte.add(b.asInt()));
        String name = text(n, "marketing_name") != null ? text(n, "marketing_name") : text(n, "model_name");
        String date = text(n, "allocation_date");
        Integer year = date != null && date.matches(".*\\b(19|20)\\d{2}\\b.*") ? Integer.valueOf(date.replaceAll(".*\\b((?:19|20)\\d{2})\\b.*", "$1")) : null;
        Integer slots = n.path("sim_slots").isInt() ? n.path("sim_slots").asInt() : null;
        return new Device(tac, null, title(text(n, "brand")), name, text(n, "model_name"), text(n, "device_type"), text(n, "os"), year,
                bool(n.path("net_2g")), bool(n.path("net_3g")), bool(n.path("net_4g")), bool(n.path("net_5g")),
                bool(n.path("volte")), null, bool(n.path("vowifi")), bool(n.path("esim")), bool(n.path("nfc")),
                slots == null ? null : slots > 1, bool(n.path("wlan")) == Boolean.TRUE ? "Wi-Fi" : null,
                new ArrayList<>(nr), lte, List.of(), "confirmed", "gsma", Map.of("tac", "gsma"));
    }

    // -------------------------------------------------------------------------------------- GSMA CSV

    Result readGsmaDelimited(BufferedReader in, Consumer<Device> sink) throws IOException {
        String header = in.readLine();
        if (header == null) {
            return new Result(0, 0, List.of());
        }
        header = header.replace("﻿", "");
        char delim = header.chars().filter(c -> c == '|').count() > 2 ? '|' : header.chars().filter(c -> c == '\t').count() > 2 ? '\t'
                : header.chars().filter(c -> c == ';').count() > header.chars().filter(c -> c == ',').count() ? ';' : ',';
        List<String> cols = split(header, delim);
        Map<String, Integer> idx = new HashMap<>();
        List<String> unmapped = new ArrayList<>();
        for (int i = 0; i < cols.size(); i++) {
            String k = key(cols.get(i));
            String field = null;
            for (var e : GSMA_FIELDS.entrySet()) {
                if (e.getValue().stream().map(CatalogImporter::key).anyMatch(k::equals)) {
                    field = e.getKey();
                    break;
                }
            }
            if (field == null) {
                unmapped.add(cols.get(i));
            } else {
                idx.putIfAbsent(field, i);
            }
        }
        if (!idx.containsKey("tac")) {
            throw new IllegalArgumentException("no TAC column found in header: " + header);
        }
        int read = 0, skipped = 0;
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            List<String> v = split(line, delim);
            Map<String, String> row = new HashMap<>();
            idx.forEach((f, i) -> row.put(f, i < v.size() ? v.get(i).trim() : ""));
            String tac = digits(row.get("tac"));
            if (tac.isEmpty() || tac.length() > 8) {
                skipped++;
                continue;
            }
            tac = "0".repeat(8 - tac.length()) + tac;
            Map<String, List<Object>> bands = parseBands(row.getOrDefault("bands", "") + "," + row.getOrDefault("nr_bands", ""));
            String radio = row.getOrDefault("radio_interface", "").toUpperCase(Locale.ROOT);
            String type = DEVICE_TYPES.getOrDefault(row.getOrDefault("device_type", "").toLowerCase(Locale.ROOT),
                    row.getOrDefault("device_type", "").isEmpty() ? null : row.get("device_type").toUpperCase(Locale.ROOT).replace(' ', '_'));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tac", tac);
            m.put("brand", row.get("brand"));
            m.put("marketing_name", empty(row.get("marketing_name")));
            m.put("model_name", empty(row.get("model_name")));
            m.put("allocation_date", empty(row.get("allocation_date")));
            m.put("device_type", type);
            m.put("os", empty(row.get("os")));
            m.put("net_2g", !bands.get("gsm").isEmpty() || radio.contains("GSM") ? true : null);
            m.put("net_3g", !bands.get("umts").isEmpty() || radio.contains("WCDMA") || radio.contains("UMTS") ? true : null);
            m.put("net_4g", !bands.get("lte").isEmpty() || radio.contains("LTE") ? true : null);
            m.put("net_5g", !bands.get("nr").isEmpty() || radio.contains("NR") || radio.contains("5G") ? true : null);
            m.put("bands", bands);
            m.put("volte", truthy(row.get("volte")));
            m.put("vowifi", truthy(row.get("vowifi")));
            m.put("nfc", truthy(row.get("nfc")));
            m.put("wlan", truthy(row.get("wlan")));
            Boolean re = truthy(row.get("removable_euicc")), ne = truthy(row.get("nonremovable_euicc"));
            m.put("esim", re == null && ne == null ? null : Boolean.TRUE.equals(re) || Boolean.TRUE.equals(ne));
            m.put("sim_slots", row.getOrDefault("sim_slots", "").matches("\\d+") ? Integer.parseInt(row.get("sim_slots")) : null);
            sink.accept(fromGsmaJson(tac, json.valueToTree(m)));
            read++;
        }
        return new Result(read, skipped, unmapped);
    }

    static final Pattern GSM = Pattern.compile("^GSM\\s*(\\d{3,4})$");
    static final Pattern NR = Pattern.compile("^(?:NR|5G)?\\s*N\\s*(\\d{1,3})$");
    static final Pattern NR2 = Pattern.compile("^(?:NR|5G)\\s*(?:BAND\\s*)?(\\d{1,3})$");
    static final Pattern LTE = Pattern.compile("^(?:LTE|E-?UTRA|4G)\\s*(?:FDD|TDD)?\\s*(?:BAND\\s*)?B?(\\d{1,3})$");
    static final Pattern UMTS = Pattern.compile("^(?:WCDMA|UMTS|HSPA|3G)\\s*(?:FDD)?\\s*(?:BAND\\s*)?([IVX]+|\\d{1,2})$");

    /** Parses free-form band strings such as "GSM 900,GSM1800,WCDMA FDD Band I,LTE FDD BAND 3,NR n78". */
    static Map<String, List<Object>> parseBands(String text) {
        Map<String, TreeSet<Object>> out = new LinkedHashMap<>();
        for (String k : List.of("gsm", "umts", "lte", "nr")) {
            out.put(k, new TreeSet<>((a, b) -> k.equals("nr") ? bandOrder((String) a, (String) b) : Integer.compare(toInt(a), toInt(b))));
        }
        for (String raw : text.toUpperCase(Locale.ROOT).split("[,;/]")) {
            String t = raw.trim().replaceAll("\\s+", " ");
            if (t.isEmpty()) {
                continue;
            }
            Matcher m;
            if ((m = GSM.matcher(t)).matches()) {
                out.get("gsm").add(Integer.parseInt(m.group(1)));
            } else if ((m = NR.matcher(t)).matches() || (m = NR2.matcher(t)).matches()) {
                out.get("nr").add("n" + Integer.parseInt(m.group(1)));
            } else if ((m = LTE.matcher(t)).matches()) {
                out.get("lte").add(Integer.parseInt(m.group(1)));
            } else if ((m = UMTS.matcher(t)).matches()) {
                out.get("umts").add(roman(m.group(1)));
            }
        }
        Map<String, List<Object>> res = new LinkedHashMap<>();
        out.forEach((k, v) -> res.put(k, new ArrayList<>(v)));
        return res;
    }

    static int toInt(Object o) {
        return o instanceof Integer i ? i : 0;
    }

    static int roman(String s) {
        if (s.matches("\\d+")) {
            return Integer.parseInt(s);
        }
        Map<Character, Integer> v = Map.of('I', 1, 'V', 5, 'X', 10);
        int total = 0;
        for (int i = 0; i < s.length(); i++) {
            int a = v.get(s.charAt(i));
            int b = i + 1 < s.length() ? v.get(s.charAt(i + 1)) : 0;
            total += a < b ? -a : a;
        }
        return total;
    }

    static int bandOrder(String a, String b) {
        return Integer.compare(Integer.parseInt(a.replaceAll("\\D", "0")), Integer.parseInt(b.replaceAll("\\D", "0")));
    }

    static List<String> split(String line, char d) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (q && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else {
                    q = !q;
                }
            } else if (c == d && !q) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }

    static String key(String h) {
        return h.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    static Boolean truthy(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String s = v.trim().toLowerCase(Locale.ROOT);
        if (List.of("y", "yes", "true", "1", "supported").contains(s)) {
            return true;
        }
        if (List.of("n", "no", "false", "0", "not supported").contains(s)) {
            return false;
        }
        return null;
    }

    static Boolean bool(JsonNode n) {
        return n == null || n.isMissingNode() || n.isNull() ? null : n.asBoolean();
    }

    static String text(JsonNode n, String f) {
        JsonNode v = n.path(f);
        return v.isMissingNode() || v.isNull() || v.asText().isBlank() ? null : v.asText();
    }

    static String empty(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    static String digits(String s) {
        return s == null ? "" : s.replaceAll("\\D", "");
    }

    static String title(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        if (s.length() <= 3) {
            return s.toUpperCase(Locale.ROOT);
        }
        StringBuilder b = new StringBuilder();
        for (String w : s.toLowerCase(Locale.ROOT).split(" ")) {
            if (!w.isEmpty()) {
                b.append(b.isEmpty() ? "" : " ").append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
            }
        }
        return b.toString();
    }
}
