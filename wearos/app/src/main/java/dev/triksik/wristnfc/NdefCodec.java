package dev.triksik.wristnfc;

import java.io.ByteArrayOutputStream;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure NDEF logic: profile -> NDEF message bytes, and NDEF message ->
 * human-readable lines. No Android imports on purpose, so this file is
 * host-tested in tests/ with a plain javac/java run. Encodings follow
 * ../SPEC.md exactly; the AsteroidOS side encodes the same profiles the
 * same way.
 */
public final class NdefCodec {

    /** Type 4 file is declared 0x0FFF, so NLEN + message must fit in it. */
    public static final int MAX_MESSAGE = 4093;

    private NdefCodec() { }

    // ------------------------------------------------------------------
    // Encoding
    // ------------------------------------------------------------------

    /**
     * Encode one profile as a complete NDEF message (single record,
     * except "custom" which is a stored raw message verbatim).
     * Throws IllegalArgumentException on unknown kind, bad hex, or a
     * message over the Type 4 cap — callers show that plainly.
     */
    public static byte[] encodeProfile(String kind, String value, String extra) {
        if (kind == null) kind = "";
        if (value == null) value = "";
        if (extra == null) extra = "";
        byte[] msg;
        if ("url".equals(kind)) {
            msg = uriRecord(value);
        } else if ("text".equals(kind)) {
            msg = textRecord(value);
        } else if ("phone".equals(kind)) {
            msg = uriRecord("tel:" + value.trim());
        } else if ("email".equals(kind)) {
            msg = uriRecord("mailto:" + value.trim());
        } else if ("sms".equals(kind)) {
            String uri = "sms:" + value.trim();
            if (extra.length() > 0) uri += "?body=" + urlEncode(extra);
            msg = uriRecord(uri);
        } else if ("geo".equals(kind)) {
            msg = uriRecord("geo:" + value.trim());
        } else if ("vcard".equals(kind)) {
            msg = record(0x02, "text/x-vCard", utf8(value));
        } else if ("wifi".equals(kind)) {
            msg = record(0x02, "application/vnd.wfa.wsc", wifiPayload(value, extra));
        } else if ("custom".equals(kind)) {
            msg = fromHex(value);
        } else if ("secret".equals(kind)) {
            // value = plaintext, extra = password (never leaves the watch;
            // only the WNFC1 ciphertext is in the record).
            msg = record(0x02, SecretCrypto.MIME,
                    SecretCrypto.encrypt(extra, value));
        } else if ("bt".equals(kind)) {
            msg = record(0x02, "application/vnd.bluetooth.ep.oob",
                    bluetoothPayload(value));
        } else if ("crypto".equals(kind)) {
            String prefix = extra == null || extra.trim().length() == 0
                    ? "bitcoin" : extra.trim().toLowerCase(java.util.Locale.US);
            if (!prefix.equals("bitcoin") && !prefix.equals("ethereum")
                    && !prefix.equals("litecoin") && !prefix.equals("dogecoin")) {
                throw new IllegalArgumentException(
                        "Crypto prefix must be bitcoin, ethereum, litecoin or dogecoin.");
            }
            msg = uriRecord(prefix + ":" + value.trim());
        } else if ("totp".equals(kind)) {
            // value = base32 secret, extra = issuer/label ("Issuer" or
            // "Issuer:Label" — label defaults to the issuer).
            String issuer = extra == null ? "" : extra.trim();
            String label = issuer;
            int colon = issuer.indexOf(':');
            if (colon >= 0) {
                label = issuer.substring(colon + 1).trim();
                issuer = issuer.substring(0, colon).trim();
            }
            msg = uriRecord(Totp.otpauthUri(value, label, issuer));
        } else if ("fortune".equals(kind)) {
            // A fresh random line per encode = per tap (the HCE service
            // re-encodes at SELECT time).
            msg = textRecord(FunTools.pickFortune(value, new java.security.SecureRandom()));
        } else if ("counter".equals(kind)) {
            msg = textRecord(FunTools.counterText(value, FunTools.parseCount(extra)));
        } else {
            throw new IllegalArgumentException("Unknown profile kind: " + kind);
        }
        if (msg.length > MAX_MESSAGE) {
            throw new IllegalArgumentException(
                    "NDEF message is " + msg.length + " bytes; the watch tag "
                    + "holds at most " + MAX_MESSAGE + ".");
        }
        return msg;
    }

