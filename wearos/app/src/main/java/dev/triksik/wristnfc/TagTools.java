package dev.triksik.wristnfc;

import java.util.ArrayList;
import java.util.List;

/**
 * Tag toolbox pure logic (SPEC v0.2): NTAG/Ultralight command bytes,
 * dump formatting, clone page selection, MIFARE Classic default keys,
 * history capping. No Android imports — the activity feeds these bytes
 * to NfcA/MifareClassic transceive and host tests pin the encodings.
 *
 * NTAG memory map (213/215/216 and Ultralight EV1 share the shape):
 * pages 0-3 UID/lock/CC, user pages, then CFG0, CFG1, PWD, PACK as
 * the last four pages. AUTH0 is byte 3 of CFG0 (first protected page,
 * 0xFF = protection off). CFG1 byte 0 holds PROT/AUTHLIM — this app
 * NEVER writes CFG1, so PROT and lock bits cannot be set by accident.
 */
public final class TagTools {

    private TagTools() { }

    // ------------------------------------------------------------------
    // NTAG / Ultralight commands
    // ------------------------------------------------------------------

    /** READ (0x30): returns 16 bytes = pages page..page+3. */
    public static byte[] readCmd(int page) {
        return new byte[] { 0x30, (byte) page };
    }

    /** WRITE (0xA2): one 4-byte page. */
    public static byte[] writeCmd(int page, byte[] fourBytes) {
        if (fourBytes == null || fourBytes.length != 4) {
            throw new IllegalArgumentException("A page write is exactly 4 bytes.");
        }
        return new byte[] { (byte) 0xA2, (byte) page,
                fourBytes[0], fourBytes[1], fourBytes[2], fourBytes[3] };
    }

    /** PWD_AUTH (0x1B) + 4-byte password; tag answers with 2-byte PACK. */
    public static byte[] pwdAuthCmd(byte[] password4) {
        if (password4 == null || password4.length != 4) {
            throw new IllegalArgumentException("NTAG password is exactly 4 bytes.");
        }
        return new byte[] { 0x1B,
                password4[0], password4[1], password4[2], password4[3] };
    }

    /** GET_VERSION (0x60): identifies NTAG213/215/216 storage size. */
    public static byte[] getVersionCmd() {
        return new byte[] { 0x60 };
    }

    /** Total pages from a GET_VERSION reply, or -1 if unknown. */
    public static int pagesFromVersion(byte[] version) {
        if (version == null || version.length < 8) return -1;
        // byte 6 = storage size: 0x0F=NTAG213(45), 0x11=215(135), 0x13=216(231)
        switch (version[6] & 0xFF) {
            case 0x0F: return 45;
            case 0x11: return 135;
            case 0x13: return 231;
            default: return -1;
        }
    }

    public static int cfg0Page(int totalPages) { return totalPages - 4; }
    public static int cfg1Page(int totalPages) { return totalPages - 3; }
    public static int pwdPage(int totalPages)  { return totalPages - 2; }
    public static int packPage(int totalPages) { return totalPages - 1; }

    /**
     * The three page writes that set a password, in safe order: PWD,
     * then PACK, then CFG0 with AUTH0=4 (protect from first user page)
     * preserving CFG0's other bytes as read from the tag. Protection
     * only switches on at the last write, so a tap lost mid-way leaves
     * an unprotected tag, not a locked one. CFG1 is never touched.
     * Returns list of {page, byte0..3} as command-ready writeCmd input
     * pairs encoded as int[]{page} + byte[4] in parallel lists via
     * PageWrite.
     */
    public static final class PageWrite {
        public final int page;
        public final byte[] data;
        PageWrite(int page, byte[] data) { this.page = page; this.data = data; }
        public byte[] command() { return writeCmd(page, data); }
    }

