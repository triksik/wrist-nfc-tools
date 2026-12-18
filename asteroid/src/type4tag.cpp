#include "type4tag.h"

#include <algorithm>

namespace {

// NDEF Tag Application AID.
const ndef::Bytes kAid = {0xD2, 0x76, 0x00, 0x00, 0x85, 0x01, 0x01};
// Capability Container: CCLEN 000F, mapping version 2.0,
// MLe = MLc = 00FF, NDEF file control TLV: 04 06 E104 0FFF 00 00
// (file E104, max size 0x0FFF, read/write access granted).
const ndef::Bytes kCapabilityContainer = {
    0x00, 0x0F, 0x20, 0x00, 0xFF, 0x00, 0xFF, 0x04,
    0x06, 0xE1, 0x04, 0x0F, 0xFF, 0x00, 0x00,
};

Type4Tag::Response status(uint8_t sw1, uint8_t sw2)
{
    Type4Tag::Response r;
    r.sw1 = sw1;
    r.sw2 = sw2;
    return r;
}

} // namespace

void Type4Tag::setNdef(const ndef::Bytes &message)
{
    m_ndef = message;
    if (m_ndef.size() > kMaxNdefSize)
        m_ndef.resize(kMaxNdefSize);
}

void Type4Tag::reset()
{
    m_selected = Selected::None;
    m_learnBuffer.clear();
}

bool Type4Tag::takeLearned(ndef::Bytes &out)
{
    if (!m_hasLearned) return false;
    out = m_learned;
    m_learned.clear();
    m_hasLearned = false;
    return true;
}

Type4Tag::Response Type4Tag::process(uint8_t cla, uint8_t ins, uint8_t p1,
                                     uint8_t p2, const ndef::Bytes &data,
                                     uint32_t le)
{
    if (cla != 0x00)
        return status(0x6E, 0x00); // CLA not supported
    switch (ins) {
    case 0xA4: // SELECT
        return select(p1, p2, data);
    case 0xB0: // READ BINARY
        return readBinary(p1, p2, le);
    case 0xD6: // UPDATE BINARY
        return updateBinary(p1, p2, data);
    default:
        return status(0x6D, 0x00); // INS not supported
    }
}

Type4Tag::Response Type4Tag::select(uint8_t p1, uint8_t /*p2*/,
                                    const ndef::Bytes &data)
{
    if (p1 == 0x04) { // select by AID
        if (data.empty())
            return status(0x67, 0x00); // wrong length
        if (data != kAid)
            return status(0x6A, 0x82); // application not found
        m_selected = Selected::Application;
        m_learnBuffer.clear();
        return status(0x90, 0x00);
    }
    if (p1 == 0x00) { // select file by ID
        if (data.size() != 2)
            return status(0x67, 0x00);
        if (data[0] == 0xE1 && data[1] == 0x03) {
            m_selected = Selected::CapabilityContainer;
            return status(0x90, 0x00);
        }
        if (data[0] == 0xE1 && data[1] == 0x04) {
            m_selected = Selected::NdefFile;
            return status(0x90, 0x00);
        }
        return status(0x6A, 0x82); // file not found
    }
    return status(0x6A, 0x86); // incorrect P1/P2
}

Type4Tag::Response Type4Tag::readBinary(uint8_t p1, uint8_t p2, uint32_t le)
{
    ndef::Bytes content;
    if (m_selected == Selected::CapabilityContainer) {
        content = kCapabilityContainer;
    } else if (m_selected == Selected::NdefFile) {
        content.push_back(static_cast<uint8_t>(m_ndef.size() >> 8));
        content.push_back(static_cast<uint8_t>(m_ndef.size() & 0xFF));
        content.insert(content.end(), m_ndef.begin(), m_ndef.end());
    } else {
        return status(0x6A, 0x82); // no file selected
    }

    const size_t offset = (static_cast<size_t>(p1) << 8) | p2;
    if (offset > content.size())
        return status(0x6B, 0x00); // offset outside file
    // Le 0 means 256 in short APDUs; nfcd passes what the reader
    // sent. Either way, never return more than remains.
    size_t length = (le == 0) ? 256 : le;
    length = std::min(length, content.size() - offset);

    Response r;
    r.data.assign(content.begin() + offset,
                  content.begin() + offset + length);
    return r;
}

Type4Tag::Response Type4Tag::updateBinary(uint8_t p1, uint8_t p2,
                                          const ndef::Bytes &data)
{
    if (m_selected != Selected::NdefFile)
        return status(0x6A, 0x82); // no NDEF file selected
    if (data.empty())
        return status(0x67, 0x00);

    const size_t offset = (static_cast<size_t>(p1) << 8) | p2;
    if (offset + data.size() > kMaxNdefSize + 2)
        return status(0x6B, 0x00);

    if (m_learnBuffer.size() < offset + data.size())
        m_learnBuffer.resize(offset + data.size(), 0);
    std::copy(data.begin(), data.end(), m_learnBuffer.begin() + offset);

    // Complete once NLEN is known and that many bytes arrived.
    if (m_learnBuffer.size() >= 2) {
        const size_t nlen = (static_cast<size_t>(m_learnBuffer[0]) << 8)
                            | m_learnBuffer[1];
        if (nlen > 0 && nlen <= kMaxNdefSize
            && m_learnBuffer.size() >= 2 + nlen) {
            m_learned.assign(m_learnBuffer.begin() + 2,
                             m_learnBuffer.begin() + 2 + nlen);
            m_hasLearned = true;
            m_ndef = m_learned;
            m_learnBuffer.clear();
        }
    }
    return status(0x90, 0x00);
}