    /** Well-known URI record, prefix byte 0x00 + full URI (per SPEC). */
    static byte[] uriRecord(String uri) {
        byte[] body = utf8(uri);
        byte[] payload = new byte[body.length + 1];
        payload[0] = 0x00;
        System.arraycopy(body, 0, payload, 1, body.length);
        return record(0x01, "U", payload);
    }

    /** Well-known Text record, UTF-8, language "en" (per SPEC). */
    static byte[] textRecord(String text) {
        byte[] body = utf8(text);
        byte[] payload = new byte[body.length + 3];
        payload[0] = 0x02;              // UTF-8, language length 2
        payload[1] = 'e';
        payload[2] = 'n';
        System.arraycopy(body, 0, payload, 3, body.length);
        return record(0x01, "T", payload);
    }

    /**
     * Bluetooth OOB pairing payload (SPEC v0.2): length(2 LE, incl.
     * itself = 8) | type 0x01 (device address) | MAC reversed.
     */
    static byte[] bluetoothPayload(String mac) {
        String clean = mac == null ? "" : mac.replaceAll("[^0-9a-fA-F]", "");
        if (clean.length() != 12) {
            throw new IllegalArgumentException(
                    "Bluetooth address must look like AA:BB:CC:DD:EE:FF.");
        }
        byte[] addr = fromHex(clean);
        byte[] payload = new byte[9];
        payload[0] = 8;                 // length LE, including length field
        payload[1] = 0;
        payload[2] = 0x01;              // EIR type: device address
        for (int i = 0; i < 6; i++) payload[3 + i] = addr[5 - i];
        return payload;
    }

