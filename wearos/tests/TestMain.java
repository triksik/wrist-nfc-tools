package dev.triksik.wristnfc;

import java.util.Arrays;
import java.util.List;

/**
 * Host tests for the pure logic (NdefCodec + Type4Tag). No JUnit, no
 * Android: build.sh's sibling command is in README terms —
 *   javac -d /tmp/wrist-tests app/src/main/java/dev/triksik/wristnfc/NdefCodec.java \
 *       app/src/main/java/dev/triksik/wristnfc/Type4Tag.java tests/TestMain.java
 *   java -cp /tmp/wrist-tests dev.triksik.wristnfc.TestMain
 * Exits non-zero if anything fails.
 */
public final class TestMain {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok   " + name);
        } else {
            failed++;
            System.out.println("  FAIL " + name);
        }
    }

    private static void checkBytes(String name, byte[] actual, byte[] expected) {
        boolean ok = Arrays.equals(actual, expected);
        if (!ok) {
            System.out.println("       expected " + NdefCodec.toHex(expected));
            System.out.println("       actual   " + NdefCodec.toHex(actual));
        }
        check(name, ok);
    }

    private static byte[] hex(String s) {
        return NdefCodec.fromHex(s);
    }

    public static void main(String[] args) {
        testUriRecord();
        testTextRecord();
        testDerivedUriKinds();
        testWifiRecord();
        testVcardRecord();
        testCustomAndDecode();
        testSelectAndRead();
        testReadSlicing();
        testLearnSequential();
        testLearnType4Dance();
        testErrors();

        System.out.println();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    // ------------------------------------------------------------------
    // NDEF encoding
    // ------------------------------------------------------------------

    private static void testUriRecord() {
        System.out.println("URI record");
        byte[] msg = NdefCodec.encodeProfile("url", "https://asteroidos.org", "");
        // D1 = MB|ME|SR|TNF1, type len 1, payload len 0x17, 'U', 0x00 prefix
        checkBytes("header+type+prefix",
                Arrays.copyOf(msg, 5), hex("d101175500"));
        check("payload is the full URI",
                new String(msg, 5, msg.length - 5).equals("https://asteroidos.org"));
        check("valid message", NdefCodec.isValidMessage(msg));
        List<String> lines = NdefCodec.decodeToLines(msg);
        check("decodes back", lines.size() == 1
                && lines.get(0).equals("URI: https://asteroidos.org"));
    }

    private static void testTextRecord() {
        System.out.println("Text record");
        byte[] msg = NdefCodec.encodeProfile("text", "Hello", "");
        // D1 01 08 54('T') 02 'e' 'n' "Hello"
        checkBytes("exact bytes", msg, hex("d101085402656e48656c6c6f"));
        check("decodes back", NdefCodec.decodeToLines(msg).get(0).equals("Text: Hello"));
    }

    private static void testDerivedUriKinds() {
        System.out.println("phone/email/sms/geo are URI records");
        check("phone", NdefCodec.decodeToLines(
                NdefCodec.encodeProfile("phone", "+3906123456", ""))
                .get(0).equals("URI: tel:+3906123456"));
        check("email", NdefCodec.decodeToLines(
                NdefCodec.encodeProfile("email", "a@b.example", ""))
                .get(0).equals("URI: mailto:a@b.example"));
        check("sms with body is percent-encoded", NdefCodec.decodeToLines(
                NdefCodec.encodeProfile("sms", "+123", "hi there!"))
                .get(0).equals("URI: sms:+123?body=hi%20there%21"));
        check("geo", NdefCodec.decodeToLines(
                NdefCodec.encodeProfile("geo", "45.4642,9.1900", ""))
                .get(0).equals("URI: geo:45.4642,9.1900"));
    }

    private static void testWifiRecord() {
        System.out.println("Wi-Fi record");
        byte[] msg = NdefCodec.encodeProfile("wifi", "HomeNet", "secret123");
        check("MIME TNF + type", (msg[0] & 0x07) == 2
                && new String(msg, 3, msg[1]).equals("application/vnd.wfa.wsc"));
        String payloadHex = NdefCodec.toHex(
                Arrays.copyOfRange(msg, 3 + msg[1], msg.length));
        // Version TLV, Credential TLV, then SSID/Auth(WPA2)/Enc(AES)/Key
        check("version TLV first", payloadHex.startsWith("104a000110"));
        check("credential TLV", payloadHex.contains("100e"));
        check("SSID TLV", payloadHex.contains("10450007486f6d654e6574"));
        check("auth WPA2-PSK 0x0020", payloadHex.contains("100300020020"));
        check("encryption AES 0x0008", payloadHex.contains("100f00020008"));
        check("network key", payloadHex.contains("10270009736563726574313233"));
        check("decodes SSID", NdefCodec.decodeToLines(msg).get(0).equals("Wi-Fi: HomeNet"));

        byte[] open = NdefCodec.encodeProfile("wifi", "Cafe", "");
        String openHex = NdefCodec.toHex(open);
        check("open auth 0x0001", openHex.contains("100300020001"));
        check("open encryption none", openHex.contains("100f00020001"));
        check("open key empty", openHex.contains("10270000"));
    }

    private static void testVcardRecord() {
        System.out.println("vCard record");
        String card = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Achraf\r\nEND:VCARD";
        byte[] msg = NdefCodec.encodeProfile("vcard", card, "");
        check("MIME TNF + type", (msg[0] & 0x07) == 2
                && new String(msg, 3, msg[1]).equals("text/x-vCard"));
        check("valid", NdefCodec.isValidMessage(msg));
        check("decodes name line",
                NdefCodec.decodeToLines(msg).get(0).contains("VERSION:3.0")
                        || NdefCodec.decodeToLines(msg).get(0).contains("FN:Achraf"));
    }

    private static void testCustomAndDecode() {
        System.out.println("custom passthrough + tolerant decode");
        byte[] raw = NdefCodec.encodeProfile("url", "https://example.org", "");
        byte[] custom = NdefCodec.encodeProfile("custom", NdefCodec.toHex(raw), "");
        checkBytes("custom is verbatim", custom, raw);
        check("hex roundtrip with colons",
                Arrays.equals(NdefCodec.fromHex("04:A3:ff"), hex("04a3ff")));
        check("garbage is not valid", !NdefCodec.isValidMessage(hex("d101ff55")));
        check("decode garbage does not throw",
                NdefCodec.decodeToLines(hex("d101ff55")).size() >= 1);
        boolean threw = false;
        try {
            char[] big = new char[5000];
            Arrays.fill(big, 'x');
            NdefCodec.encodeProfile("text", new String(big), "");
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check("oversize message rejected", threw);
    }

    // ------------------------------------------------------------------
    // Type 4 APDUs
    // ------------------------------------------------------------------

    private static final class Recorder implements Type4Tag.Callback {
        int taps = 0;
        byte[] learned = null;
        public void onTap() { taps++; }
        public void onLearned(byte[] ndefMessage) { learned = ndefMessage; }
    }

    private static byte[] apdu(String hexApdu) {
        return hex(hexApdu);
    }

    private static boolean swIs(byte[] resp, int sw) {
        return resp.length >= 2
                && ((resp[resp.length - 2] & 0xFF) << 8 | (resp[resp.length - 1] & 0xFF)) == sw;
    }

    private static void testSelectAndRead() {
        System.out.println("SELECT AID / CC / NDEF + READ BINARY");
        byte[] msg = NdefCodec.encodeProfile("url", "https://asteroidos.org", "");
        Recorder rec = new Recorder();
        Type4Tag tag = new Type4Tag(msg, rec);

        check("SELECT AID -> 9000",
                swIs(tag.process(apdu("00a4040007d2760000850101")), 0x9000));
        check("tap callback fired", rec.taps == 1);
        check("SELECT CC -> 9000", swIs(tag.process(apdu("00a4000002e103")), 0x9000));
        byte[] cc = tag.process(apdu("00b000000f"));
        checkBytes("CC bytes per SPEC",
                Arrays.copyOf(cc, cc.length - 2),
                hex("000f2000ff00ff0406e1040fff0000"));
        check("SELECT NDEF -> 9000", swIs(tag.process(apdu("00a4000002e104")), 0x9000));
        byte[] file = tag.process(apdu("00b00000ff"));
        check("NLEN matches message", ((file[0] & 0xFF) << 8 | (file[1] & 0xFF)) == msg.length);
        checkBytes("file is NLEN+message",
                Arrays.copyOfRange(file, 2, 2 + msg.length), msg);
        check("read ends 9000", swIs(file, 0x9000));
    }

    private static void testReadSlicing() {
        System.out.println("READ BINARY slicing");
        byte[] msg = NdefCodec.encodeProfile("text", "0123456789abcdef", "");
        Type4Tag tag = new Type4Tag(msg, new Recorder());
        tag.process(apdu("00a4040007d2760000850101"));
        tag.process(apdu("00a4000002e104"));
        // offset 2, Le 4 -> first 4 message bytes
        byte[] slice = tag.process(apdu("00b0000204"));
        checkBytes("offset/len slice",
                Arrays.copyOf(slice, slice.length - 2), Arrays.copyOf(msg, 4));
        // Le beyond end -> short read to end of file, still 9000
        int fileLen = msg.length + 2;
        byte[] tail = tag.process(new byte[] { 0x00, (byte) 0xB0, 0x00,
                (byte) (fileLen - 1), (byte) 0xFF });
        check("short read at EOF", tail.length == 1 + 2 && swIs(tail, 0x9000));
        // offset at/past end -> 6B00
        byte[] oob = tag.process(new byte[] { 0x00, (byte) 0xB0, 0x00,
                (byte) fileLen, (byte) 0xFF });
        check("out of range -> 6B00", swIs(oob, 0x6B00));
    }

    private static void testLearnSequential() {
        System.out.println("UPDATE BINARY learn (single chunk)");
        Recorder rec = new Recorder();
        Type4Tag tag = new Type4Tag(
                NdefCodec.encodeProfile("text", "old", ""), rec);
        tag.process(apdu("00a4040007d2760000850101"));
        tag.process(apdu("00a4000002e104"));
        byte[] learnedMsg = NdefCodec.encodeProfile("url", "https://example.org/learned", "");
        byte[] file = new byte[learnedMsg.length + 2];
        file[0] = (byte) (learnedMsg.length >> 8);
        file[1] = (byte) learnedMsg.length;
        System.arraycopy(learnedMsg, 0, file, 2, learnedMsg.length);
        byte[] upd = new byte[5 + file.length];
        upd[0] = 0x00; upd[1] = (byte) 0xD6; upd[2] = 0; upd[3] = 0;
        upd[4] = (byte) file.length;
        System.arraycopy(file, 0, upd, 5, file.length);
        check("UPDATE -> 9000", swIs(tag.process(upd), 0x9000));
        checkBytes("learned callback got the message", rec.learned, learnedMsg);
        checkBytes("tag now serves learned message", tag.message(), learnedMsg);
    }

    private static void testLearnType4Dance() {
        System.out.println("UPDATE BINARY learn (NLEN=0, message, NLEN)");
        Recorder rec = new Recorder();
        Type4Tag tag = new Type4Tag(
                NdefCodec.encodeProfile("text", "old", ""), rec);
        tag.process(apdu("00a4040007d2760000850101"));
        tag.process(apdu("00a4000002e104"));
        byte[] learnedMsg = NdefCodec.encodeProfile("text", "written by phone", "");
        // 1. zero NLEN
        check("zero NLEN ok", swIs(tag.process(apdu("00d60000020000")), 0x9000));
        check("no learn yet", rec.learned == null);
        // 2. message at offset 2
        byte[] upd = new byte[5 + learnedMsg.length];
        upd[0] = 0x00; upd[1] = (byte) 0xD6; upd[2] = 0; upd[3] = 2;
        upd[4] = (byte) learnedMsg.length;
        System.arraycopy(learnedMsg, 0, upd, 5, learnedMsg.length);
        check("message chunk ok", swIs(tag.process(upd), 0x9000));
        check("still no learn (NLEN is 0)", rec.learned == null);
        // 3. real NLEN
        byte[] nlen = { 0x00, (byte) 0xD6, 0, 0, 2,
                (byte) (learnedMsg.length >> 8), (byte) learnedMsg.length };
        check("final NLEN ok", swIs(tag.process(nlen), 0x9000));
        checkBytes("learned after NLEN lands", rec.learned, learnedMsg);
    }

    private static void testErrors() {
        System.out.println("error status words");
        Type4Tag tag = new Type4Tag(
                NdefCodec.encodeProfile("text", "x", ""), new Recorder());
        check("unknown CLA -> 6E00", swIs(tag.process(apdu("80a40400")), 0x6E00));
        check("unknown INS -> 6D00", swIs(tag.process(apdu("00ff0000")), 0x6D00));
        check("short APDU -> 6700", swIs(tag.process(apdu("00a4")), 0x6700));
        check("truncated SELECT data -> 6700",
                swIs(tag.process(apdu("00a4040007d27600")), 0x6700));
        check("wrong AID -> 6A82",
                swIs(tag.process(apdu("00a4040007d2760000850102")), 0x6A82));
        check("unknown file -> 6A82",
                swIs(tag.process(apdu("00a4000002e105")), 0x6A82));
        check("READ with no file -> 6986",
                swIs(tag.process(apdu("00b00000ff")), 0x6986));
        tag.process(apdu("00a4000002e103"));
        check("UPDATE to CC -> 6986",
                swIs(tag.process(apdu("00d60000020000")), 0x6986));
    }
}
