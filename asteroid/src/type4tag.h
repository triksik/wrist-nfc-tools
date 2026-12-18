/*
 * NFC Forum Type 4 tag emulation logic (see ../../SPEC.md),
 * std-only so it is host-tested with the NDEF codec.
 *
 * The platform layer (nfcd LocalHostApp on AsteroidOS) feeds
 * ISO 7816 APDUs in and returns data + SW1/SW2. UPDATE BINARY
 * writes are captured ("learn mode"): once NLEN and that many
 * message bytes have arrived, the message is handed back via
 * takeLearned() so the app can store it as a custom profile.
 */
#pragma once

#include "ndefcodec.h"

#include <cstdint>

class Type4Tag {
public:
    struct Response {
        ndef::Bytes data;
        uint8_t sw1 = 0x90;
        uint8_t sw2 = 0x00;
    };

    // Capability Container declares a 0x0FFF-byte NDEF file, so
    // messages are capped at 4093 bytes (NLEN takes 2).
    static constexpr size_t kMaxNdefSize = 4093;

    void setNdef(const ndef::Bytes &message);
    const ndef::Bytes &ndef() const { return m_ndef; }

    // Back to power-on state (no file selected, learn buffer
    // cleared). Called on host Start/Restart/Deselect.
    void reset();

    Response process(uint8_t cla, uint8_t ins, uint8_t p1, uint8_t p2,
                     const ndef::Bytes &data, uint32_t le);

    // True (once) after a complete learned message arrived.
    bool takeLearned(ndef::Bytes &out);

private:
    enum class Selected { None, Application, CapabilityContainer, NdefFile };

    Response select(uint8_t p1, uint8_t p2, const ndef::Bytes &data);
    Response readBinary(uint8_t p1, uint8_t p2, uint32_t le);
    Response updateBinary(uint8_t p1, uint8_t p2, const ndef::Bytes &data);

    ndef::Bytes m_ndef;
    ndef::Bytes m_learnBuffer;
    ndef::Bytes m_learned;
    bool m_hasLearned = false;
    Selected m_selected = Selected::None;
};
