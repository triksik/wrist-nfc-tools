package dev.triksik.wristnfc;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypted secret profiles + app PIN hashing (SPEC v0.2). Pure logic,
 * no Android imports: javax.crypto AES/GCM and HmacSHA256 exist on the
 * host JVM and on Android API 26+.
 *
 * Payload: "WNFC1" | salt 16 | nonce 12 | AES-256-GCM ciphertext+tag.
 * Key: PBKDF2-HMAC-SHA256(password UTF-8, salt, 100000, 32 bytes).
 * PBKDF2 is implemented by hand over Mac so the password encoding is
 * exactly UTF-8 on every platform (provider PBEKeySpec char encoding
 * has historically differed). Pinned cross-platform vector in tests.
 */
public final class SecretCrypto {

    public static final String MIME = "application/vnd.wristnfc.secret";
    public static final int ITERATIONS = 100000;
    private static final byte[] MAGIC = { 'W', 'N', 'F', 'C', '1' };
    private static final int SALT_LEN = 16;
    private static final int NONCE_LEN = 12;
    private static final int TAG_BITS = 128;

    private SecretCrypto() { }

    /** Encrypt with fresh random salt+nonce; returns the WNFC1 payload. */
    public static byte[] encrypt(String password, String plaintext) {
        SecureRandom random = new SecureRandom();
        byte[] salt = new byte[SALT_LEN];
        byte[] nonce = new byte[NONCE_LEN];
        random.nextBytes(salt);
        random.nextBytes(nonce);
        return encryptWith(password, plaintext, salt, nonce);
    }

    /** Deterministic form, for the pinned test vector. */
    public static byte[] encryptWith(String password, String plaintext,
                                     byte[] salt, byte[] nonce) {
        if (password == null || password.length() == 0) {
            throw new IllegalArgumentException("Secret needs a password.");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(deriveKey(password, salt), "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            byte[] ct = cipher.doFinal(NdefCodec.utf8(plaintext == null ? "" : plaintext));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(MAGIC, 0, MAGIC.length);
            out.write(salt, 0, salt.length);
            out.write(nonce, 0, nonce.length);
            out.write(ct, 0, ct.length);
            return out.toByteArray();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Encryption failed: " + e.getMessage(), e);
        }
    }

    public static boolean isSecretPayload(byte[] payload) {
        if (payload == null || payload.length < MAGIC.length + SALT_LEN + NONCE_LEN + 16) {
            return false;
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (payload[i] != MAGIC[i]) return false;
        }
        return true;
    }

    /**
     * Decrypt a WNFC1 payload. Wrong password = GCM tag failure, thrown
     * as IllegalArgumentException with a plain message; no partial
     * plaintext ever comes out.
     */
    public static String decrypt(String password, byte[] payload) {
        if (!isSecretPayload(payload)) {
            throw new IllegalArgumentException("Not a Wrist NFC secret record.");
        }
        if (password == null || password.length() == 0) {
            throw new IllegalArgumentException("Enter the password.");
        }
        byte[] salt = Arrays.copyOfRange(payload, 5, 5 + SALT_LEN);
        byte[] nonce = Arrays.copyOfRange(payload, 5 + SALT_LEN, 5 + SALT_LEN + NONCE_LEN);
        byte[] ct = Arrays.copyOfRange(payload, 5 + SALT_LEN + NONCE_LEN, payload.length);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,
                    new SecretKeySpec(deriveKey(password, salt), "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            return new String(cipher.doFinal(ct), "UTF-8");
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "Wrong password (or the record is damaged). Nothing was revealed.");
        }
    }

    // ------------------------------------------------------------------
    // App PIN: PBKDF2 hash + salt, stored by ProfileStore
    // ------------------------------------------------------------------

    /** Returns {saltHex, hashHex} for a new PIN. */
    public static String[] pinHashNew(String pin) {
        byte[] salt = new byte[SALT_LEN];
        new SecureRandom().nextBytes(salt);
        return new String[] { NdefCodec.toHex(salt),
                NdefCodec.toHex(deriveKey(pin, salt)) };
    }

    public static boolean pinVerify(String pin, String saltHex, String hashHex) {
        if (pin == null || saltHex == null || hashHex == null) return false;
        try {
            byte[] actual = deriveKey(pin, NdefCodec.fromHex(saltHex));
            byte[] expected = NdefCodec.fromHex(hashHex);
            return MessageDigest.isEqual(actual, expected);
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static boolean isValidPin(String pin) {
        if (pin == null || pin.length() < 4 || pin.length() > 8) return false;
        for (int i = 0; i < pin.length(); i++) {
            if (!Character.isDigit(pin.charAt(i))) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------
    // PBKDF2-HMAC-SHA256 (RFC 2898), 32-byte output = one block
    // ------------------------------------------------------------------

    static byte[] deriveKey(String password, byte[] salt) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(NdefCodec.utf8(password), "HmacSHA256"));
            mac.update(salt);
            byte[] u = mac.doFinal(new byte[] { 0, 0, 0, 1 }); // block index 1
            byte[] out = u.clone();
            for (int i = 1; i < ITERATIONS; i++) {
                u = mac.doFinal(u);
                for (int j = 0; j < out.length; j++) out[j] ^= u[j];
            }
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("Key derivation failed", e);
        }
    }
}
