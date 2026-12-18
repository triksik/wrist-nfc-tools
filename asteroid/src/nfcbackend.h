/*
 * NfcBackend: nfcd D-Bus client for Wrist NFC Tools.
 *
 * Talks to Sailfish nfcd on the system bus
 * (org.sailfishos.nfc.daemon at /, interfaces per
 * research/nfcd/plugins/dbus_service/*.xml) and registers a
 * Type 4 NDEF host app (org.sailfishos.nfc.LocalHostApp) for
 * watch-as-tag card emulation. See ../../SPEC.md.
 *
 * Every D-Bus call is async; every failure lands in statusText /
 * diagnostics in plain words. Nothing here assumes NFC hardware
 * works: on most AsteroidOS watches it does not, and the
 * diagnostics page is expected to say so.
 */
#pragma once

#include "ndefcodec.h"
#include "type4tag.h"

#include <QDBusConnection>
#include <QDBusMessage>
#include <QDBusObjectPath>
#include <QDBusVirtualObject>
#include <QObject>
#include <QString>
#include <QStringList>

#include <functional>

class NfcBackend;

// The LocalHostApp object nfcd calls back into for card
// emulation APDUs. Implemented in nfcbackend.cpp.
class HostAppObject : public QDBusVirtualObject {
public:
    explicit HostAppObject(NfcBackend *backend) : m_backend(backend) {}
    QString introspect(const QString &path) const override;
    bool handleMessage(const QDBusMessage &message,
                       const QDBusConnection &connection) override;

private:
    NfcBackend *m_backend;
};

class NfcBackend : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool daemonPresent READ daemonPresent NOTIFY changed)
    Q_PROPERTY(bool adapterPresent READ adapterPresent NOTIFY changed)
    Q_PROPERTY(bool enabled READ enabled NOTIFY changed)
    Q_PROPERTY(bool powered READ powered NOTIFY changed)
    Q_PROPERTY(int supportedModes READ supportedModes NOTIFY changed)
    Q_PROPERTY(int mode READ mode NOTIFY changed)
    Q_PROPERTY(bool readerOn READ readerOn NOTIFY changed)
    Q_PROPERTY(bool cardEmulationOn READ cardEmulationOn NOTIFY changed)
    Q_PROPERTY(bool tagPresent READ tagPresent NOTIFY changed)
    Q_PROPERTY(QString statusText READ statusText NOTIFY changed)
    Q_PROPERTY(QStringList diagnostics READ diagnostics NOTIFY changed)
    Q_PROPERTY(QString lastTagSummary READ lastTagSummary NOTIFY changed)
    Q_PROPERTY(QString dumpText READ dumpText NOTIFY changed)
    Q_PROPERTY(QString dumpHex READ dumpHex NOTIFY changed)
    Q_PROPERTY(bool tagIsType2 READ tagIsType2 NOTIFY changed)
    Q_PROPERTY(bool tagIsMifareClassic READ tagIsMifareClassic
                   NOTIFY changed)
    Q_PROPERTY(QStringList apduLog READ apduLog NOTIFY changed)
    Q_PROPERTY(QString lastTagUid READ lastTagUid NOTIFY changed)
    Q_PROPERTY(QString chipGuess READ chipGuess NOTIFY changed)
    Q_PROPERTY(int lastTagMemoryBytes READ lastTagMemoryBytes
                   NOTIFY changed)

public:
    explicit NfcBackend(QObject *parent = nullptr);
    ~NfcBackend() override;

    bool daemonPresent() const { return m_daemonPresent; }
    bool adapterPresent() const { return m_adapterPresent; }
    bool enabled() const { return m_enabled; }
    bool powered() const { return m_powered; }
    int supportedModes() const { return m_supportedModes; }
    int mode() const { return m_mode; }
    bool readerOn() const { return m_readerWanted; }
    bool cardEmulationOn() const { return m_ceWanted; }
    bool tagPresent() const { return m_tagPresent; }
    QString statusText() const { return m_statusText; }
    QStringList diagnostics() const { return m_diagnostics; }
    QString lastTagSummary() const { return m_lastTagSummary; }
    QString dumpText() const { return m_dumpText; }
    QString dumpHex() const { return m_dumpHex; }
    bool tagIsType2() const;
    bool tagIsMifareClassic() const { return m_mifareClassic; }
    QStringList apduLog() const { return m_apduLog; }
    QString lastTagUid() const { return m_lastTagUid; }
    QString chipGuess() const { return m_chipGuess; }
    int lastTagMemoryBytes() const { return m_lastTagMemoryBytes; }

    Q_INVOKABLE void refresh();
    Q_INVOKABLE void startDaemon();
    Q_INVOKABLE void setReaderMode(bool on);
    Q_INVOKABLE void setCardEmulation(bool on);
    // Active profile NDEF message (hex) used for card emulation
    // and for writeActiveToTag().
    Q_INVOKABLE void setActiveNdefHex(const QString &hex);
    Q_INVOKABLE void writeActiveToTag();
    Q_INVOKABLE void eraseTag();
    // Profile kind/value/extra -> NDEF message hex, via the
    // shared std-only codec (empty string on bad input).
    Q_INVOKABLE QString encodeProfile(const QString &kind,
                                      const QString &value,
                                      const QString &extra) const;

    // --- v0.2 crypto/tools (nfccrypto, OpenSSL EVP) ---
    // Secret record payload hex for plaintext+password
    // (fresh salt/nonce); empty on failure.
    Q_INVOKABLE QString encryptSecretPayloadHex(
        const QString &plaintext, const QString &password) const;
    // {ok, text, error}: wrong password -> ok=false, plain
    // error, no partial plaintext.
    Q_INVOKABLE QVariantMap decryptSecretPayloadHex(
        const QString &payloadHex, const QString &password) const;
    // Secret payload hex inside an NDEF message, else "".
    Q_INVOKABLE QString secretPayloadInNdef(
        const QString &ndefHex) const;
    Q_INVOKABLE QString pinHash(const QString &pin) const;
    Q_INVOKABLE bool pinVerify(const QString &pin,
                               const QString &stored) const;
    Q_INVOKABLE QString totpCode(const QString &base32Secret) const;
    Q_INVOKABLE int totpSecondsLeft() const;
    Q_INVOKABLE QString generatePassword(int length, bool lower,
                                         bool upper, bool digits,
                                         bool symbols) const;
    Q_INVOKABLE int randomBelow(int bound) const;

    // --- v0.2 tag toolbox (nfcd Tag.Transceive / TagType2) ---
    Q_INVOKABLE void dumpTag();          // -> dumpText/dumpHex
    Q_INVOKABLE void writeClone(const QString &dumpHex);
    Q_INVOKABLE void formatTag();        // zero user pages
    Q_INVOKABLE void setTagPassword(const QString &password,
                                    const QString &pack);
    Q_INVOKABLE void removeTagPassword(const QString &password);
    Q_INVOKABLE void authenticateTag(const QString &password,
                                     const QString &pack);
    // NTAG password dictionary: tries candidates via
    // PWD_AUTH, emits dictProgress; stops at PACK match.
    Q_INVOKABLE void ntagDictionary(const QStringList &candidates,
                                    const QString &pack);
    Q_INVOKABLE void clearApduLog();
    // Saved-tag library serialization (tested C++ format).
    Q_INVOKABLE QString makeSavedTagLine(const QString &name,
        const QString &uid, const QString &type,
        const QString &ndefHex, const QString &dumpHex,
        bool favorite) const;
    Q_INVOKABLE QVariantMap parseSavedTagLine(
        const QString &line) const;
    Q_INVOKABLE QString identifyChip(int uidLen, int memoryBytes,
                                     int selRes) const;

