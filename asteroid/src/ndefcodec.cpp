#include "ndefcodec.h"

#include <random>

namespace ndef {
namespace {

Bytes bytesOf(const std::string &s)
{
    return Bytes(s.begin(), s.end());
}

void appendU16(Bytes &out, uint16_t v)
{
    out.push_back(static_cast<uint8_t>(v >> 8));
    out.push_back(static_cast<uint8_t>(v & 0xFF));
}

// WSC attribute: type (2) + length (2) + value.
void wscAttr(Bytes &out, uint16_t type, const Bytes &value)
{
    appendU16(out, type);
    appendU16(out, static_cast<uint16_t>(value.size()));
    out.insert(out.end(), value.begin(), value.end());
}

void wscAttrU16(Bytes &out, uint16_t type, uint16_t value)
{
    Bytes v;
    appendU16(v, value);
    wscAttr(out, type, v);
}

int hexDigit(char c)
{
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

} // namespace

Bytes record(uint8_t tnf, const std::string &type, const Bytes &payload,
             bool messageBegin, bool messageEnd)
{
    Bytes out;
    const bool shortRecord = payload.size() < 256;
    uint8_t header = static_cast<uint8_t>(tnf & 0x07);
    if (messageBegin) header |= 0x80;
    if (messageEnd) header |= 0x40;
    if (shortRecord) header |= 0x10;
    out.push_back(header);
    out.push_back(static_cast<uint8_t>(type.size()));
    if (shortRecord) {
        out.push_back(static_cast<uint8_t>(payload.size()));
    } else {
        const uint32_t len = static_cast<uint32_t>(payload.size());
        out.push_back(static_cast<uint8_t>(len >> 24));
        out.push_back(static_cast<uint8_t>(len >> 16));
        out.push_back(static_cast<uint8_t>(len >> 8));
        out.push_back(static_cast<uint8_t>(len));
    }
    out.insert(out.end(), type.begin(), type.end());
    out.insert(out.end(), payload.begin(), payload.end());
    return out;
}

Bytes uriRecord(const std::string &uri)
{
    Bytes payload;
    payload.push_back(0x00); // no prefix abbreviation, full URI
    payload.insert(payload.end(), uri.begin(), uri.end());
    return record(0x01, "U", payload);
}

Bytes textRecord(const std::string &text)
{
    Bytes payload;
    payload.push_back(0x02); // UTF-8, language code length 2
    payload.push_back('e');
    payload.push_back('n');
    payload.insert(payload.end(), text.begin(), text.end());
    return record(0x01, "T", payload);
}

Bytes mimeRecord(const std::string &mimeType, const Bytes &payload)
{
    return record(0x02, mimeType, payload);
}

Bytes wifiPayload(const std::string &ssid, const std::string &password)
{
    Bytes credential;
    wscAttr(credential, 0x1045, bytesOf(ssid)); // SSID
    if (password.empty()) {
        wscAttrU16(credential, 0x1003, 0x0001); // AuthType: Open
        wscAttrU16(credential, 0x100F, 0x0001); // EncryptionType: None
    } else {
        wscAttrU16(credential, 0x1003, 0x0020); // AuthType: WPA2-PSK
        wscAttrU16(credential, 0x100F, 0x0008); // EncryptionType: AES
        wscAttr(credential, 0x1027, bytesOf(password)); // NetworkKey
    }

    Bytes out;
    wscAttr(out, 0x104A, Bytes{0x10}); // Version 1.0
    wscAttr(out, 0x100E, credential);  // Credential
    return out;
}

Bytes encodeProfile(const std::string &kind, const std::string &value,
                    const std::string &extra)
{
    if (kind == "url") return uriRecord(value);
    if (kind == "text") return textRecord(value);
    if (kind == "phone") return uriRecord("tel:" + value);
    if (kind == "email") return uriRecord("mailto:" + value);
    if (kind == "sms") {
        std::string uri = "sms:" + value;
        if (!extra.empty()) uri += "?body=" + extra;
        return uriRecord(uri);
    }
    if (kind == "geo") return uriRecord("geo:" + value);
    if (kind == "vcard") return mimeRecord("text/x-vCard", bytesOf(value));
    if (kind == "wifi")
        return mimeRecord("application/vnd.wfa.wsc",
                          wifiPayload(value, extra));
    if (kind == "bt") {
        // Bluetooth OOB pairing record: length(2 LE, incl.
        // itself = 8) | type 0x01 (MAC) | MAC reversed.
        Bytes mac;
        if (!fromHex(value, mac) || mac.size() != 6) return Bytes();
        Bytes payload{0x08, 0x00, 0x01};
        for (int i = 5; i >= 0; i--) payload.push_back(mac[i]);
        return mimeRecord("application/vnd.bluetooth.ep.oob", payload);
    }
    if (kind == "crypto") {
        const std::string prefix = extra.empty() ? "bitcoin" : extra;
        return uriRecord(prefix + ":" + value);
    }
    if (kind == "totp") {
        // extra = "Issuer:Label" or just "Label".
        std::string issuer = extra, label = extra;
        const size_t colon = extra.find(':');
        if (colon != std::string::npos) {
            issuer = extra.substr(0, colon);
            label = extra.substr(colon + 1);
        }
        if (label.empty()) label = "WristNFC";
        if (issuer.empty()) issuer = "WristNFC";
        return uriRecord("otpauth://totp/" + label
                         + "?secret=" + value + "&issuer=" + issuer);
    }
    if (kind == "fortune") {
        // One random non-empty line per share.
        std::vector<std::string> lines;
        std::string cur;
        for (char c : value) {
            if (c == '\n') {
                if (!cur.empty()) lines.push_back(cur);
                cur.clear();
            } else if (c != '\r') {
                cur.push_back(c);
            }
        }
        if (!cur.empty()) lines.push_back(cur);
        if (lines.empty()) return textRecord("");
        std::random_device rd;
        return textRecord(lines[rd() % lines.size()]);
    }
    if (kind == "counter") {
        return textRecord(value + ": " + (extra.empty() ? "0" : extra));
    }
    if (kind == "custom") {
        Bytes raw;
        if (!fromHex(value, raw)) return Bytes();
        return raw;
    }
    return Bytes();
}

Bytes tlvWrap(const Bytes &message)
{
    Bytes out;
    out.push_back(0x03); // NDEF Message TLV
    if (message.size() < 0xFF) {
        out.push_back(static_cast<uint8_t>(message.size()));
    } else {
        out.push_back(0xFF);
        appendU16(out, static_cast<uint16_t>(message.size()));
    }
    out.insert(out.end(), message.begin(), message.end());
    out.push_back(0xFE); // Terminator TLV
    return out;
}

std::string toHex(const Bytes &bytes)
{
    static const char *digits = "0123456789ABCDEF";
    std::string out;
    out.reserve(bytes.size() * 2);
    for (uint8_t b : bytes) {
        out.push_back(digits[b >> 4]);
        out.push_back(digits[b & 0x0F]);
    }
    return out;
}

bool fromHex(const std::string &hex, Bytes &out)
{
    out.clear();
    int high = -1;
    for (char c : hex) {
        if (c == ' ' || c == ':' || c == '\n' || c == '\t') continue;
        const int d = hexDigit(c);
        if (d < 0) {
            out.clear();
            return false;
        }
        if (high < 0) {
            high = d;
        } else {
            out.push_back(static_cast<uint8_t>((high << 4) | d));
            high = -1;
        }
    }
    if (high >= 0) {
        out.clear();
        return false;
    }
    return true;
}

std::string decodeUriPayload(const Bytes &payload)
{
    // NFC Forum URI prefix table (RTD_URI), codes 0x00-0x23.
    static const char *prefixes[] = {
        "",           "http://www.", "https://www.", "http://",
        "https://",   "tel:",        "mailto:",      "ftp://anonymous:anonymous@",
        "ftp://ftp.", "ftps://",     "sftp://",      "smb://",
        "nfs://",     "ftp://",      "dav://",       "news:",
        "telnet://",  "imap:",       "rtsp://",      "urn:",
        "pop:",       "sip:",        "sips:",        "tftp:",
        "btspp://",   "btl2cap://",  "btgoep://",    "tcpobex://",
        "irdaobex://", "file://",    "urn:epc:id:",  "urn:epc:tag:",
        "urn:epc:pat:", "urn:epc:raw:", "urn:epc:",   "urn:nfc:",
    };
    if (payload.empty()) return std::string();
    std::string out;
    if (payload[0] < sizeof(prefixes) / sizeof(prefixes[0]))
        out = prefixes[payload[0]];
    out.append(payload.begin() + 1, payload.end());
    return out;
}

} // namespace ndef