    /**
     * If the message holds a Wrist NFC secret record, return its WNFC1
     * payload; else null. Used by the decrypt prompt on learn/read.
     */
    public static byte[] secretPayloadOf(byte[] msg) {
        if (msg == null) return null;
        int[] pos = { 0 };
        try {
            while (pos[0] < msg.length) {
                Record r = parseOne(msg, pos);
                if (r.tnf == 0x02 && SecretCrypto.MIME.equalsIgnoreCase(r.type)
                        && SecretCrypto.isSecretPayload(r.payload)) {
                    return r.payload;
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    /**
     * Wi-Fi Simple Config payload (per SPEC): a Version TLV, then a
     * Credential TLV holding SSID, AuthType, EncryptionType, NetworkKey.
     * Empty password = open network.
     */
    static byte[] wifiPayload(String ssid, String password) {
        boolean open = password == null || password.length() == 0;
        ByteArrayOutputStream cred = new ByteArrayOutputStream();
        tlv(cred, 0x1045, utf8(ssid == null ? "" : ssid));
        tlv(cred, 0x1003, new byte[] { 0x00, (byte) (open ? 0x01 : 0x20) }); // Open / WPA2-PSK
        tlv(cred, 0x100F, new byte[] { 0x00, (byte) (open ? 0x01 : 0x08) }); // None / AES
        tlv(cred, 0x1027, utf8(open ? "" : password));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        tlv(out, 0x104A, new byte[] { 0x10 });           // WSC version 1.0
        tlv(out, 0x100E, cred.toByteArray());             // Credential
        return out.toByteArray();
    }

    private static void tlv(ByteArrayOutputStream out, int type, byte[] value) {
        out.write((type >> 8) & 0xFF);
        out.write(type & 0xFF);
        out.write((value.length >> 8) & 0xFF);
        out.write(value.length & 0xFF);
        out.write(value, 0, value.length);
    }

    /** One NDEF record, MB+ME set, short-record form when it fits. */
    static byte[] record(int tnf, String type, byte[] payload) {
        byte[] typeBytes = utf8(type);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean shortRecord = payload.length < 256;
        int header = 0x80 | 0x40 | tnf;                  // MB | ME | TNF
        if (shortRecord) header |= 0x10;                  // SR
        out.write(header);
        out.write(typeBytes.length);
        if (shortRecord) {
            out.write(payload.length);
        } else {
            out.write((payload.length >> 24) & 0xFF);
            out.write((payload.length >> 16) & 0xFF);
            out.write((payload.length >> 8) & 0xFF);
            out.write(payload.length & 0xFF);
        }
        out.write(typeBytes, 0, typeBytes.length);
        out.write(payload, 0, payload.length);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------
    // Decoding (for display; tolerant, never throws on odd input)
    // ------------------------------------------------------------------

    /** True if the bytes parse as a complete NDEF message. */
    public static boolean isValidMessage(byte[] msg) {
        if (msg == null || msg.length == 0) return false;
        try {
            int[] pos = { 0 };
            int records = 0;
            while (pos[0] < msg.length) {
                parseOne(msg, pos);
                records++;
                if (records > 64) return false;
            }
            return pos[0] == msg.length && records > 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** One readable line per record, e.g. "URI: https://asteroidos.org". */
    public static List<String> decodeToLines(byte[] msg) {
        List<String> lines = new ArrayList<String>();
        if (msg == null || msg.length == 0) {
            lines.add("(empty NDEF message)");
            return lines;
        }
        int[] pos = { 0 };
        try {
            while (pos[0] < msg.length) {
                Record r = parseOne(msg, pos);
                lines.add(describe(r));
            }
        } catch (RuntimeException e) {
            lines.add("(could not parse NDEF: " + e.getMessage() + ")");
            lines.add("Raw: " + previewHex(msg));
        }
        return lines;
    }

    private static final class Record {
        int tnf;
        String type;
        byte[] payload;
    }

    private static Record parseOne(byte[] msg, int[] pos) {
        int p = pos[0];
        if (p + 3 > msg.length) throw new IllegalArgumentException("truncated header");
        int header = msg[p++] & 0xFF;
        boolean shortRecord = (header & 0x10) != 0;
        boolean idPresent = (header & 0x08) != 0;
        Record r = new Record();
        r.tnf = header & 0x07;
        int typeLen = msg[p++] & 0xFF;
        long payloadLen;
        if (shortRecord) {
            payloadLen = msg[p++] & 0xFF;
        } else {
            if (p + 4 > msg.length) throw new IllegalArgumentException("truncated length");
            payloadLen = ((long) (msg[p] & 0xFF) << 24) | ((msg[p + 1] & 0xFF) << 16)
                    | ((msg[p + 2] & 0xFF) << 8) | (msg[p + 3] & 0xFF);
            p += 4;
        }
        int idLen = 0;
        if (idPresent) {
            if (p >= msg.length) throw new IllegalArgumentException("truncated id");
            idLen = msg[p++] & 0xFF;
        }
        if (payloadLen > msg.length || p + typeLen + idLen + payloadLen > msg.length) {
            throw new IllegalArgumentException("record overruns message");
        }
        r.type = new String(msg, p, typeLen, charset());
        p += typeLen + idLen;
        r.payload = new byte[(int) payloadLen];
        System.arraycopy(msg, p, r.payload, 0, (int) payloadLen);
        p += (int) payloadLen;
        pos[0] = p;
        return r;
    }

    private static String describe(Record r) {
        if (r.tnf == 0x01 && "U".equals(r.type) && r.payload.length > 0) {
            return "URI: " + uriPrefix(r.payload[0] & 0xFF)
                    + new String(r.payload, 1, r.payload.length - 1, charset());
        }
        if (r.tnf == 0x01 && "T".equals(r.type) && r.payload.length > 0) {
            int langLen = r.payload[0] & 0x3F;
            int off = 1 + langLen;
            if (off > r.payload.length) off = r.payload.length;
            return "Text: " + new String(r.payload, off, r.payload.length - off, charset());
        }
        if (r.tnf == 0x02 && "text/x-vCard".equalsIgnoreCase(r.type)) {
            return "vCard: " + firstLine(new String(r.payload, charset()));
        }
        if (r.tnf == 0x02 && SecretCrypto.MIME.equalsIgnoreCase(r.type)) {
            return "Encrypted secret (password needed to read)";
        }
        if (r.tnf == 0x02
                && "application/vnd.bluetooth.ep.oob".equalsIgnoreCase(r.type)
                && r.payload.length >= 9) {
            byte[] mac = new byte[6];
            for (int i = 0; i < 6; i++) mac[i] = r.payload[8 - i];
            return "Bluetooth: " + toColonHex(mac);
        }
        if (r.tnf == 0x02 && "application/vnd.wfa.wsc".equalsIgnoreCase(r.type)) {
            String ssid = wifiSsid(r.payload);
            return "Wi-Fi: " + (ssid == null ? "(unparsed)" : ssid);
        }
        String tnfName = r.tnf == 0 ? "Empty" : r.tnf == 1 ? "Well-known"
                : r.tnf == 2 ? "MIME" : r.tnf == 3 ? "Absolute URI"
                : r.tnf == 4 ? "External" : "TNF " + r.tnf;
        return tnfName + " " + r.type + " (" + r.payload.length + " bytes): "
                + previewHex(r.payload);
    }

    /** Common URI prefix codes (NFC Forum RTD-URI); unknown = empty. */
    private static String uriPrefix(int code) {
        switch (code) {
            case 0x00: return "";
            case 0x01: return "http://www.";
            case 0x02: return "https://www.";
            case 0x03: return "http://";
            case 0x04: return "https://";
            case 0x05: return "tel:";
            case 0x06: return "mailto:";
            case 0x07: return "ftp://anonymous:anonymous@";
            case 0x08: return "ftp://ftp.";
            case 0x09: return "ftps://";
            case 0x0A: return "sftp://";
            case 0x0B: return "smb://";
            case 0x0C: return "nfs://";
            case 0x0D: return "ftp://";
            case 0x0E: return "dav://";
            case 0x0F: return "news:";
            case 0x10: return "telnet://";
            case 0x11: return "imap:";
            case 0x12: return "rtsp://";
            case 0x13: return "urn:";
            case 0x14: return "pop:";
            case 0x15: return "sip:";
            case 0x16: return "sips:";
            case 0x17: return "tftp:";
            case 0x18: return "btspp://";
            case 0x19: return "btl2cap://";
            case 0x1A: return "btgoep://";
            case 0x1B: return "tcpobex://";
            case 0x1C: return "irdaobex://";
            case 0x1D: return "file://";
            case 0x1E: return "urn:epc:id:";
            case 0x1F: return "urn:epc:tag:";
            case 0x20: return "urn:epc:pat:";
            case 0x21: return "urn:epc:raw:";
            case 0x22: return "urn:epc:";
            case 0x23: return "urn:nfc:";
            default: return "";
        }
    }

    /** Pull the SSID out of a WSC payload, wherever the Credential sits. */
    private static String wifiSsid(byte[] payload) {
        int p = 0;
        while (p + 4 <= payload.length) {
            int type = ((payload[p] & 0xFF) << 8) | (payload[p + 1] & 0xFF);
            int len = ((payload[p + 2] & 0xFF) << 8) | (payload[p + 3] & 0xFF);
            if (p + 4 + len > payload.length) return null;
            if (type == 0x1045) {
                return new String(payload, p + 4, len, charset());
            }
            if (type == 0x100E) {
                // Recurse into the Credential value.
                byte[] inner = new byte[len];
                System.arraycopy(payload, p + 4, inner, 0, len);
                String ssid = wifiSsid(inner);
                if (ssid != null) return ssid;
            }
            p += 4 + len;
        }
        return null;
    }

    private static String firstLine(String s) {
        String[] parts = s.split("\\r?\\n");
        for (String part : parts) {
            if (part.trim().length() > 0 && !part.startsWith("BEGIN")) return part.trim();
        }
        return "(contact)";
    }

    // ------------------------------------------------------------------
    // Hex + small helpers
    // ------------------------------------------------------------------

    public static String toHex(byte[] bytes) {
        if (bytes == null) return "";
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /** UID-style hex: "04:A3:..." uppercase, colon separated. */
    public static String toColonHex(byte[] bytes) {
        if (bytes == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0) sb.append(':');
            sb.append(Character.toUpperCase(Character.forDigit((bytes[i] >> 4) & 0xF, 16)));
            sb.append(Character.toUpperCase(Character.forDigit(bytes[i] & 0xF, 16)));
        }
        return sb.toString();
    }

    /** Tolerant hex parse: spaces, colons and 0x prefixes are ignored. */
    public static byte[] fromHex(String hex) {
        if (hex == null) throw new IllegalArgumentException("No hex data");
        String clean = hex.replaceAll("[^0-9a-fA-F]", "");
        if (clean.length() == 0 || (clean.length() % 2) != 0) {
            throw new IllegalArgumentException("Not valid hex data");
        }
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String previewHex(byte[] bytes) {
        int n = Math.min(bytes.length, 24);
        byte[] head = new byte[n];
        System.arraycopy(bytes, 0, head, 0, n);
        return toHex(head) + (bytes.length > n ? "…" : "");
    }

    /** Minimal percent-encoding for the sms ?body= value. */
    static String urlEncode(String s) {
        StringBuilder sb = new StringBuilder();
        for (byte b : utf8(s)) {
            int c = b & 0xFF;
            boolean safe = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~';
            if (safe) {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(Character.toUpperCase(Character.forDigit((c >> 4) & 0xF, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
            }
        }
        return sb.toString();
    }

    private static java.nio.charset.Charset charset() {
        return java.nio.charset.Charset.forName("UTF-8");
    }

    static byte[] utf8(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e); // UTF-8 always exists
        }
    }
}