    public static List<PageWrite> setPasswordPlan(int totalPages, byte[] currentCfg0,
                                                  byte[] password4, byte[] pack2) {
        if (password4 == null || password4.length != 4) {
            throw new IllegalArgumentException("NTAG password is exactly 4 bytes.");
        }
        if (pack2 == null || pack2.length != 2) {
            throw new IllegalArgumentException("PACK is exactly 2 bytes.");
        }
        List<PageWrite> plan = new ArrayList<PageWrite>();
        plan.add(new PageWrite(pwdPage(totalPages), password4.clone()));
        plan.add(new PageWrite(packPage(totalPages),
                new byte[] { pack2[0], pack2[1], 0, 0 }));
        byte[] cfg0 = currentCfg0 != null && currentCfg0.length == 4
                ? currentCfg0.clone() : new byte[] { 0, 0, 0, (byte) 0xFF };
        cfg0[3] = 4; // AUTH0: protect from page 4
        plan.add(new PageWrite(cfg0Page(totalPages), cfg0));
        return plan;
    }

    /** Remove protection: CFG0 AUTH0=0xFF, other bytes preserved. */
    public static PageWrite removePasswordPlan(int totalPages, byte[] currentCfg0) {
        byte[] cfg0 = currentCfg0 != null && currentCfg0.length == 4
                ? currentCfg0.clone() : new byte[] { 0, 0, 0, (byte) 0xFF };
        cfg0[3] = (byte) 0xFF;
        return new PageWrite(cfg0Page(totalPages), cfg0);
    }

    /** True if a CFG0 page says password protection is on. */
    public static boolean passwordEnabled(byte[] cfg0) {
        return cfg0 != null && cfg0.length == 4 && (cfg0[3] & 0xFF) != 0xFF;
    }

    /**
     * Parse a user-typed NTAG password: 8 hex chars = raw bytes,
     * otherwise text bytes padded/truncated to 4 with zeros.
     */
    public static byte[] parsePassword4(String input) {
        if (input == null) input = "";
        String trimmed = input.trim();
        if (trimmed.matches("[0-9a-fA-F]{8}")) {
            return NdefCodec.fromHex(trimmed);
        }
        byte[] raw = NdefCodec.utf8(trimmed);
        byte[] out = new byte[4];
        System.arraycopy(raw, 0, out, 0, Math.min(4, raw.length));
        return out;
    }

    /** PACK: 4 hex chars = raw, else 2 text chars zero-padded. */
    public static byte[] parsePack2(String input) {
        if (input == null) input = "";
        String trimmed = input.trim();
        if (trimmed.matches("[0-9a-fA-F]{4}")) {
            return NdefCodec.fromHex(trimmed);
        }
        byte[] raw = NdefCodec.utf8(trimmed);
        byte[] out = new byte[2];
        System.arraycopy(raw, 0, out, 0, Math.min(2, raw.length));
        return out;
    }

    // ------------------------------------------------------------------
    // Dump / clone / erase page selection
    // ------------------------------------------------------------------

    /**
     * Pages a clone/erase may write: user pages only. Skips UID/lock/CC
     * (0-3) and the config tail (CFG0/CFG1/PWD/PACK, last 4 pages) so a
     * clone can never copy another tag's password config or lock bits.
     */
    public static List<Integer> writableUserPages(int totalPages) {
        List<Integer> pages = new ArrayList<Integer>();
        for (int p = 4; p < totalPages - 4; p++) pages.add(p);
        return pages;
    }

    public static boolean isWritableUserPage(int page, int totalPages) {
        return page >= 4 && page < totalPages - 4;
    }

