package com.devicelens.core;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * IMEI normalisation (REVIEW.md finding 1).
 *
 * <p>The device key is always the 14-digit IMEI body (TAC 8 + serial 6). A 15th digit is either a
 * Luhn check digit or, in MAP, a spare digit sent as 0; a 16-digit value is an IMEISV (body + 2-digit
 * software version). The Luhn check is applied only when the source guarantees a check digit.
 */
public final class Imei {

    private static final Pattern DIGITS = Pattern.compile("\\d+");

    /** Result of parsing one received IMEI value. */
    public record Parsed(String body, String tac, String serial, Character checkDigit, String softwareVersion,
                         boolean valid, String invalidReason) {

        public Optional<String> sv() {
            return Optional.ofNullable(softwareVersion);
        }
    }

    private Imei() {
    }

    /**
     * Parses an IMEI as received.
     *
     * @param raw               digits as received (14, 15 or 16 digits; separators are ignored)
     * @param checkDigitPresent true only when the source guarantees the 15th digit is a Luhn digit
     */
    public static Parsed parse(String raw, boolean checkDigitPresent) {
        String digits = raw == null ? "" : raw.replaceAll("[\\s\\-]", "");
        if (!DIGITS.matcher(digits).matches()) {
            return invalid(digits, "not digits");
        }
        String body;
        Character check = null;
        String sv = null;
        switch (digits.length()) {
            case 14 -> body = digits;
            case 15 -> {
                body = digits.substring(0, 14);
                check = digits.charAt(14);
            }
            case 16 -> {
                body = digits.substring(0, 14);
                sv = digits.substring(14);
            }
            default -> {
                return invalid(digits, "length " + digits.length());
            }
        }
        String tac = body.substring(0, 8);
        if (isTestPattern(body)) {
            return new Parsed(body, tac, body.substring(8), check, sv, false, "test or placeholder pattern");
        }
        if (checkDigitPresent && check != null && check != luhnDigit(body)) {
            return new Parsed(body, tac, body.substring(8), check, sv, false, "check digit mismatch");
        }
        return new Parsed(body, tac, body.substring(8), check, sv, true, null);
    }

    /** Luhn check digit for a 14-digit body (3GPP TS 23.003 Annex B). */
    public static char luhnDigit(String body14) {
        int sum = 0;
        for (int i = 0; i < 14; i++) {
            int d = body14.charAt(i) - '0';
            if (i % 2 == 1) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
        }
        return (char) ('0' + (10 - sum % 10) % 10);
    }

    /** All zeros, one repeated digit, or a sequential run: values seen on counterfeit or test devices. */
    public static boolean isTestPattern(String body14) {
        if (body14.chars().distinct().count() == 1) {
            return true;
        }
        return "12345678901234".equals(body14) || body14.startsWith("00000000");
    }

    private static Parsed invalid(String digits, String why) {
        String tac = digits.length() >= 8 ? digits.substring(0, 8) : digits;
        return new Parsed(digits, tac, "", null, null, false, why);
    }
}