signals:
    void changed();
    // A phone wrote a complete NDEF message to the emulated tag.
    void learnedTag(const QString &ndefHex);
    // A real tag was read; raw NDEF message hex for save-as-profile.
    void tagRead(const QString &ndefHex);
    // A phone selected our emulated tag (once per tap session).
    // Counter/fortune profiles advance on this.
    void ceTap();
    // Toolbox action finished: action name, success, detail.
    void toolboxResult(const QString &action, bool ok,
                       const QString &detail);
    void dictProgress(int tried, int total,
                      const QString &foundPassword);

private:
    friend class HostAppObject;

    using ReplyHandler = std::function<void(const QDBusMessage &)>;
    void callAsync(const QString &service, const QString &path,
                   const QString &interface, const QString &method,
                   const QVariantList &args, ReplyHandler handler);
    void daemonCall(const QString &method, const QVariantList &args,
                    ReplyHandler handler);

    void setStatus(const QString &text);
    void rebuildDiagnostics();
    void refreshAdapter(const QString &adapterPath);
    void connectAdapterSignals(const QString &adapterPath);
    void readTag(const QString &tagPath);
    // Sequential Transceive chain; stops at first error.
    void transceiveChain(const QList<QByteArray> &cmds, int index,
                         std::function<void(bool, const QString &,
                                            const QByteArray &)> done);
    void readAllPages(
        std::function<void(bool, const QString &, const QByteArray &)>
            done);
    bool toolboxReady(const QString &action);
    void writeToTag(const ndef::Bytes &tlv, const QString &what);
    void requestMode(bool reader, bool on);
    void releaseModeRequest(quint32 &requestId);

    // Called by HostAppObject.
    Type4Tag::Response processApdu(quint8 cla, quint8 ins, quint8 p1,
                                   quint8 p2, const ndef::Bytes &data,
                                   quint32 le);
    void hostReset();

    QDBusConnection m_bus;
    HostAppObject *m_hostApp = nullptr;
    Type4Tag m_tag;
    ndef::Bytes m_activeNdef;

    bool m_daemonPresent = false;
    bool m_adapterPresent = false;
    bool m_enabled = false;
    bool m_powered = false;
    int m_supportedModes = 0;
    int m_mode = 0;
    int m_daemonVersion = -1;
    int m_interfaceVersion = -1;
    QString m_statusText;
    QStringList m_diagnostics;
    QString m_lastTagSummary;
    QString m_dumpText;
    QString m_dumpHex;
    bool m_tagPresent = false;
    bool m_mifareClassic = false;
    bool m_ceTapSignalled = false;
    QStringList m_apduLog;
    QString m_lastTagUid;
    QString m_chipGuess;
    int m_lastTagMemoryBytes = 0;
    quint8 m_lastSelRes = 0;
    void dictStep(const QStringList &candidates,
                  const QString &pack, int index);

    QString m_adapterPath;
    QString m_tagPath;
    QStringList m_tagInterfaces;
    bool m_daemonSignalsConnected = false;
    QString m_signalsAdapterPath;

    bool m_readerWanted = false;
    bool m_ceWanted = false;
    bool m_ceRegistered = false;
    quint32 m_readerRequestId = 0;
    quint32 m_ceRequestId = 0;

private slots:
    void onAdaptersChanged(const QList<QDBusObjectPath> &adapters);
    void onModeChanged(quint32 mode);
    void onTagsChanged(const QList<QDBusObjectPath> &tags);
    void onEnabledChanged(bool enabled);
    void onPoweredChanged(bool powered);
};