    /** Hex+ASCII dump lines, 4 bytes (one page) per line. */
    public static List<String> dumpLines(byte[] memory, int totalPages) {
        List<String> lines = new ArrayList<String>();
        int pages = Math.min(totalPages, memory.length / 4);
        for (int p = 0; p < pages; p++) {
            StringBuilder sb = new StringBuilder();
            sb.append(pad3(p)).append(' ');
            for (int i = 0; i < 4; i++) {
                int b = memory[p * 4 + i] & 0xFF;
                sb.append(Character.toUpperCase(Character.forDigit(b >> 4, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(b & 0xF, 16)));
                sb.append(' ');
            }
            sb.append(' ');
            for (int i = 0; i < 4; i++) {
                int b = memory[p * 4 + i] & 0xFF;
                sb.append(b >= 32 && b < 127 ? (char) b : '.');
            }
            String note = pageNote(p, totalPages);
            if (note.length() > 0) sb.append("  ").append(note);
            lines.add(sb.toString());
        }
        return lines;
    }

    private static String pageNote(int page, int totalPages) {
        if (page <= 1) return "UID";
        if (page == 2) return "lock";
        if (page == 3) return "CC";
        if (page == cfg0Page(totalPages)) return "CFG0";
        if (page == cfg1Page(totalPages)) return "CFG1";
        if (page == pwdPage(totalPages)) return "PWD";
        if (page == packPage(totalPages)) return "PACK";
        return "";
    }

    private static String pad3(int n) {
        String s = Integer.toString(n);
        while (s.length() < 3) s = " " + s;
        return s;
    }

    // ------------------------------------------------------------------
    // MIFARE Classic
    // ------------------------------------------------------------------

    /** Default-key dictionary from SPEC v0.2, tried in order. */
    public static final String[] MIFARE_DEFAULT_KEYS = {
            "FFFFFFFFFFFF", "A0A1A2A3A4A5", "D3F7D3F7D3F7", "000000000000",
            "B0B1B2B3B4B5", "4D3A99C351DD", "1A982C7E459A", "AABBCCDDEEFF",
            "714C5C886E97", "587EE5F9350F", "A0478CC39091", "533CB6C723F6",
            "8FD0A4F256E9" };

    /** Parse a 6-byte MIFARE key from 12 hex chars. */
    public static byte[] parseMifareKey(String hex) {
        if (hex == null || !hex.trim().matches("[0-9a-fA-F]{12}")) {
            throw new IllegalArgumentException("MIFARE key is 12 hex characters.");
        }
        return NdefCodec.fromHex(hex.trim());
    }

    // ------------------------------------------------------------------
    // Chip identification (Flipper-style tag info card)
    // ------------------------------------------------------------------

    /**
     * Best-guess chip name from ATQA/SAK/UID length/memory size.
     * atqa is the 2-byte ATQA as displayed (e.g. 0x0044), sak the SAK
     * byte, pages = total Type 2 pages if known else 0. A guess, and
     * labelled as one in the UI.
     */
    public static String identifyChip(int atqa, int sak, int uidLength, int pages) {
        if (sak == 0x08) return "MIFARE Classic 1K";
        if (sak == 0x18) return "MIFARE Classic 4K";
        if (sak == 0x09) return "MIFARE Classic Mini";
        if (sak == 0x20) return "MIFARE DESFire / ISO-DEP";
        if (sak == 0x00 && (atqa == 0x0044 || atqa == 0x4400)) {
            if (pages == 45) return "NTAG213";
            if (pages == 135) return "NTAG215";
            if (pages == 231) return "NTAG216";
            if (pages > 0) return "NTAG/Ultralight (" + pages + " pages)";
            return uidLength == 7 ? "NTAG / Ultralight" : "Ultralight";
        }
        if (sak == 0x00) return "Type 2 tag (NTAG/Ultralight family)";
        return "Unknown chip (ATQA " + hex4(atqa) + ", SAK " + hex2(sak) + ")";
    }

    private static String hex2(int v) {
        String s = Integer.toHexString(v & 0xFF).toUpperCase(java.util.Locale.US);
        return s.length() == 1 ? "0" + s : s;
    }

    private static String hex4(int v) {
        String s = Integer.toHexString(v & 0xFFFF).toUpperCase(java.util.Locale.US);
        while (s.length() < 4) s = "0" + s;
        return s;
    }

    /**
     * Extract the NDEF message from a Type 2 memory dump: TLV walk from
     * page 4 (0x03 = NDEF, 0xFE = terminator, 0x00 = null padding).
     * Returns null when there is no NDEF TLV.
     */
    public static byte[] extractNdefFromDump(byte[] memory) {
        if (memory == null || memory.length <= 16) return null;
        int p = 16;
        while (p < memory.length) {
            int type = memory[p++] & 0xFF;
            if (type == 0x00) continue;
            if (type == 0xFE) return null;
            if (p >= memory.length) return null;
            int len = memory[p++] & 0xFF;
            if (len == 0xFF) {
                if (p + 2 > memory.length) return null;
                len = ((memory[p] & 0xFF) << 8) | (memory[p + 1] & 0xFF);
                p += 2;
            }
            if (type == 0x03) {
                if (len == 0 || p + len > memory.length) return null;
                byte[] msg = new byte[len];
                System.arraycopy(memory, p, msg, 0, len);
                return NdefCodec.isValidMessage(msg) ? msg : null;
            }
            p += len;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Detect reader: APDU log formatting
    // ------------------------------------------------------------------

    /** One human line for a command/response APDU pair (Flipper-style). */
    public static String formatApduLog(byte[] command, byte[] response) {
        String what;
        if (command == null || command.length < 2) {
            what = "Malformed APDU";
        } else {
            int ins = command[1] & 0xFF;
            int p1 = command.length > 2 ? command[2] & 0xFF : 0;
            switch (ins) {
                case 0xA4:
                    what = p1 == 0x04 ? "SELECT NDEF AID" : "SELECT file";
                    break;
                case 0xB0: what = "READ BINARY"; break;
                case 0xD6: what = "UPDATE BINARY (writing to watch)"; break;
                default: what = "INS " + hex2(ins); break;
            }
        }
        String sw = response != null && response.length >= 2
                ? hex2(response[response.length - 2]) + hex2(response[response.length - 1])
                : "????";
        return what + " -> " + sw + "  [" + NdefCodec.toHex(command) + "]";
    }

    // ------------------------------------------------------------------
    // MIFARE key lists (paste / saved)
    // ------------------------------------------------------------------

    /** Parse pasted keys: one 12-hex key per line/token, junk ignored. */
    public static List<String> parseKeyList(String text) {
        List<String> keys = new ArrayList<String>();
        if (text == null) return keys;
        for (String token : text.split("[^0-9a-fA-F]+")) {
            if (token.length() == 12) {
                String key = token.toUpperCase(java.util.Locale.US);
                if (!keys.contains(key)) keys.add(key);
            }
        }
        return keys;
    }

    // ------------------------------------------------------------------
    // Saved-tag serialization (one line per tag, unit-separator fields)
    // ------------------------------------------------------------------

    public static final String[] SAVED_FIELDS = {
            "id", "name", "type", "uid", "atqa", "sak", "pages",
            "ndefHex", "dumpHex", "favorite" };

    public static String encodeSavedTag(String[] fields) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < SAVED_FIELDS.length; i++) {
            if (i > 0) sb.append('\u001F');
            String value = fields != null && i < fields.length && fields[i] != null
                    ? fields[i] : "";
            for (int j = 0; j < value.length(); j++) {
                char c = value.charAt(j);
                if (c == '\\') sb.append("\\\\");
                else if (c == '\u001F') sb.append("\\u001F");
                else if (c == '\n') sb.append("\\n");
                else sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String[] decodeSavedTag(String line) {
        String[] out = new String[SAVED_FIELDS.length];
        String[] parts = line == null ? new String[0] : line.split("\u001F", -1);
        for (int i = 0; i < out.length; i++) {
            String value = i < parts.length ? parts[i] : "";
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < value.length(); j++) {
                char c = value.charAt(j);
                if (c == '\\' && j + 1 < value.length()) {
                    char next = value.charAt(j + 1);
                    if (next == '\\') { sb.append('\\'); j++; continue; }
                    if (next == 'n') { sb.append('\n'); j++; continue; }
                    if (next == 'u' && value.startsWith("\\u001F", j)) {
                        sb.append('\u001F'); j += 5; continue;
                    }
                }
                sb.append(c);
            }
            out[i] = sb.toString();
        }
        return out;
    }

    // ------------------------------------------------------------------
    // History
    // ------------------------------------------------------------------

    public static final int HISTORY_CAP = 100;

    /** Append newest-first, capped; returns a new list. */
    public static List<String> historyAdd(List<String> history, String entry) {
        List<String> out = new ArrayList<String>();
        out.add(entry);
        if (history != null) out.addAll(history);
        while (out.size() > HISTORY_CAP) out.remove(out.size() - 1);
        return out;
    }
}
