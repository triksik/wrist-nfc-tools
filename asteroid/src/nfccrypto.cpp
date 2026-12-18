#include "nfccrypto.h"

#include <openssl/evp.h>
#include <openssl/hmac.h>
#include <openssl/rand.h>

#include <cstdio>
#include <cstring>
#include <fstream>

namespace nfccrypto {

const char *kSecretMime = "application/vnd.wristnfc.secret";

namespace {
constexpr char kMagic[] = "WNFC1";
constexpr size_t kMagicLen = 5;
constexpr size_t kSaltLen = 16;
constexpr size_t kNonceLen = 12;
constexpr size_t kTagLen = 16;

bool constTimeEqual(const Bytes &a, const Bytes &b)
{
    if (a.size() != b.size()) return false;
    uint8_t diff = 0;
    for (size_t i = 0; i < a.size(); i++) diff |= a[i] ^ b[i];
    return diff == 0;
}
} // namespace

bool randomBytes(Bytes &out, size_t count)
{
    out.assign(count, 0);
    if (count == 0) return true;
    if (RAND_bytes(out.data(), static_cast<int>(count)) == 1)
        return true;
    std::ifstream urandom("/dev/urandom", std::ios::binary);
    if (!urandom) return false;
    urandom.read(reinterpret_cast<char *>(out.data()),
                 static_cast<std::streamsize>(count));
    return urandom.gcount() == static_cast<std::streamsize>(count);
}

uint32_t randomBelow(uint32_t bound)
{
    if (bound <= 1) return 0;
    const uint32_t limit = UINT32_MAX - (UINT32_MAX % bound);
    for (;;) {
        Bytes b;
        if (!randomBytes(b, 4)) return 0;
        const uint32_t v = (uint32_t(b[0]) << 24) | (uint32_t(b[1]) << 16)
                           | (uint32_t(b[2]) << 8) | uint32_t(b[3]);
        if (v < limit) return v % bound;
    }
}

Bytes pbkdf2(const std::string &password, const Bytes &salt,
             int iterations, size_t keyLen)
{
    Bytes key(keyLen);
    if (PKCS5_PBKDF2_HMAC(password.data(),
                          static_cast<int>(password.size()),
                          salt.data(), static_cast<int>(salt.size()),
                          iterations, EVP_sha256(),
                          static_cast<int>(keyLen), key.data())
        != 1)
        return Bytes();
    return key;
}

Bytes secretPayloadWith(const std::string &plaintext,
                        const std::string &password,
                        const Bytes &salt, const Bytes &nonce)
{
    if (salt.size() != kSaltLen || nonce.size() != kNonceLen)
        return Bytes();
    const Bytes key = pbkdf2(password, salt);
    if (key.empty()) return Bytes();

    Bytes cipher(plaintext.size());
    Bytes tag(kTagLen);
    EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
    if (!ctx) return Bytes();
    int len = 0;
    bool ok = EVP_EncryptInit_ex(ctx, EVP_aes_256_gcm(), nullptr,
                                 nullptr, nullptr) == 1
              && EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_SET_IVLEN,
                                     static_cast<int>(kNonceLen),
                                     nullptr) == 1
              && EVP_EncryptInit_ex(ctx, nullptr, nullptr, key.data(),
                                    nonce.data()) == 1;
    if (ok && !plaintext.empty()) {
        ok = EVP_EncryptUpdate(
                 ctx, cipher.data(), &len,
                 reinterpret_cast<const uint8_t *>(plaintext.data()),
                 static_cast<int>(plaintext.size())) == 1;
    }
    if (ok) {
        ok = EVP_EncryptFinal_ex(ctx, cipher.data() + plaintext.size(),
                                 &len) == 1
             && EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_GET_TAG,
                                    static_cast<int>(kTagLen),
                                    tag.data()) == 1;
    }
    EVP_CIPHER_CTX_free(ctx);
    if (!ok) return Bytes();

    Bytes out(kMagic, kMagic + kMagicLen);
    out.insert(out.end(), salt.begin(), salt.end());
    out.insert(out.end(), nonce.begin(), nonce.end());
    out.insert(out.end(), cipher.begin(), cipher.end());
    out.insert(out.end(), tag.begin(), tag.end());
    return out;
}

Bytes secretPayload(const std::string &plaintext,
                    const std::string &password)
{
    Bytes salt, nonce;
    if (!randomBytes(salt, kSaltLen) || !randomBytes(nonce, kNonceLen))
        return Bytes();
    return secretPayloadWith(plaintext, password, salt, nonce);
}

bool isSecretPayload(const Bytes &payload)
{
    return payload.size() >= kMagicLen + kSaltLen + kNonceLen + kTagLen
           && std::memcmp(payload.data(), kMagic, kMagicLen) == 0;
}

