/*
 * Pure NDEF encoding for Wrist NFC Tools (see ../../SPEC.md).
 *
 * Deliberately std-only (no Qt) so it can be host-tested with a
 * plain g++ (tests/test_ndefcodec.cpp) and so the exact same
 * encodings are what the Wear OS side produces from the spec
 * table. A profile's NDEF message is a single record, except
 * "custom", which is the stored raw message verbatim.
 */
#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace ndef {

using Bytes = std::vector<uint8_t>;

// One NDEF record. tnf: 1 = well-known, 2 = MIME media type.
Bytes record(uint8_t tnf, const std::string &type, const Bytes &payload,
             bool messageBegin = true, bool messageEnd = true);

// Well-known URI record ("U"), prefix byte 0x00 + full URI.
Bytes uriRecord(const std::string &uri);

// Well-known Text record ("T"), UTF-8, language "en".
Bytes textRecord(const std::string &text);

// MIME record with the given type and raw payload.
Bytes mimeRecord(const std::string &mimeType, const Bytes &payload);

// Wi-Fi Simple Configuration payload (application/vnd.wfa.wsc):
// Version + Credential { SSID, AuthType, EncryptionType,
// NetworkKey }. Empty password = open network (no NetworkKey).
Bytes wifiPayload(const std::string &ssid, const std::string &password);

// Profile kind/value/extra -> complete NDEF message bytes.
// v0.2 kinds bt/crypto/totp/fortune/counter included; "secret"
// is encrypted by the backend (nfccrypto) and encodes empty
// here so plaintext can never leak through this path.
// Returns empty bytes for an unknown kind or invalid custom hex.
Bytes encodeProfile(const std::string &kind, const std::string &value,
                    const std::string &extra);

// Type 2 tag NDEF TLV: 03 <len> <msg> FE, with the 3-byte length
// form 03 FF <len16> when the message is 255 bytes or longer.
// An empty message gives the empty NDEF TLV (03 00 FE) used to
// erase a tag.
Bytes tlvWrap(const Bytes &message);

std::string toHex(const Bytes &bytes);
// Accepts upper/lower case and ignores spaces and colons.
// Returns false (and clears out) on any other character or an
// odd number of hex digits.
bool fromHex(const std::string &hex, Bytes &out);

// Expand an NDEF URI-record payload (prefix byte + rest) to a
// full URI string. Unknown prefix codes expand to nothing.
std::string decodeUriPayload(const Bytes &payload);

} // namespace ndef
