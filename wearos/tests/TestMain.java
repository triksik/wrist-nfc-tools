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
        testSecretVector();
        testSecretRoundtrip();
        testPin();
        testBluetoothRecord();
        testCryptoTotpFortuneCounter();
        testTotpRfc();
        testNtagCommands();
        testCloneSkipAndDump();
        testPasswordGenerator();
        testHistoryCap();
        testChipId();
        testApduLogAndExtract();
        testSavedTagSerialization();
        testKeyListParse();

        System.out.println();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    // ------------------------------------------------------------------
    // v0.2
    // ------------------------------------------------------------------

    private static void testChipId() {
        System.out.println("chip identification");
        check("NTAG215 by pages",
                TagTools.identifyChip(0x0044, 0x00, 7, 135).equals("NTAG215"));
        check("NTAG213 by pages",
                TagTools.identifyChip(0x0044, 0x00, 7, 45).equals("NTAG213"));
        check("Classic 1K by SAK",
                TagTools.identifyChip(0x0004, 0x08, 4, 0).equals("MIFARE Classic 1K"));
        check("Classic 4K by SAK",
                TagTools.identifyChip(0x0002, 0x18, 4, 0).equals("MIFARE Classic 4K"));
        check("unknown labelled",
                TagTools.identifyChip(0x1234, 0x77, 4, 0).startsWith("Unknown chip"));
    }

    private static void testApduLogAndExtract() {
        System.out.println("apdu log + dump NDEF extract");
        String line = TagTools.formatApduLog(
                hex("00a4040007d2760000850101"), hex("9000"));
        check("SELECT AID line", line.startsWith("SELECT NDEF AID -> 9000"));
        check("READ line", TagTools.formatApduLog(hex("00b00000ff"), hex("6b00"))
                .startsWith("READ BINARY -> 6B00"));
        check("UPDATE line", TagTools.formatApduLog(hex("00d60000020000"), hex("9000"))
                .contains("writing to watch"));
        byte[] ndef = NdefCodec.encodeProfile("text", "hi", "");
        byte[] memory = new byte[45 * 4];
        memory[16] = 0x03;
        memory[17] = (byte) ndef.length;
        System.arraycopy(ndef, 0, memory, 18, ndef.length);
        memory[18 + ndef.length] = (byte) 0xFE;
        checkBytes("extract NDEF from dump",
                TagTools.extractNdefFromDump(memory), ndef);
        check("no NDEF -> null",
                TagTools.extractNdefFromDump(new byte[45 * 4]) == null);
    }

    private static void testSavedTagSerialization() {
        System.out.println("saved tag serialization");
        String[] fields = { "t1", "My\\tag\nname", "NTAG215", "04:A3:B2:C1",
                "0044", "00", "135", "d101", "aabb", "1" };
        String[] back = TagTools.decodeSavedTag(TagTools.encodeSavedTag(fields));
        boolean same = true;
        for (int i = 0; i < fields.length; i++) same &= fields[i].equals(back[i]);
        check("roundtrip incl escapes", same);
        check("short line pads", TagTools.decodeSavedTag("t2").length == 10);
    }

    private static void testKeyListParse() {
        System.out.println("mifare key list parse");
        java.util.List<String> keys = TagTools.parseKeyList(
                "a0a1a2a3a4a5\nFFFFFFFFFFFF, junk 123\nA0A1A2A3A4A5");
        check("parsed + deduped + upper", keys.size() == 2
                && keys.get(0).equals("A0A1A2A3A4A5")
                && keys.get(1).equals("FFFFFFFFFFFF"));
    }

    private static void testSecretVector() {
        System.out.println("secret pinned vector (SPEC v0.2)");
        byte[] salt = new byte[16];
        byte[] nonce = new byte[12];
        for (int i = 0; i < 16; i++) salt[i] = (byte) i;
        for (int i = 0; i < 12; i++) nonce[i] = (byte) i;
        byte[] payload = SecretCrypto.encryptWith("hunter2", "meet at the dock", salt, nonce);
        checkBytes("WNFC1 payload matches Node reference", payload, hex(
                "574e464331000102030405060708090a0b0c0d0e0f000102030405060708090a0b"
                + "cc8bf3571f6c5b61d5631473abb525cd09cc3a36f03f6587bbeb8f393943cf09"));
        check("vector decrypts",
                "meet at the dock".equals(SecretCrypto.decrypt("hunter2", payload)));
    }

    private static void testSecretRoundtrip() {
        System.out.println("secret roundtrip");
        byte[] msg = NdefCodec.encodeProfile("secret", "wifi code is 1234", "correct horse");
        check("secret record MIME", NdefCodec.decodeToLines(msg).get(0)
                .startsWith("Encrypted secret"));
        byte[] payload = NdefCodec.secretPayloadOf(msg);
        check("payload extractable", payload != null
                && SecretCrypto.isSecretPayload(payload));
        check("roundtrip", "wifi code is 1234"
                .equals(SecretCrypto.decrypt("correct horse", payload)));
        boolean wrongThrew = false;
        try {
            SecretCrypto.decrypt("wrong", payload);
        } catch (IllegalArgumentException e) {
            wrongThrew = e.getMessage().contains("Wrong password");
        }
        check("wrong password reported plainly", wrongThrew);
        check("plaintext not in record",
                !NdefCodec.toHex(msg).contains(NdefCodec.toHex(
                        "wifi code".getBytes(java.nio.charset.Charset.forName("UTF-8")))));
        boolean noPwThrew = false;
        try {
            NdefCodec.encodeProfile("secret", "x", "");
        } catch (IllegalArgumentException e) {
            noPwThrew = true;
        }
        check("secret without password refused", noPwThrew);
    }

    private static void testPin() {
        System.out.println("app PIN");
        String[] saltHash = SecretCrypto.pinHashNew("1234");
        check("pin verifies", SecretCrypto.pinVerify("1234", saltHash[0], saltHash[1]));
        check("wrong pin rejected", !SecretCrypto.pinVerify("9999", saltHash[0], saltHash[1]));
        check("pin format", SecretCrypto.isValidPin("1234")
                && SecretCrypto.isValidPin("12345678")
                && !SecretCrypto.isValidPin("123")
                && !SecretCrypto.isValidPin("123456789")
                && !SecretCrypto.isValidPin("12a4"));
    }

    private static void testBluetoothRecord() {
        System.out.println("bluetooth record");
        byte[] msg = NdefCodec.encodeProfile("bt", "AA:BB:CC:DD:EE:FF", "");
        // payload: 08 00 | 01 | MAC reversed FF EE DD CC BB AA
        check("bt payload bytes", NdefCodec.toHex(msg).endsWith("080001ffeeddccbbaa"));
        check("bt decodes", NdefCodec.decodeToLines(msg).get(0)
                .equals("Bluetooth: AA:BB:CC:DD:EE:FF"));
        boolean badThrew = false;
        try {
            NdefCodec.encodeProfile("bt", "not-a-mac", "");
        } catch (IllegalArgumentException e) {
            badThrew = true;
        }
        check("bad MAC refused", badThrew);
    }

    private static void testCryptoTotpFortuneCounter() {
        System.out.println("crypto/fortune/counter kinds");
        check("crypto default bitcoin", NdefCodec.decodeToLines(
                NdefCodec.encodeProfile("crypto", "bc1qxyz", "")).get(0)
                .equals("URI: bitcoin:bc1qxyz"));
        check("crypto ethereum", NdefCodec.decodeToLines(
                NdefCodec.encodeProfile("crypto", "0xabc", "ethereum")).get(0)
                .equals("URI: ethereum:0xabc"));
        boolean badPrefix = false;
        try {
            NdefCodec.encodeProfile("crypto", "x", "doge2");
        } catch (IllegalArgumentException e) {
            badPrefix = true;
        }
        check("bad crypto prefix refused", badPrefix);
        check("totp otpauth uri", NdefCodec.decodeToLines(NdefCodec.encodeProfile(
                "totp", "JBSWY3DPEHPK3PXP", "Example:alice")).get(0)
                .equals("URI: otpauth://totp/alice?secret=JBSWY3DPEHPK3PXP&issuer=Example"));
        java.util.Random seeded = new java.util.Random(42);
        String fortune = FunTools.pickFortune("one\ntwo\nthree", seeded);
        check("fortune picks a line",
                fortune.equals("one") || fortune.equals("two") || fortune.equals("three"));
        check("fortune record is text", NdefCodec.decodeToLines(
                NdefCodec.encodeProfile("fortune", "only line", "")).get(0)
                .equals("Text: only line"));
        check("counter text", NdefCodec.decodeToLines(
                NdefCodec.encodeProfile("counter", "Taps", "7")).get(0)
                .equals("Text: Taps: 7"));
        check("counter parse garbage", FunTools.parseCount("junk") == 0);
    }

    private static void testTotpRfc() {
        System.out.println("totp RFC 6238");
        // RFC 6238 SHA1 secret "12345678901234567890" ASCII, base32:
        String secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
        // T=59s -> 94287082 (8-digit) -> 287082 (6-digit)
        check("RFC vector T=59", Totp.code(secret, 59000L).equals("287082"));
        // T=1111111109 -> 07081804 -> 081804
        check("RFC vector T=1111111109",
                Totp.code(secret, 1111111109000L).equals("081804"));
        check("countdown", Totp.secondsRemaining(59000L) == 1
                && Totp.secondsRemaining(60000L) == 30);
        check("base32 tolerant", Arrays.equals(
                Totp.base32Decode("jbsw y3dp-ehpk3pxp"),
                Totp.base32Decode("JBSWY3DPEHPK3PXP")));
    }

    private static void testNtagCommands() {
        System.out.println("ntag commands");
        checkBytes("READ cmd", TagTools.readCmd(4), hex("3004"));
        checkBytes("WRITE cmd", TagTools.writeCmd(4, hex("0300fe00")),
                hex("a2040300fe00"));
        checkBytes("PWD_AUTH cmd", TagTools.pwdAuthCmd(hex("11223344")),
                hex("1b11223344"));
        check("pages from version NTAG215",
                TagTools.pagesFromVersion(hex("0004040201001103")) == 135);
        // NTAG213: 45 pages -> CFG0=41, PWD=43, PACK=44
        java.util.List<TagTools.PageWrite> plan = TagTools.setPasswordPlan(
                45, hex("000000ff"), hex("11223344"), hex("aabb"));
        check("set-password plan size", plan.size() == 3);
        checkBytes("plan PWD write", plan.get(0).command(), hex("a22b11223344"));
        checkBytes("plan PACK write", plan.get(1).command(), hex("a22caabb0000"));
        checkBytes("plan CFG0 AUTH0=4 last", plan.get(2).command(), hex("a22900000004"));
        check("password enabled detect",
                TagTools.passwordEnabled(hex("00000004"))
                && !TagTools.passwordEnabled(hex("000000ff")));
        checkBytes("remove password AUTH0=FF",
                TagTools.removePasswordPlan(45, hex("00000004")).command(),
                hex("a229000000ff"));
        checkBytes("parse password hex", TagTools.parsePassword4("11223344"),
                hex("11223344"));
        checkBytes("parse password text padded", TagTools.parsePassword4("ab"),
                new byte[] { 'a', 'b', 0, 0 });
    }

    private static void testCloneSkipAndDump() {
        System.out.println("clone page-skip + dump format");
        java.util.List<Integer> pages = TagTools.writableUserPages(45);
        check("clone skips 0-3 and config tail",
                pages.get(0) == 4 && pages.get(pages.size() - 1) == 40
                && pages.size() == 37);
        check("config pages not writable",
                !TagTools.isWritableUserPage(41, 45)
                && !TagTools.isWritableUserPage(3, 45)
                && TagTools.isWritableUserPage(40, 45));
        byte[] memory = new byte[45 * 4];
        memory[16] = 0x03; memory[17] = 'H'; memory[18] = 'i'; memory[19] = (byte) 0xFE;
        java.util.List<String> lines = TagTools.dumpLines(memory, 45);
        check("dump line count", lines.size() == 45);
        check("dump hex+ascii", lines.get(4).contains("03 48 69 FE")
                && lines.get(4).contains(".Hi."));
        check("dump notes", lines.get(3).contains("CC")
                && lines.get(43).contains("PWD"));
        check("mifare dictionary size", TagTools.MIFARE_DEFAULT_KEYS.length == 13);
        checkBytes("mifare key parse", TagTools.parseMifareKey("A0A1A2A3A4A5"),
                hex("a0a1a2a3a4a5"));
    }

    private static void testPasswordGenerator() {
        System.out.println("password generator");
        java.util.Random seeded = new java.util.Random(7);
        String pw = FunTools.generatePassword(16, true, true, true, true, seeded);
        check("length", pw.length() == 16);
        boolean hasLower = false, hasUpper = false, hasDigit = false, hasSymbol = false;
        for (char c : pw.toCharArray()) {
            if (FunTools.LOWER.indexOf(c) >= 0) hasLower = true;
            if (FunTools.UPPER.indexOf(c) >= 0) hasUpper = true;
            if (FunTools.DIGITS.indexOf(c) >= 0) hasDigit = true;
            if (FunTools.SYMBOLS.indexOf(c) >= 0) hasSymbol = true;
        }
        check("all classes present", hasLower && hasUpper && hasDigit && hasSymbol);
        String digitsOnly = FunTools.generatePassword(12, false, false, true, false, seeded);
        check("digits only", digitsOnly.matches("[23456789]{12}"));
        boolean noneThrew = false;
        try {
            FunTools.generatePassword(12, false, false, false, false, seeded);
        } catch (IllegalArgumentException e) {
            noneThrew = true;
        }
        check("no charset refused", noneThrew);
    }

    private static void testHistoryCap() {
        System.out.println("history cap");
        java.util.List<String> history = new java.util.ArrayList<String>();
        for (int i = 0; i < 105; i++) {
            history = TagTools.historyAdd(history, "event " + i);
        }
        check("capped at 100", history.size() == 100);
        check("newest first", history.get(0).equals("event 104")
                && history.get(99).equals("event 5"));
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
