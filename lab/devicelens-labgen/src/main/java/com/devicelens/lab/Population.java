package com.devicelens.lab;

import com.devicelens.core.Imei;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * A synthetic subscriber base: IMSI, MSISDN, ICCID and a device per subscriber, drawn from real TACs
 * of the lab catalog (newer and popular models weighted up), plus planted fraud actors so every rule
 * has something to find. Deterministic for a given seed and size.
 */
public final class Population {

    public static final String HOME = "00101";
    public static final String IOT_PREFIX = "001019";

    /** One TAC with what the generator needs to know about it. */
    public record Tac(String tac, String brand, int year, boolean nr, boolean lte, String type) {
    }

    public final int size;
    public final String[] imsi, msisdn, iccid, imei;
    public final short[] area;
    public final byte[] rat;          // 1 GERAN, 2 UTRAN, 3 EUTRAN, 4 NR (what the device mostly uses)
    public final boolean[] iot;
    public final List<Tac> handsets = new ArrayList<>(), legacy = new ArrayList<>(), modules = new ArrayList<>(), fiveG = new ArrayList<>();
    final Random rnd;
    long serial;

    // planted actors (indexes into the arrays above, or extra identities)
    public final int[] hoppers;           // SIMs that move across several phones in a day
    public final String[] hopperPhones;
    public final String simBoxImei;       // one device rotating many SIMs
    public final int[] simBoxSims;
    public final int[] stolenIot;         // IoT SIMs that will show up in smartphones
    public final String[] clonedImeis;    // the same IMEI on two subscribers

    public Population(int size, long seed, Path catalog) throws Exception {
        this.size = size;
        this.rnd = new Random(seed);
        loadTacs(catalog);
        imsi = new String[size];
        msisdn = new String[size];
        iccid = new String[size];
        imei = new String[size];
        area = new short[size];
        rat = new byte[size];
        iot = new boolean[size];
        int iotCount = Math.max(10, size / 50);
        for (int i = 0; i < size; i++) {
            boolean isIot = i >= size - iotCount;
            iot[i] = isIot;
            imsi[i] = isIot ? IOT_PREFIX + String.format("%09d", i) : HOME + String.format("%010d", i);
            msisdn[i] = isIot ? "" : "9999" + String.format("%08d", 10_000_000 + i);
            iccid[i] = "8999901" + String.format("%012d", i);
            Tac t = isIot ? pick(modules) : rnd.nextInt(100) < 12 ? pick(legacy) : pickWeighted(handsets);
            imei[i] = newImei(t.tac());
            area[i] = (short) (1 + rnd.nextInt(24));
            rat[i] = (byte) (t.nr() && rnd.nextInt(100) < 45 ? 4 : t.lte() ? 3 : rnd.nextBoolean() ? 2 : 1);
        }
        // planted actors
        hoppers = new int[Math.max(3, size / 20_000)];
        hopperPhones = new String[hoppers.length * 4];
        for (int i = 0; i < hoppers.length; i++) {
            hoppers[i] = rnd.nextInt(size - iotCount);
        }
        for (int i = 0; i < hopperPhones.length; i++) {
            hopperPhones[i] = newImei(pickWeighted(handsets).tac());
        }
        simBoxImei = newImei(modules.isEmpty() ? pick(handsets).tac() : pick(modules).tac());
        simBoxSims = new int[Math.min(40, Math.max(8, size / 5000))];
        for (int i = 0; i < simBoxSims.length; i++) {
            simBoxSims[i] = rnd.nextInt(size - iotCount);
        }
        stolenIot = new int[Math.min(20, Math.max(3, iotCount / 50))];
        for (int i = 0; i < stolenIot.length; i++) {
            stolenIot[i] = size - iotCount + rnd.nextInt(iotCount);
        }
        clonedImeis = new String[Math.max(2, size / 25_000)];
        for (int i = 0; i < clonedImeis.length; i++) {
            int victim = rnd.nextInt(size - iotCount);
            clonedImeis[i] = imei[victim];
        }
    }