bool secretDecrypt(const Bytes &payload, const std::string &password,
                   std::string &plaintextOut)
{
    plaintextOut.clear();
    if (!isSecretPayload(payload)) return false;
    const Bytes salt(payload.begin() + kMagicLen,
                     payload.begin() + kMagicLen + kSaltLen);
    const Bytes nonce(payload.begin() + kMagicLen + kSaltLen,
                      payload.begin() + kMagicLen + kSaltLen + kNonceLen);
    const size_t ctLen = payload.size() - kMagicLen - kSaltLen
                         - kNonceLen - kTagLen;
    const uint8_t *ct = payload.data() + kMagicLen + kSaltLen + kNonceLen;
    const uint8_t *tag = ct + ctLen;

    const Bytes key = pbkdf2(password, salt);
    if (key.empty()) return false;

    Bytes plain(ctLen);
    EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
    if (!ctx) return false;
    int len = 0;
    bool ok = EVP_DecryptInit_ex(ctx, EVP_aes_256_gcm(), nullptr,
                                 nullptr, nullptr) == 1
              && EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_SET_IVLEN,
                                     static_cast<int>(kNonceLen),
                                     nullptr) == 1
              && EVP_DecryptInit_ex(ctx, nullptr, nullptr, key.data(),
                                    nonce.data()) == 1;
    if (ok && ctLen > 0) {
        ok = EVP_DecryptUpdate(ctx, plain.data(), &len, ct,
                               static_cast<int>(ctLen)) == 1;
    }
    if (ok) {
        ok = EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_SET_TAG,
                                 static_cast<int>(kTagLen),
                                 const_cast<uint8_t *>(tag)) == 1
             && EVP_DecryptFinal_ex(ctx, plain.data() + ctLen, &len) == 1;
    }
    EVP_CIPHER_CTX_free(ctx);
    if (!ok) return false; // wrong password: tag check failed
    plaintextOut.assign(plain.begin(), plain.end());
    return true;
}

Bytes secretPayloadFromNdef(const Bytes &message)
{
    // Parse just the first record header.
    if (message.size() < 3) return Bytes();
    const uint8_t header = message[0];
    if ((header & 0x07) != 0x02) return Bytes(); // TNF MIME only
    const bool shortRecord = header & 0x10;
    const bool idPresent = header & 0x08;
    size_t pos = 1;
    const size_t typeLen = message[pos++];
    size_t payloadLen = 0;
    if (shortRecord) {
        if (pos >= message.size()) return Bytes();
        payloadLen = message[pos++];
    } else {
        if (pos + 4 > message.size()) return Bytes();
        payloadLen = (size_t(message[pos]) << 24)
                     | (size_t(message[pos + 1]) << 16)
                     | (size_t(message[pos + 2]) << 8) | message[pos + 3];
        pos += 4;
    }
    size_t idLen = 0;
    if (idPresent) {
        if (pos >= message.size()) return Bytes();
        idLen = message[pos++];
    }
    if (pos + typeLen + idLen + payloadLen > message.size())
        return Bytes();
    const std::string type(message.begin() + pos,
                           message.begin() + pos + typeLen);
    if (type != kSecretMime) return Bytes();
    pos += typeLen + idLen;
    return Bytes(message.begin() + pos,
                 message.begin() + pos + payloadLen);
}

std::string pinHash(const std::string &pin)
{
    Bytes salt;
    if (!randomBytes(salt, kSaltLen)) return std::string();
    const Bytes hash = pbkdf2(pin, salt);
    if (hash.empty()) return std::string();
    return ndef::toHex(salt) + ":" + ndef::toHex(hash);
}

bool pinVerify(const std::string &pin, const std::string &stored)
{
    const size_t colon = stored.find(':');
    if (colon == std::string::npos) return false;
    Bytes salt, want;
    if (!ndef::fromHex(stored.substr(0, colon), salt)
        || !ndef::fromHex(stored.substr(colon + 1), want)
        || salt.empty() || want.empty())
        return false;
    return constTimeEqual(pbkdf2(pin, salt, 100000, want.size()), want);
}

bool base32Decode(const std::string &in, Bytes &out)
{
    out.clear();
    uint32_t buffer = 0;
    int bits = 0;
    for (char c : in) {
        if (c == ' ' || c == '-' || c == '=') continue;
        int v;
        if (c >= 'A' && c <= 'Z') v = c - 'A';
        else if (c >= 'a' && c <= 'z') v = c - 'a';
        else if (c >= '2' && c <= '7') v = c - '2' + 26;
        else return false;
        buffer = (buffer << 5) | uint32_t(v);
        bits += 5;
        if (bits >= 8) {
            bits -= 8;
            out.push_back(static_cast<uint8_t>(buffer >> bits));
        }
    }
    return !out.empty();
}

