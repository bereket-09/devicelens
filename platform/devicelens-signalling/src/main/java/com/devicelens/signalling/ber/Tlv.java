package com.devicelens.signalling.ber;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal ASN.1 BER TLV reader/writer for TCAP and MAP. Supports single- and multi-byte tags, short and
 * long definite lengths, and indefinite lengths (terminated by 00 00) on constructed values.
 */
public final class Tlv {

    public static final int UNIVERSAL = 0, APPLICATION = 1, CONTEXT = 2, PRIVATE = 3;

    public final int tagClass;
    public final boolean constructed;
    public final int tagNumber;
    /** First identifier octet (e.g. 0x62 for TCAP Begin) when the tag fits one octet; -1 otherwise. */
    public final int rawTag;
    public final byte[] value;

    private Tlv(int tagClass, boolean constructed, int tagNumber, int rawTag, byte[] value) {
        this.tagClass = tagClass;
        this.constructed = constructed;
        this.tagNumber = tagNumber;
        this.rawTag = rawTag;
        this.value = value;
    }

    public boolean is(int tagClass, int number) {
        return this.tagClass == tagClass && this.tagNumber == number;
    }

    public boolean isContext(int number) {
        return is(CONTEXT, number);
    }

    public List<Tlv> children() {
        return constructed ? parseAll(value) : List.of();
    }

    public Tlv child(int tagClass, int number) {
        for (Tlv t : children()) {
            if (t.is(tagClass, number)) {
                return t;
            }
        }
        return null;
    }

    public long asLong() {
        long v = value.length > 0 && value[0] < 0 ? -1 : 0;
        for (byte b : value) {
            v = (v << 8) | (b & 0xFF);
        }
        return v;
    }

    /** Parses one TLV starting at {@code off}; {@code end[0]} receives the offset after it. */
    /** Nesting deeper than this is rejected: no legitimate MAP/TCAP structure comes close. */
    static final int MAX_DEPTH = 32;

    public static Tlv parse(byte[] buf, int off, int[] end) {
        return parse(buf, off, end, 0);
    }

    static Tlv parse(byte[] buf, int off, int[] end, int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("BER nesting too deep");
        }
        int p = off;
        int first = buf[p++] & 0xFF;
        int cls = first >> 6;
        boolean cons = (first & 0x20) != 0;
        int num = first & 0x1F;
        int raw = first;
        if (num == 0x1F) {
            num = 0;
            int b;
            do {
                b = buf[p++] & 0xFF;
                num = (num << 7) | (b & 0x7F);
            } while ((b & 0x80) != 0);
            raw = -1;
        }
        int lenByte = buf[p++] & 0xFF;
        byte[] val;
        if (lenByte == 0x80) {
            if (!cons) {
                throw new IllegalArgumentException("indefinite length on primitive");
            }
            int start = p;
            int q = p;
            // walk nested TLVs until the end-of-contents octets at depth 0
            while (true) {
                if (buf[q] == 0 && buf[q + 1] == 0) {
                    break;
                }
                int[] e = new int[1];
                parse(buf, q, e, depth + 1);
                q = e[0];
            }
            val = java.util.Arrays.copyOfRange(buf, start, q);
            p = q + 2;
        } else {
            int len;
            if ((lenByte & 0x80) != 0) {
                int n = lenByte & 0x7F;
                len = 0;
                for (int i = 0; i < n; i++) {
                    len = (len << 8) | (buf[p++] & 0xFF);
                }
            } else {
                len = lenByte;
            }
            if (p + len > buf.length) {
                throw new IllegalArgumentException("length " + len + " beyond buffer");
            }
            val = java.util.Arrays.copyOfRange(buf, p, p + len);
            p += len;
        }
        end[0] = p;
        return new Tlv(cls, cons, num, raw, val);
    }

    public static Tlv parse(byte[] buf) {
        return parse(buf, 0, new int[1]);
    }

    public static List<Tlv> parseAll(byte[] buf) {
        List<Tlv> out = new ArrayList<>();
        int[] end = new int[1];
        int p = 0;
        while (p < buf.length) {
            if (p + 1 < buf.length && buf[p] == 0 && buf[p + 1] == 0) {
                break;
            }
            out.add(parse(buf, p, end));
            p = end[0];
        }
        return out;
    }

    // ---------------------------------------------------------------- encoding

    /** Encodes one TLV with a single-octet identifier (tag numbers up to 30). */
    public static byte[] enc(int tagClass, boolean constructed, int number, byte[] value) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(value.length + 4);
        o.write((tagClass << 6) | (constructed ? 0x20 : 0) | number);
        int len = value.length;
        if (len < 0x80) {
            o.write(len);
        } else if (len <= 0xFF) {
            o.write(0x81);
            o.write(len);
        } else {
            o.write(0x82);
            o.write(len >> 8);
            o.write(len & 0xFF);
        }
        o.writeBytes(value);
        return o.toByteArray();
    }

    public static byte[] seq(byte[]... parts) {
        return enc(UNIVERSAL, true, 16, concat(parts));
    }

    public static byte[] octets(byte[] v) {
        return enc(UNIVERSAL, false, 4, v);
    }

    public static byte[] integer(long v) {
        if (v >= -128 && v <= 127) {
            return enc(UNIVERSAL, false, 2, new byte[]{(byte) v});
        }
        if (v >= -32768 && v <= 32767) {
            return enc(UNIVERSAL, false, 2, new byte[]{(byte) (v >> 8), (byte) v});
        }
        return enc(UNIVERSAL, false, 2, new byte[]{(byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v});
    }

    public static byte[] ctx(int number, byte[] v) {
        return enc(CONTEXT, false, number, v);
    }

    public static byte[] ctxCons(int number, byte[]... parts) {
        return enc(CONTEXT, true, number, concat(parts));
    }

    public static byte[] app(int number, boolean constructed, byte[]... parts) {
        return enc(APPLICATION, constructed, number, concat(parts));
    }

    public static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            if (p != null) {
                o.writeBytes(p);
            }
        }
        return o.toByteArray();
    }
}