    public String newImei(String tac) {
        String serialStr = String.format("%06d", (serial++ * 7919 + rnd.nextInt(1000)) % 1_000_000);
        return tac + serialStr;   // 14-digit body; check digit added per interface
    }

    public static String withCheckDigit(String imei14) {
        return imei14 + Imei.luhnDigit(imei14);
    }

    <T> T pick(List<T> l) {
        return l.get(rnd.nextInt(l.size()));
    }

    /** Newer phones are more common: weight by release year. */
    Tac pickWeighted(List<Tac> l) {
        for (int tries = 0; tries < 6; tries++) {
            Tac t = pick(l);
            int age = Math.max(0, 2026 - t.year());
            if (rnd.nextInt(12) >= age) {
                return t;
            }
        }
        return pick(l);
    }

    public Tac upgradeTarget() {
        return fiveG.isEmpty() ? pickWeighted(handsets) : pickWeighted(fiveG);
    }

    public String tacOf(int i) {
        return imei[i].substring(0, 8);
    }

    void loadTacs(Path catalog) throws Exception {
        ObjectMapper json = new ObjectMapper();
        if (catalog != null && Files.isRegularFile(catalog)) {
            try (BufferedReader r = Files.newBufferedReader(catalog)) {
                String line;
                while ((line = r.readLine()) != null) {
                    JsonNode n = json.readTree(line);
                    String tac = n.path("tac").asText();
                    int year = n.path("year").asInt(0);
                    List<String> tags = new ArrayList<>();
                    n.path("tags").forEach(x -> tags.add(x.asText()));
                    boolean nr = tags.contains("5g") || tags.stream().anyMatch(x -> x.startsWith("5g-band:"));
                    boolean lte = nr || tags.contains("lte") || tags.contains("volte") || n.path("bands").path("value").path("lte").size() > 0;
                    String name = n.path("name").asText("").toUpperCase();
                    String brand = n.path("brand").asText("");
                    if (n.has("model") && year >= 2016 && year <= 2026) {
                        Tac t = new Tac(tac, brand, year, nr, lte || year >= 2017, "SMARTPHONE");
                        handsets.add(t);
                        if (nr) {
                            fiveG.add(t);
                        }
                    } else if (name.contains("MODULE") || name.contains("QUECTEL") || name.contains("SIMCOM") || name.contains("TELIT")
                            || brand.equalsIgnoreCase("QUECTEL") || brand.equalsIgnoreCase("SIMCOM")) {
                        modules.add(new Tac(tac, brand, year, false, true, "IOT_MODULE"));
                    } else if (n.path("radio").path("net_2g").path("value").asBoolean(false) && !n.path("radio").has("net_4g") && legacy.size() < 5000) {
                        legacy.add(new Tac(tac, brand, year, false, false, "FEATURE_PHONE"));
                    }
                }
            }
        }
        if (handsets.isEmpty()) {
            // no catalog file: a small fixed set so the generator still runs
            for (String[] t : new String[][]{{"35496511", "Samsung", "2023", "1"}, {"35332012", "Apple", "2022", "1"}, {"86302407", "Xiaomi", "2025", "1"},
                    {"86769604", "Tecno", "2021", "0"}, {"35868711", "Samsung", "2019", "0"}, {"86120806", "Infinix", "2022", "0"}}) {
                Tac x = new Tac(t[0], t[1], Integer.parseInt(t[2]), t[3].equals("1"), true, "SMARTPHONE");
                handsets.add(x);
                if (x.nr()) {
                    fiveG.add(x);
                }
            }
        }
        if (legacy.isEmpty()) {
            legacy.add(new Tac("35693803", "Nokia", 2010, false, false, "FEATURE_PHONE"));
        }
        if (modules.isEmpty()) {
            modules.add(new Tac("86719603", "Quectel", 2020, false, true, "IOT_MODULE"));
        }
    }
}
