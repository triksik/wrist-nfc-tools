package dev.triksik.wristnfc;

import java.util.Arrays;

/**
 * NFC Forum Type 4 tag emulation as a pure APDU state machine (SPEC:
 * "Watch-as-tag"). No Android imports: the HCE service feeds it command
 * APDUs and returns its response APDUs, and tests/ drives it on the host.
 *
 * The watch is a writable tag. Readers (a phone running NFC Tools, say)
 * SELECT the NDEF AID, read the Capability Container, then read the NDEF
 * file. Writers UPDATE BINARY into the NDEF file; once a complete
 * NLEN-prefixed message has arrived it is handed to the callback as a
 * "learned tag" and becomes what the tag serves from then on.
 */
public final class Type4Tag {

    public interface Callback {
        /** A reader selected our AID — a tap is happening. */
        void onTap();
        /** A complete NDEF message was written to the watch. */
        void onLearned(byte[] ndefMessage);
    }

    /** NDEF Tag Application AID. */
    public static final byte[] AID = {
            (byte) 0xD2, 0x76, 0x00, 0x00, (byte) 0x85, 0x01, 0x01 };

    private static final int FILE_NONE = 0;
    private static final int FILE_CC = 1;
    private static final int FILE_NDEF = 2;

    /** Declared NDEF file size (0x0FFF); NLEN + message must fit. */
    static final int FILE_CAPACITY = 0x0FFF;

    private final Callback callback;
    private byte[] message;
    private int selectedFile = FILE_NONE;

    // Write capture: bytes written so far + which offsets have arrived.
    // Writers may send chunks in any order, and the standard Type 4 write
    // dance starts by zeroing NLEN, writes the message, then writes the
    // real NLEN last — so completeness is "NLEN known and every byte of
    // NLEN+message present", not "last chunk seen".
    private final byte[] writeBuffer = new byte[FILE_CAPACITY];
    private final boolean[] written = new boolean[FILE_CAPACITY];

    public Type4Tag(byte[] ndefMessage, Callback callback) {
        this.callback = callback;
        setMessage(ndefMessage);
    }

    /** Swap the served message (profile changed). Keeps file selection. */
    public synchronized void setMessage(byte[] ndefMessage) {
        if (ndefMessage == null) ndefMessage = new byte[0];
        if (ndefMessage.length > NdefCodec.MAX_MESSAGE) {
            ndefMessage = Arrays.copyOf(ndefMessage, NdefCodec.MAX_MESSAGE);
        }
        this.message = ndefMessage;
    }

    public synchronized byte[] message() {
        return Arrays.copyOf(message, message.length);
    }

    /** Capability Container, exactly as SPEC declares it. */
    static byte[] capabilityContainer() {
        return new byte[] {
                0x00, 0x0F,             // CCLEN = 15
                0x20,                   // mapping version 2.0
                0x00, (byte) 0xFF,      // MLe = 255
                0x00, (byte) 0xFF,      // MLc = 255
                0x04, 0x06,             // NDEF File Control TLV, length 6
                (byte) 0xE1, 0x04,      // NDEF file id E104
                0x0F, (byte) 0xFF,      // max NDEF file size 4095
                0x00,                   // read access: granted
                0x00 };                 // write access: granted
    }

    /** NDEF file content: NLEN (2 bytes BE) + message. */
    private byte[] ndefFile() {
        byte[] file = new byte[message.length + 2];
        file[0] = (byte) ((message.length >> 8) & 0xFF);
        file[1] = (byte) (message.length & 0xFF);
        System.arraycopy(message, 0, file, 2, message.length);
        return file;
    }

    // ------------------------------------------------------------------
    // APDU handling
    // ------------------------------------------------------------------

    /** Process one command APDU, return the response APDU (data + SW). */
    public synchronized byte[] process(byte[] apdu) {
        if (apdu == null || apdu.length < 4) return sw(0x6700); // wrong length
        int cla = apdu[0] & 0xFF;
        int ins = apdu[1] & 0xFF;
        if (cla != 0x00) return sw(0x6E00);                      // CLA not supported
        switch (ins) {
            case 0xA4: return select(apdu);
            case 0xB0: return readBinary(apdu);
            case 0xD6: return updateBinary(apdu);
            default:   return sw(0x6D00);                        // INS not supported
        }
    }

