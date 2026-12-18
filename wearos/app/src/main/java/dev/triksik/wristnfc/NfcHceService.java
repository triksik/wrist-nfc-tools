package dev.triksik.wristnfc;

import android.content.Intent;
import android.nfc.cardemulation.HostApduService;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;

/**
 * Host card emulation: the watch answers a phone/reader as a writable
 * NFC Forum Type 4 tag (see Type4Tag for the APDU state machine).
 *
 * This is the half of NFC that Wear OS actually exposes to third-party
 * apps — tag reading is gated off on most watches, card emulation is
 * not. The active profile's NDEF message is what a tap delivers;
 * a message written to the watch is captured as a learned profile.
 */
public class NfcHceService extends HostApduService {

    private Type4Tag tag;

    @Override
    public void onCreate() {
        super.onCreate();
        tag = new Type4Tag(ProfileStore.activeMessage(this), new Type4Tag.Callback() {
            @Override
            public void onTap() {
                ProfileStore.recordTap(NfcHceService.this);
                broadcast(ProfileStore.ACTION_TAP);
                vibrate(new long[] { 0, 60 });
            }

            @Override
            public void onLearned(byte[] ndefMessage) {
                ProfileStore.addLearned(NfcHceService.this, ndefMessage);
                broadcast(ProfileStore.ACTION_LEARNED);
                vibrate(new long[] { 0, 60, 80, 120 });
            }
        });
    }

    @Override
    public byte[] processCommandApdu(byte[] commandApdu, Bundle extras) {
        // A fresh SELECT AID means a new reader session: pick up any
        // profile change since the last tap before answering. Mid-write
        // APDUs must not swap the message under the writer, so only
        // refresh at session start.
        if (isSelectAid(commandApdu)) {
            tag.setMessage(ProfileStore.activeMessage(this));
        }
        byte[] response = tag.process(commandApdu);
        // Detect reader: log what the reader/phone asked, Flipper-style.
        ProfileStore.addApduLog(TagTools.formatApduLog(commandApdu, response));
        broadcast(ProfileStore.ACTION_APDU);
        return response;
    }

    @Override
    public void onDeactivated(int reason) {
        // Nothing to clean up: Type4Tag keeps its state for the next
        // reader, and a half-finished write simply never completes.
    }

    private static boolean isSelectAid(byte[] apdu) {
        return apdu != null && apdu.length >= 4
                && apdu[0] == 0x00 && apdu[1] == (byte) 0xA4 && apdu[2] == 0x04;
    }

    private void broadcast(String action) {
        Intent intent = new Intent(action);
        intent.setPackage(getPackageName());
        sendBroadcast(intent);
    }

    private void vibrate(long[] pattern) {
        try {
            Vibrator vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (vibrator != null && vibrator.hasVibrator()) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1));
            }
        } catch (RuntimeException e) {
            // Haptics are a nicety; never let them break a tap.
        }
    }
}
