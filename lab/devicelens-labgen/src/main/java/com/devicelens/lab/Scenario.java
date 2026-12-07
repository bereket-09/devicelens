package com.devicelens.lab;

import java.util.Random;

/**
 * Turns "one more operation" into a concrete signalling act on the population. The mix models a live
 * network: mostly attaches/location updates and data sessions, some SMS routing and equipment checks,
 * and a configurable trickle of lifecycle changes and fraud from the planted actors.
 */
public final class Scenario {

    /** What happened, in signalling terms; emitters render it per feed. */
    public enum Kind { ATTACH_4G, ATTACH_2G3G, DATA_SESSION, SMS_ROUTING, CHECK_IMEI, PROVISIONING }

    /** One operation. {@code msisdn} empty when the act carries no number. */
    public record Op(Kind kind, String imsi, String msisdn, String imei14, String sv, int rat, int area, boolean roaming, String provisioning,
                     String iccid, String label) {
    }

    /** Mix in percent of operations (the rest are attaches). Lifecycle/fraud rates are per million operations. */
    public record Mix(int dataSessionPct, int smsPct, int checkImeiPct, int attach2g3gPct, int deviceChangePerM, int simSwapPerM, int recyclePerM,
                      int fraudPerM, int roamingPct) {
        public static Mix defaults() {
            return new Mix(25, 10, 5, 15, 2000, 300, 50, 400, 3);
        }
    }

    private final Population p;
    private final Mix mix;
    private final Random rnd;
    private int recycleNext;

    public Scenario(Population p, Mix mix, long seed) {
        this.p = p;
        this.mix = mix;
        this.rnd = new Random(seed);
        this.recycleNext = p.size;
    }

    /** Software version is a property of the device: stable per IMEI (changes only with a real update). */
    static String sv(String imei14) {
        return imei14 == null ? "01" : String.format("%02d", 1 + (imei14.hashCode() & 0x7fffffff) % 40);
    }

    public Op next() {
        int roll = rnd.nextInt(1_000_000);
        int lifecycle = mix.deviceChangePerM() + mix.simSwapPerM() + mix.recyclePerM() + mix.fraudPerM();
        if (roll < lifecycle) {
            if (roll < mix.deviceChangePerM()) {
                return deviceChange();
            }
            roll -= mix.deviceChangePerM();
            if (roll < mix.simSwapPerM()) {
                return simSwap();
            }
            roll -= mix.simSwapPerM();
            if (roll < mix.recyclePerM()) {
                return recycle();
            }
            return fraud();
        }
        int i = rnd.nextInt(p.size);
        boolean roaming = rnd.nextInt(100) < mix.roamingPct();
        int pct = rnd.nextInt(100);
        String imei = p.imei[i];
        if (pct < mix.dataSessionPct()) {
            return new Op(Kind.DATA_SESSION, p.imsi[i], p.msisdn[i], imei, sv(imei), p.rat[i], p.area[i], roaming, null, null, "data");
        }
        pct -= mix.dataSessionPct();
        if (pct < mix.smsPct() && !p.msisdn[i].isEmpty()) {
            return new Op(Kind.SMS_ROUTING, p.imsi[i], p.msisdn[i], null, null, 0, p.area[i], roaming, null, null, "sms");
        }
        pct -= mix.smsPct();
        if (pct < mix.checkImeiPct()) {
            return new Op(Kind.CHECK_IMEI, p.imsi[i], "", imei, null, p.rat[i] >= 3 ? 3 : 1, p.area[i], roaming, null, null, "check-imei");
        }
        pct -= mix.checkImeiPct();
        Kind k = p.rat[i] <= 2 || pct < mix.attach2g3gPct() ? Kind.ATTACH_2G3G : Kind.ATTACH_4G;
        return new Op(k, p.imsi[i], p.msisdn[i], imei, sv(imei), k == Kind.ATTACH_2G3G ? Math.min(p.rat[i], 2) : Math.max(p.rat[i], 3), p.area[i], roaming,
                null, null, "attach");
    }

    Op deviceChange() {
        int i = rnd.nextInt(p.size);
        Population.Tac t = rnd.nextInt(100) < 70 ? p.upgradeTarget() : p.pickWeighted(p.handsets);
        p.imei[i] = p.newImei(t.tac());
        p.rat[i] = (byte) (t.nr() ? 4 : 3);
        return new Op(Kind.ATTACH_4G, p.imsi[i], p.msisdn[i], p.imei[i], sv(p.imei[i]), p.rat[i], p.area[i], false, null, null, "device-change");
    }

    /** The number moves to a new SIM (new IMSI): provisioning says so, then the new SIM attaches. */
    Op simSwap() {
        int i = rnd.nextInt(p.size);
        if (p.msisdn[i].isEmpty()) {
            return next();
        }
        String newImsi = Population.HOME + "9" + String.format("%09d", rnd.nextInt(1_000_000_000));
        p.imsi[i] = newImsi;
        p.iccid[i] = "8925109" + String.format("%012d", rnd.nextInt(1_000_000_000));
        return new Op(Kind.PROVISIONING, newImsi, p.msisdn[i], null, null, 0, p.area[i], false, "SIM_REPLACED", p.iccid[i], "sim-swap");
    }

    /** An idle number is re-issued to a new customer on a fresh SIM. */
    Op recycle() {
        int i = rnd.nextInt(p.size);
        if (p.msisdn[i].isEmpty()) {
            return next();
        }
        String imsi = Population.HOME + "8" + String.format("%09d", recycleNext++);
        p.imsi[i] = imsi;
        p.imei[i] = p.newImei(p.pickWeighted(p.handsets).tac());
        return new Op(Kind.PROVISIONING, imsi, p.msisdn[i], null, null, 0, p.area[i], false, "NUMBER_ASSIGNED", null, "recycle");
    }

    Op fraud() {
        return switch (rnd.nextInt(4)) {
            case 0 -> {   // SIM hopping: a hopper SIM shows up in one of the hopper phones
                int s = p.hoppers[rnd.nextInt(p.hoppers.length)];
                String hop = p.hopperPhones[rnd.nextInt(p.hopperPhones.length)];
                yield new Op(Kind.ATTACH_4G, p.imsi[s], p.msisdn[s], hop, sv(hop), 3, p.area[s], false, null, null, "sim-hopping");
            }
            case 1 -> {   // SIM box: many SIMs through one device, 2G
                int s = p.simBoxSims[rnd.nextInt(p.simBoxSims.length)];
                yield new Op(Kind.ATTACH_2G3G, p.imsi[s], p.msisdn[s], p.simBoxImei, sv(p.simBoxImei), 1, 7, false, null, null, "sim-box");
            }
            case 2 -> {   // stolen IoT SIM in a smartphone
                int s = p.stolenIot[rnd.nextInt(p.stolenIot.length)];
                String phone = p.newImei(p.pickWeighted(p.handsets).tac());
                yield new Op(Kind.ATTACH_4G, p.imsi[s], "", phone, sv(phone), 3, p.area[s], false, null, null, "iot-theft");
            }
            default -> {  // cloned IMEI on a second subscriber
                int s = rnd.nextInt(p.size);
                String clone = p.clonedImeis[rnd.nextInt(p.clonedImeis.length)];
                yield new Op(Kind.ATTACH_4G, p.imsi[s], p.msisdn[s], clone, sv(clone), 3, p.area[s], false, null, null,
                        "cloned-imei");
            }
        };
    }
}