std::string totpCode(const std::string &base32Secret, int64_t unixTime)
{
    Bytes key;
    if (!base32Decode(base32Secret, key)) return std::string();
    const uint64_t counter = static_cast<uint64_t>(unixTime / 30);
    uint8_t msg[8];
    for (int i = 7; i >= 0; i--) {
        msg[i] = static_cast<uint8_t>(counter >> (8 * (7 - i)));
    }
    uint8_t mac[EVP_MAX_MD_SIZE];
    unsigned int macLen = 0;
    if (!HMAC(EVP_sha1(), key.data(), static_cast<int>(key.size()), msg,
              sizeof(msg), mac, &macLen)
        || macLen < 20)
        return std::string();
    const int offset = mac[19] & 0x0F;
    const uint32_t code =
        ((uint32_t(mac[offset]) & 0x7F) << 24)
        | (uint32_t(mac[offset + 1]) << 16)
        | (uint32_t(mac[offset + 2]) << 8) | uint32_t(mac[offset + 3]);
    char buf[8];
    std::snprintf(buf, sizeof(buf), "%06u", code % 1000000);
    return buf;
}

int totpSecondsLeft(int64_t unixTime)
{
    return 30 - static_cast<int>(unixTime % 30);
}

std::string generatePassword(const PasswordOptions &opts)
{
    static const char *kLower = "abcdefghijkmnpqrstuvwxyz";
    static const char *kUpper = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    static const char *kDigits = "23456789";
    static const char *kSymbols = "!@#$%^&*()-_=+[]{}<>?";
    std::vector<std::string> classes;
    if (opts.lower) classes.push_back(kLower);
    if (opts.upper) classes.push_back(kUpper);
    if (opts.digits) classes.push_back(kDigits);
    if (opts.symbols) classes.push_back(kSymbols);
    if (classes.empty()
        || opts.length < static_cast<int>(classes.size()))
        return std::string();

    std::string all;
    for (const auto &c : classes) all += c;
    std::string out;
    for (const auto &c : classes)
        out.push_back(c[randomBelow(static_cast<uint32_t>(c.size()))]);
    while (static_cast<int>(out.size()) < opts.length)
        out.push_back(all[randomBelow(static_cast<uint32_t>(all.size()))]);
    // Fisher-Yates with CSPRNG.
    for (int i = static_cast<int>(out.size()) - 1; i > 0; i--) {
        const int j = static_cast<int>(
            randomBelow(static_cast<uint32_t>(i + 1)));
        std::swap(out[i], out[j]);
    }
    return out;
}

Bytes ntagReadCmd(uint8_t page)
{
    return Bytes{0x30, page};
}

Bytes ntagWriteCmd(uint8_t page, const Bytes &data4)
{
    Bytes cmd{0xA2, page};
    for (size_t i = 0; i < 4; i++)
        cmd.push_back(i < data4.size() ? data4[i] : 0);
    return cmd;
}

Bytes ntagPwdAuthCmd(const Bytes &pwd4)
{
    Bytes cmd{0x1B};
    for (size_t i = 0; i < 4; i++)
        cmd.push_back(i < pwd4.size() ? pwd4[i] : 0);
    return cmd;
}

int configStartPage(int totalPages)
{
    return totalPages >= 16 ? totalPages - 5 : -1;
}
int cfg0Page(int totalPages)
{
    return totalPages >= 16 ? totalPages - 4 : -1;
}
int pwdPage(int totalPages)
{
    return totalPages >= 16 ? totalPages - 2 : -1;
}
int packPage(int totalPages)
{
    return totalPages >= 16 ? totalPages - 1 : -1;
}

std::vector<int> cloneWritablePages(int totalPages)
{
    std::vector<int> pages;
    const int config = configStartPage(totalPages);
    if (config < 0) return pages;
    for (int p = 4; p < config; p++) pages.push_back(p);
    return pages;
}

Bytes cfg0WithAuth0(const Bytes &currentCfg0, uint8_t auth0)
{
    Bytes page(4, 0);
    for (size_t i = 0; i < 4 && i < currentCfg0.size(); i++)
        page[i] = currentCfg0[i];
    page[3] = auth0;
    return page;
}

Bytes pwdBytes(const std::string &password)
{
    Bytes out(4, 0);
    for (size_t i = 0; i < 4 && i < password.size(); i++)
        out[i] = static_cast<uint8_t>(password[i]);
    return out;
}

