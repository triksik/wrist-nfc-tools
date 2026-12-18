/*
 * Host tests for the std-only NDEF codec + Type 4 tag logic.
 *
 * Build & run (from asteroid/):
 *   g++ -std=c++17 -Wall -Wextra -Isrc \
 *       src/ndefcodec.cpp src/type4tag.cpp \
 *       tests/test_ndefcodec.cpp -o /tmp/test_ndefcodec \
 *       && /tmp/test_ndefcodec
 */
#include "ndefcodec.h"
#include "type4tag.h"

#include <cstdio>
#include <string>

static int failures = 0;

static void check(bool ok, const char *what)
{
    std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) failures++;
}

static void checkHex(const ndef::Bytes &got, const std::string &wantHex,
                     const char *what)
{
    const std::string gotHex = ndef::toHex(got);
    if (gotHex != wantHex)
        std::printf("     got  %s\n     want %s\n", gotHex.c_str(),
                    wantHex.c_str());
    check(gotHex == wantHex, what);
}

int main()
{
    // --- profile records (SPEC table) ---
    // URI: D1 01 <len> 'U' 00 <uri>
    checkHex(ndef::encodeProfile("url", "https://example.org", ""),
             "D10114550068747470733A2F2F6578616D706C652E6F7267",
             "url record bytes");
    // Text: D1 01 08 'T' 02 'e' 'n' "Hello"
    checkHex(ndef::encodeProfile("text", "Hello", ""),
             "D101085402656E48656C6C6F", "text record bytes");
    checkHex(ndef::encodeProfile("phone", "+390000000000", ""),
             ndef::toHex(ndef::uriRecord("tel:+390000000000")),
             "phone is tel: URI");
    checkHex(ndef::encodeProfile("sms", "123", "hi"),
             ndef::toHex(ndef::uriRecord("sms:123?body=hi")),
             "sms with body");
    checkHex(ndef::encodeProfile("sms", "123", ""),
             ndef::toHex(ndef::uriRecord("sms:123")), "sms without body");
    checkHex(ndef::encodeProfile("geo", "45.46,9.19", ""),
             ndef::toHex(ndef::uriRecord("geo:45.46,9.19")), "geo URI");
    check(ndef::encodeProfile("nope", "x", "").empty(),
          "unknown kind encodes empty");
    check(ndef::encodeProfile("custom", "ZZ", "").empty(),
          "invalid custom hex encodes empty");
    checkHex(ndef::encodeProfile("custom", "d1 01:00", ""), "D10100",
             "custom hex verbatim, separators ignored");

    // Wi-Fi WSC payload: Version TLV, Credential { SSID,
    // AuthType WPA2-PSK 0x0020, Encryption AES 0x0008, key }.
    const ndef::Bytes wifi = ndef::wifiPayload("HomeNet", "secret123");
    checkHex(wifi,
             "104A000110"                       // Version 1.0
             "100E0024"                         // Credential, 36 bytes
             "10450007" "486F6D654E6574"        // SSID "HomeNet"
             "10030002" "0020"                  // AuthType WPA2-PSK
             "100F0002" "0008"                  // EncryptionType AES
             "10270009" "736563726574313233",   // NetworkKey
             "wifi WSC payload bytes");
    const ndef::Bytes open = ndef::wifiPayload("Cafe", "");
    checkHex(open,
             "104A000110"
             "100E0014"
             "10450004" "43616665"
             "10030002" "0001"                  // Open
             "100F0002" "0001",                 // None, no key
             "open wifi WSC payload bytes");
    const ndef::Bytes wifiRec =
        ndef::encodeProfile("wifi", "HomeNet", "secret123");
    check(wifiRec.size() > 4 && wifiRec[0] == 0xD2,
          "wifi record is MIME (TNF 2, MB+ME+SR)");

    // Long payload switches to 4-byte length (no SR bit).
    const ndef::Bytes big = ndef::textRecord(std::string(300, 'a'));
    check(big[0] == 0xC1 && big[2] == 0 && big[3] == 0
              && big[4] == 0x01 && big[5] == 0x2F,
          "long record length form");

    // --- TLV wrap ---
    checkHex(ndef::tlvWrap(ndef::Bytes{0xD0, 0x00, 0x00}), "0303D00000FE",
             "short TLV");
    checkHex(ndef::tlvWrap(ndef::Bytes()), "0300FE", "empty TLV (erase)");
    const ndef::Bytes longMsg(300, 0xAB);
    const ndef::Bytes longTlv = ndef::tlvWrap(longMsg);
    check(longTlv.size() == 305 && longTlv[0] == 0x03
              && longTlv[1] == 0xFF && longTlv[2] == 0x01
              && longTlv[3] == 0x2C && longTlv.back() == 0xFE,
          "3-byte TLV length form");
    const ndef::Bytes edgeTlv = ndef::tlvWrap(ndef::Bytes(254, 0x01));
    check(edgeTlv.size() == 257 && edgeTlv[1] == 254,
          "254-byte message keeps short TLV length");
    const ndef::Bytes edge2Tlv = ndef::tlvWrap(ndef::Bytes(255, 0x01));
    check(edge2Tlv.size() == 260 && edge2Tlv[1] == 0xFF,
          "255-byte message uses long TLV length");

    // --- hex + URI decode ---
    ndef::Bytes round;
    check(ndef::fromHex("00ff10", round)
              && ndef::toHex(round) == "00FF10",
          "hex roundtrip");
    check(!ndef::fromHex("0", round), "odd hex rejected");
    check(ndef::decodeUriPayload(ndef::Bytes{0x04, 'e', 'x', '.', 'o'})
              == "https://ex.o",
          "URI prefix expansion");

    // --- Type 4 tag APDUs ---
    Type4Tag tag;
    tag.setNdef(ndef::encodeProfile("url", "https://example.org", ""));
    auto sw = [](const Type4Tag::Response &r) {
        return (r.sw1 << 8) | r.sw2;
    };
    check(sw(tag.process(0x00, 0xA4, 0x04, 0x00,
                         {0xD2, 0x76, 0x00, 0x00, 0x85, 0x01, 0x01}, 0))
              == 0x9000,
          "SELECT NDEF AID");
    check(sw(tag.process(0x00, 0xA4, 0x04, 0x00, {0x01, 0x02}, 0))
              == 0x6A82,
          "SELECT unknown AID -> 6A82");
    check(sw(tag.process(0x00, 0xA4, 0x00, 0x0C, {0xE1, 0x03}, 0))
              == 0x9000,
          "SELECT CC file");
    const Type4Tag::Response cc =
        tag.process(0x00, 0xB0, 0x00, 0x00, {}, 15);
    checkHex(cc.data, "000F2000FF00FF0406E1040FFF0000",
             "CC contents (NDEF file E104, max 0x0FFF)");
    check(sw(tag.process(0x00, 0xA4, 0x00, 0x0C, {0xE1, 0x04}, 0))
              == 0x9000,
          "SELECT NDEF file");
    const Type4Tag::Response head =
        tag.process(0x00, 0xB0, 0x00, 0x00, {}, 2);
    checkHex(head.data, "0018", "NLEN first");
    const Type4Tag::Response slice =
        tag.process(0x00, 0xB0, 0x00, 0x02, {}, 4);
    checkHex(slice.data, "D1011455", "READ BINARY slicing");
    check(sw(tag.process(0x00, 0xB0, 0x7F, 0xFF, {}, 2)) == 0x6B00,
          "READ out of range -> 6B00");
    check(sw(tag.process(0x00, 0xFF, 0x00, 0x00, {}, 0)) == 0x6D00,
          "unknown INS -> 6D00");
    check(sw(tag.process(0x80, 0xB0, 0x00, 0x00, {}, 0)) == 0x6E00,
          "unknown CLA -> 6E00");

    // Learn mode: UPDATE BINARY a new message in two chunks.
    const ndef::Bytes learned =
        ndef::encodeProfile("text", "Learned!", "");
    ndef::Bytes file;
    file.push_back(0);
    file.push_back(static_cast<uint8_t>(learned.size()));
    file.insert(file.end(), learned.begin(), learned.end());
    check(sw(tag.process(0x00, 0xD6, 0x00, 0x00,
                         ndef::Bytes(file.begin(), file.begin() + 5), 0))
              == 0x9000,
          "UPDATE BINARY chunk 1");
    ndef::Bytes got;
    check(!tag.takeLearned(got), "not learned before complete");
    check(sw(tag.process(0x00, 0xD6, 0x00, 0x05,
                         ndef::Bytes(file.begin() + 5, file.end()), 0))
              == 0x9000,
          "UPDATE BINARY chunk 2");
    check(tag.takeLearned(got) && got == learned,
          "learned message captured complete");
    check(tag.ndef() == learned, "learned message becomes active");

    std::printf(failures ? "\n%d FAILURE(S)\n" : "\nall tests passed\n",
                failures);
    return failures ? 1 : 0;
}
