package dev.triksik.wristnfc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * TOTP (RFC 6238, HMAC-SHA1, 30 s step, 6 digits) + base32 (RFC 4648).
 * Pure logic, host-tested against the RFC 6238 vectors.
 */
public final class Totp {

    public static final int STEP_SECONDS = 30;

    private Totp() { }

    /** Current 6-digit code for a base32 secret at the given time. */
    public static String code(String base32Secret, long timeMillis) {
        long counter = (timeMillis / 1000L) / STEP_SECONDS;
        return codeForCounter(base32Decode(base32Secret), counter);
    }

    static String codeForCounter(byte[] key, long counter) {
        try {
            byte[] msg = new byte[8];
            for (int i = 7; i >= 0; i--) {
                msg[i] = (byte) (counter & 0xFF);
                counter >>= 8;
            }
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(msg);
            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);
            int otp = binary % 1000000;
            String s = Integer.toString(otp);
            StringBuilder sb = new StringBuilder();
            for (int i = s.length(); i < 6; i++) sb.append('0');
            return sb.append(s).toString();
        } catch (Exception e) {
            throw new IllegalStateException("TOTP failed", e);
        }
    }

    /** Seconds until the code rolls over (1..30). */
    public static int secondsRemaining(long timeMillis) {
        long sec = timeMillis / 1000L;
        return (int) (STEP_SECONDS - (sec % STEP_SECONDS));
    }

    /** otpauth:// URI shared over NFC (SPEC v0.2). */
    public static String otpauthUri(String base32Secret, String label, String issuer) {
        String cleanSecret = normalizeBase32(base32Secret);
        String cleanLabel = label == null || label.trim().length() == 0
                ? "WristNFC" : label.trim();
        String uri = "otpauth://totp/" + NdefCodec.urlEncode(cleanLabel)
                + "?secret=" + cleanSecret;
        if (issuer != null && issuer.trim().length() > 0) {
            uri += "&issuer=" + NdefCodec.urlEncode(issuer.trim());
        }
        return uri;
    }

    public static String normalizeBase32(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\s-]", "").toUpperCase(java.util.Locale.US)
                .replaceAll("=+$", "");
    }

    /** Tolerant base32 decode: case, spaces, dashes, missing padding. */
    public static byte[] base32Decode(String s) {
        String clean = normalizeBase32(s);
        if (clean.length() == 0) {
            throw new IllegalArgumentException("TOTP secret is empty.");
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            int v;
            if (c >= 'A' && c <= 'Z') v = c - 'A';
            else if (c >= '2' && c <= '7') v = c - '2' + 26;
            else throw new IllegalArgumentException(
                    "TOTP secret is not base32 (bad character '" + c + "').");
            buffer = (buffer << 5) | v;
            bits += 5;
            if (bits >= 8) {
                out.write((buffer >> (bits - 8)) & 0xFF);
                bits -= 8;
            }
        }
        if (out.size() == 0) {
            throw new IllegalArgumentException("TOTP secret is too short.");
        }
        return out.toByteArray();
    }
}