    private byte[] select(byte[] apdu) {
        int p1 = apdu[2] & 0xFF;
        byte[] data = commandData(apdu);
        if (data == null) return sw(0x6700);
        if (p1 == 0x04) {                                        // select by AID
            if (Arrays.equals(data, AID)) {
                selectedFile = FILE_NONE;
                // New reader session: an abandoned half-write from a
                // previous tap must not complete with stale bytes.
                Arrays.fill(written, false);
                if (callback != null) callback.onTap();
                return sw(0x9000);
            }
            return sw(0x6A82);                                   // AID not found
        }
        if (p1 == 0x00 || p1 == 0x02) {                          // select file by id
            if (data.length != 2) return sw(0x6700);
            int id = ((data[0] & 0xFF) << 8) | (data[1] & 0xFF);
            if (id == 0xE103) { selectedFile = FILE_CC;   return sw(0x9000); }
            if (id == 0xE104) { selectedFile = FILE_NDEF; return sw(0x9000); }
            return sw(0x6A82);                                   // file not found
        }
        return sw(0x6A86);                                       // wrong P1/P2
    }

    private byte[] readBinary(byte[] apdu) {
        if (selectedFile == FILE_NONE) return sw(0x6986);        // no file selected
        int offset = offsetOf(apdu);
        int le = apdu.length >= 5 ? (apdu[4] & 0xFF) : 0;
        if (le == 0 || le > 255) le = 255; // MLe as declared in the CC
        byte[] file = selectedFile == FILE_CC ? capabilityContainer() : ndefFile();
        if (offset >= file.length) return sw(0x6B00);            // offset out of range
        int n = Math.min(le, file.length - offset);
        byte[] resp = new byte[n + 2];
        System.arraycopy(file, offset, resp, 0, n);
        resp[n] = (byte) 0x90;
        resp[n + 1] = 0x00;
        return resp;
    }

    private byte[] updateBinary(byte[] apdu) {
        if (selectedFile != FILE_NDEF) return sw(0x6986);        // only E104 is writable
        byte[] data = commandData(apdu);
        if (data == null) return sw(0x6700);
        int offset = offsetOf(apdu);
        if (offset + data.length > FILE_CAPACITY) return sw(0x6B00);

        // NLEN zeroed at offset 0 = a fresh write starting; forget any
        // stale capture so leftover bytes can't complete it early.
        if (offset == 0 && data.length >= 2 && data[0] == 0 && data[1] == 0) {
            Arrays.fill(written, false);
        }
        System.arraycopy(data, 0, writeBuffer, offset, data.length);
        for (int i = 0; i < data.length; i++) written[offset + i] = true;

        maybeCompleteLearn();
        return sw(0x9000);
    }

    /** If NLEN + that many message bytes have all arrived, it's learned. */
    private void maybeCompleteLearn() {
        if (!written[0] || !written[1]) return;
        int nlen = ((writeBuffer[0] & 0xFF) << 8) | (writeBuffer[1] & 0xFF);
        if (nlen == 0 || nlen > NdefCodec.MAX_MESSAGE) return;  // mid-write / bogus
        for (int i = 0; i < 2 + nlen; i++) {
            if (!written[i]) return;                             // still arriving
        }
        byte[] learned = Arrays.copyOfRange(writeBuffer, 2, 2 + nlen);
        Arrays.fill(written, false);
        // The tag now serves what was written to it, like a real tag.
        message = learned;
        if (callback != null) callback.onLearned(Arrays.copyOf(learned, learned.length));
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /** Lc-delimited command data, or null if the APDU is malformed. */
    private static byte[] commandData(byte[] apdu) {
        if (apdu.length < 5) return null;
        int lc = apdu[4] & 0xFF;
        if (apdu.length < 5 + lc) return null;
        // A trailing Le byte after the data is fine and ignored.
        return Arrays.copyOfRange(apdu, 5, 5 + lc);
    }

    private static int offsetOf(byte[] apdu) {
        // P1's top bit would mean "short file id" addressing; we only
        // support plain offsets into the selected file.
        return ((apdu[2] & 0x7F) << 8) | (apdu[3] & 0xFF);
    }

    private static byte[] sw(int status) {
        return new byte[] { (byte) ((status >> 8) & 0xFF), (byte) (status & 0xFF) };
    }
}