Bytes packBytes(const std::string &pack)
{
    Bytes out(2, 0);
    for (size_t i = 0; i < 2 && i < pack.size(); i++)
        out[i] = static_cast<uint8_t>(pack[i]);
    return out;
}

std::string hexDump(const Bytes &data, int startPage)
{
    std::string out;
    char line[64];
    for (size_t off = 0; off < data.size(); off += 4) {
        const size_t n = std::min<size_t>(4, data.size() - off);
        int pos = std::snprintf(line, sizeof(line), "%02X: ",
                                startPage + static_cast<int>(off / 4));
        for (size_t i = 0; i < 4; i++) {
            if (i < n)
                pos += std::snprintf(line + pos, sizeof(line) - pos,
                                     "%02X ", data[off + i]);
            else
                pos += std::snprintf(line + pos, sizeof(line) - pos,
                                     "   ");
        }
        pos += std::snprintf(line + pos, sizeof(line) - pos, " |");
        for (size_t i = 0; i < n; i++) {
            const uint8_t c = data[off + i];
            line[pos++] = (c >= 0x20 && c < 0x7F) ? char(c) : '.';
        }
        line[pos++] = '|';
        line[pos] = '\0';
        out += line;
        out += '\n';
    }
    return out;
}


std::string identifyChip(size_t uidLen, size_t memoryBytes,
                         uint8_t selRes)
{
    if (selRes == 0x08) return "MIFARE Classic 1K (unsupported on nfcd)";
    if (selRes == 0x18) return "MIFARE Classic 4K (unsupported on nfcd)";
    if (selRes == 0x09) return "MIFARE Classic Mini (unsupported on nfcd)";
    if (memoryBytes >= 800) return "likely NTAG216 (924 B)";
    if (memoryBytes >= 400) return "likely NTAG215 (540 B)";
    if (memoryBytes >= 150) return "likely NTAG213 (180 B)";
    if (memoryBytes >= 120) return "likely Ultralight EV1 (164 B)";
    if (memoryBytes >= 70) return "likely Ultralight EV1 (80 B)";
    if (memoryBytes >= 48) return "likely Ultralight (64 B)";
    if (uidLen == 7) return "NFC-A, 7-byte UID (NTAG/Ultralight family)";
    if (uidLen == 4) return "NFC-A, 4-byte UID";
    return "unknown chip";
}

std::string formatApdu(uint8_t cla, uint8_t ins, uint8_t p1,
                       uint8_t p2, const Bytes &data, uint8_t sw1,
                       uint8_t sw2)
{
    char buf[96];
    const char *what = "APDU";
    if (ins == 0xA4 && p1 == 0x04) what = "SELECT AID";
    else if (ins == 0xA4) what = "SELECT file";
    else if (ins == 0xB0) what = "READ BINARY";
    else if (ins == 0xD6) what = "UPDATE BINARY";
    else if (ins == 0xCA) what = "GET DATA";
    else if (ins == 0x88) what = "INTERNAL AUTH";
    std::snprintf(buf, sizeof(buf),
                  "%s cla=%02X p1=%02X p2=%02X len=%zu -> %02X%02X",
                  what, cla, p1, p2, data.size(), sw1, sw2);
    return buf;
}

namespace {
std::string escapeField(const std::string &s)
{
    std::string out;
    for (char c : s) {
        if (c == '\\' || c == '\t' || c == '\n') {
            out.push_back('\\');
            out.push_back(c == '\t' ? 't' : c == '\n' ? 'n' : '\\');
        } else {
            out.push_back(c);
        }
    }
    return out;
}
} // namespace

std::string savedTagToLine(const SavedTag &tag)
{
    return escapeField(tag.name) + "\t" + escapeField(tag.uid) + "\t"
           + escapeField(tag.type) + "\t" + escapeField(tag.ndefHex)
           + "\t" + escapeField(tag.dumpHex) + "\t"
           + (tag.favorite ? "1" : "0");
}

bool savedTagFromLine(const std::string &line, SavedTag &out)
{
    std::vector<std::string> fields;
    std::string cur;
    for (size_t i = 0; i < line.size(); i++) {
        const char c = line[i];
        if (c == '\\' && i + 1 < line.size()) {
            const char n = line[++i];
            cur.push_back(n == 't' ? '\t' : n == 'n' ? '\n' : n);
        } else if (c == '\t') {
            fields.push_back(cur);
            cur.clear();
        } else {
            cur.push_back(c);
        }
    }
    fields.push_back(cur);
    if (fields.size() != 6) return false;
    out.name = fields[0];
    out.uid = fields[1];
    out.type = fields[2];
    out.ndefHex = fields[3];
    out.dumpHex = fields[4];
    out.favorite = fields[5] == "1";
    return true;
}

} // namespace nfccrypto
