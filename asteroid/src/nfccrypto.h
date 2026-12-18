/*
 * Crypto + tag-toolbox pure logic for Wrist NFC Tools v0.2
 * (see ../../SPEC.md "v0.2 additions").
 *
 * OpenSSL EVP only (AES-256-GCM, PBKDF2-HMAC-SHA256,
 * HMAC-SHA1 for TOTP, RAND_bytes CSPRNG); no Qt, so it is
 * host-tested with plain g++ -lcrypto. The secret payload
 * format and the pinned test vector are the shared contract
 * with the Wear OS side — do not change encodings here
 * without changing SPEC.md.
 */
#pragma once

#include "ndefcodec.h"

#include <cstdint>
#include <string>
#include <vector>

namespace nfccrypto {

using Bytes = ndef::Bytes;

// CSPRNG bytes (OpenSSL RAND_bytes, /dev/urandom fallback).
bool randomBytes(Bytes &out, size_t count);
// Uniform integer in [0, bound), rejection sampled. bound > 0.
uint32_t randomBelow(uint32_t bound);

// PBKDF2-HMAC-SHA256, 100000 iterations (SPEC), 32-byte key.
Bytes pbkdf2(const std::string &password, const Bytes &salt,
             int iterations = 100000, size_t keyLen = 32);

// --- Encrypted secret profiles (kind "secret") ---
// Payload: "WNFC1" | salt 16 | nonce 12 | AES-256-GCM ct+tag.
// Key = PBKDF2(password, salt). The password never leaves
// the watch; only this payload goes into NDEF.
extern const char *kSecretMime; // application/vnd.wristnfc.secret

// Deterministic core (pinned test vector uses this).
Bytes secretPayloadWith(const std::string &plaintext,
                        const std::string &password,
                        const Bytes &salt, const Bytes &nonce);
// Random salt+nonce version used when sharing/writing.
Bytes secretPayload(const std::string &plaintext,
                    const std::string &password);
// Returns false on bad magic/short payload/wrong password
// (GCM tag failure). No partial plaintext is ever returned.
bool secretDecrypt(const Bytes &payload, const std::string &password,
                   std::string &plaintextOut);
bool isSecretPayload(const Bytes &payload);

// If the NDEF message's first record is a secret record,
// return its payload; empty otherwise.
Bytes secretPayloadFromNdef(const Bytes &message);

// --- App PIN lock ---
// Stored form "saltHex:hashHex", PBKDF2-HMAC-SHA256 100000.
std::string pinHash(const std::string &pin);
bool pinVerify(const std::string &pin, const std::string &stored);

// --- TOTP (RFC 6238, HMAC-SHA1, 30 s, 6 digits) ---
bool base32Decode(const std::string &in, Bytes &out);
// Code for a Unix timestamp; empty string on bad secret.
std::string totpCode(const std::string &base32Secret, int64_t unixTime);
int totpSecondsLeft(int64_t unixTime);

// --- Password generator ---
struct PasswordOptions {
    int length = 16;
    bool lower = true;
    bool upper = true;
    bool digits = true;
    bool symbols = false;
};
// Guarantees one char from each enabled class, then shuffles.
// Empty string if no class enabled or length < classes.
std::string generatePassword(const PasswordOptions &opts);

// --- NTAG / Ultralight toolbox command construction ---
// All commands go through nfcd Tag.Transceive (ay -> ay).
Bytes ntagReadCmd(uint8_t page);              // 0x30 page (16 B back)
Bytes ntagWriteCmd(uint8_t page, const Bytes &data4); // 0xA2 page + 4
Bytes ntagPwdAuthCmd(const Bytes &pwd4);      // 0x1B + PWD (PACK back)

// Page layout helpers. NTAG213/215/216 and Ultralight EV1 all
// end with: dynamic lock, CFG0, CFG1, PWD, PACK (last 5).
// Returns -1 when the page count is implausible (< 16).
int configStartPage(int totalPages); // first of the last 5
int cfg0Page(int totalPages);
int pwdPage(int totalPages);
int packPage(int totalPages);

// Pages a clone/format may write: user pages only, skipping
// UID/lock/OTP (0-3) and the config tail. Sorted ascending.
std::vector<int> cloneWritablePages(int totalPages);

// AUTH0 lives in CFG0 byte 3. Build the new CFG0 page content
// from the current one, changing only AUTH0. Never touches
// CFG1 (PROT/LOCK bits live there — we never set them).
Bytes cfg0WithAuth0(const Bytes &currentCfg0, uint8_t auth0);

// Password string -> 4 PWD bytes (UTF-8, zero-padded /
// truncated) and PACK string -> 2 bytes, same rule both
// platforms so a tag protected on one watch opens on the
// other. Documented in README.
Bytes pwdBytes(const std::string &password);
Bytes packBytes(const std::string &pack);

// Hex+ASCII dump, 4 bytes (one page) per line:
// "04: 03 0F D1 01  |....|"
std::string hexDump(const Bytes &data, int startPage = 0);

// --- Flipper-style engagement (v0.2 scope addition) ---

// Chip type guess from UID length, memory size (bytes, 0 =
// unknown) and SEL_RES/SAK (0 = unknown). Honest guess:
// sizes overlap between families, wording says "likely".
std::string identifyChip(size_t uidLen, size_t memoryBytes,
                         uint8_t selRes);

// One Detect-Reader log line for an APDU the watch received
// in card-emulation mode, e.g. "SELECT AID D276.. -> 9000".
std::string formatApdu(uint8_t cla, uint8_t ins, uint8_t p1,
                       uint8_t p2, const Bytes &data, uint8_t sw1,
                       uint8_t sw2);

// Saved-tag library record, one line, tab-separated with
// backslash escaping: name, uid, type, ndefHex, dumpHex,
// favorite(0/1). QML stores an array of these lines in
// Settings; parsing/serializing stays in tested C++.
struct SavedTag {
    std::string name;
    std::string uid;
    std::string type;
    std::string ndefHex;
    std::string dumpHex;
    bool favorite = false;
};
std::string savedTagToLine(const SavedTag &tag);
bool savedTagFromLine(const std::string &line, SavedTag &out);

} // namespace nfccrypto
