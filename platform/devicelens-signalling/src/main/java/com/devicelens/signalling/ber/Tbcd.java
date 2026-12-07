package com.devicelens.signalling.ber;

/** TBCD digit strings (3GPP TS 29.002): IMSI, IMEI, and the digits of ISDN-AddressString. */
public final class Tbcd {

    private Tbcd() {
    }

    /** Decodes TBCD octets; filler nibble 0xF ends the string. */
    public static String decode(byte[] b, int from) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (int i = from; i < b.length; i++) {
            int lo = b[i] & 0x0F;
            int hi = (b[i] >> 4) & 0x0F;
            if (lo == 0x0F) {
                break;
            }
            sb.append(digit(lo));
            if (hi == 0x0F) {
                break;
            }
            sb.append(digit(hi));
        }
        return sb.toString();
    }

    public static String decode(byte[] b) {
        return decode(b, 0);
    }

    /** ISDN-AddressString: first octet is extension/nature-of-address/numbering-plan, then TBCD digits. */
    public static String decodeAddress(byte[] b) {
        return b.length == 0 ? "" : decode(b, 1);
    }

    public static byte[] encode(String digits) {
        int n = (digits.length() + 1) / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            int lo = val(digits.charAt(2 * i));
            int hi = 2 * i + 1 < digits.length() ? val(digits.charAt(2 * i + 1)) : 0x0F;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /** International E.164, ISDN numbering plan (0x91) followed by TBCD digits. */
    public static byte[] encodeAddress(String digits) {
        byte[] d = encode(digits);
        byte[] out = new byte[d.length + 1];
        out[0] = (byte) 0x91;
        System.arraycopy(d, 0, out, 1, d.length);
        return out;
    }

    private static char digit(int n) {
        return switch (n) {
            case 0xA -> '*';
            case 0xB -> '#';
            case 0xC -> 'a';
            case 0xD -> 'b';
            case 0xE -> 'c';
            default -> (char) ('0' + n);
        };
    }

    private static int val(char c) {
        return switch (c) {
            case '*' -> 0xA;
            case '#' -> 0xB;
            default -> c - '0';
        };
    }
}
