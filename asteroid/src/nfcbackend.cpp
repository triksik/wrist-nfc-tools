#include "nfcbackend.h"

#include <QDBusArgument>
#include <QDBusPendingCall>
#include <QDBusPendingCallWatcher>
#include <QTimer>
#include <QDBusError>
#include <QMap>

#include <memory>

namespace {

const QString kDaemonService = QStringLiteral("org.sailfishos.nfc.daemon");
const QString kDaemonInterface = QStringLiteral("org.sailfishos.nfc.Daemon");
const QString kAdapterInterface = QStringLiteral("org.sailfishos.nfc.Adapter");
const QString kTagInterface = QStringLiteral("org.sailfishos.nfc.Tag");
const QString kTagType2Interface =
    QStringLiteral("org.sailfishos.nfc.TagType2");
const QString kNdefInterface = QStringLiteral("org.sailfishos.nfc.NDEF");
const QString kHostAppInterface =
    QStringLiteral("org.sailfishos.nfc.LocalHostApp");
const QString kHostAppPath = QStringLiteral("/org/asteroid/nfctools/hostapp");

// nfcd mode bits (org.sailfishos.nfc.Daemon.xml).
constexpr quint32 kModeReaderWriter = 0x02;
constexpr quint32 kModeCardEmulation = 0x08;

// NDEF Tag Application AID for RegisterLocalHostApp.
const QByteArray kNdefAid = QByteArray::fromHex("D2760000850101");

QString modeNames(int mode)
{
    QStringList names;
    if (mode & 0x01) names << QStringLiteral("P2P initiator");
    if (mode & 0x02) names << QStringLiteral("reader/writer");
    if (mode & 0x04) names << QStringLiteral("P2P target");
    if (mode & 0x08) names << QStringLiteral("card emulation");
    return names.isEmpty() ? QStringLiteral("none") : names.join(", ");
}

QString yesNo(bool v)
{
    return v ? QStringLiteral("yes") : QStringLiteral("no");
}

QString errorText(const QDBusMessage &reply)
{
    return reply.errorName() + QStringLiteral(": ") + reply.errorMessage();
}

ndef::Bytes toBytes(const QByteArray &ba)
{
    return ndef::Bytes(ba.begin(), ba.end());
}

QByteArray toByteArray(const ndef::Bytes &b)
{
    return QByteArray(reinterpret_cast<const char *>(b.data()),
                      static_cast<int>(b.size()));
}

QString hexOf(const QByteArray &ba)
{
    return QString::fromStdString(ndef::toHex(toBytes(ba)));
}

// Human line for one NDEF record (tnf/type/payload from
// org.sailfishos.nfc.NDEF GetAll).
QString describeRecord(quint32 tnf, const QByteArray &type,
                       const QByteArray &payload)
{
    const QString typeStr = QString::fromLatin1(type);
    if (tnf == 1 && typeStr == QStringLiteral("U")) {
        return QStringLiteral("Link: ")
            + QString::fromStdString(
                  ndef::decodeUriPayload(toBytes(payload)));
    }
    if (tnf == 1 && typeStr == QStringLiteral("T")
        && !payload.isEmpty()) {
        const int langLen = payload[0] & 0x3F;
        const bool utf16 = payload[0] & 0x80;
        const QByteArray text = payload.mid(1 + langLen);
        return QStringLiteral("Text: ")
            + (utf16 ? QString::fromUtf16(
                           reinterpret_cast<const char16_t *>(
                               text.constData()),
                           text.size() / 2)
                     : QString::fromUtf8(text));
    }
    if (tnf == 2 && typeStr == QStringLiteral("application/vnd.wfa.wsc")) {
        // Pull the SSID (WSC attribute 0x1045) out if present.
        for (int i = 0; i + 4 <= payload.size();) {
            const int attr = (quint8(payload[i]) << 8) | quint8(payload[i + 1]);
            const int len = (quint8(payload[i + 2]) << 8)
                            | quint8(payload[i + 3]);
            if (i + 4 + len > payload.size()) break;
            if (attr == 0x1045)
                return QStringLiteral("Wi-Fi network: ")
                    + QString::fromUtf8(payload.mid(i + 4, len));
            if (attr == 0x100E) { // Credential: descend into it
                i += 4;
                continue;
            }
            i += 4 + len;
        }
        return QStringLiteral("Wi-Fi configuration");
    }
    if (tnf == 2) {
        return typeStr + QStringLiteral(": ")
            + QString::fromUtf8(payload.left(120));
    }
    return QStringLiteral("Record (TNF %1, type %2, %3 bytes)")
        .arg(tnf)
        .arg(typeStr.isEmpty() ? QStringLiteral("-") : typeStr)
        .arg(payload.size());
}

} // namespace

NfcBackend::NfcBackend(QObject *parent)
    : QObject(parent)
    , m_bus(QDBusConnection::systemBus())
    , m_hostApp(new HostAppObject(this))
{
    m_statusText = QStringLiteral("Not checked yet.");
    if (m_bus.isConnected()) {
        // Our LocalHostApp object must exist on the bus before
        // nfcd can call it; registering the object is harmless
        // until RegisterLocalHostApp is called.
        m_bus.registerVirtualObject(kHostAppPath, m_hostApp);
        m_bus.connect(kDaemonService, QStringLiteral("/"), kDaemonInterface,
                      QStringLiteral("AdaptersChanged"), this,
                      SLOT(onAdaptersChanged(QList<QDBusObjectPath>)));
        m_bus.connect(kDaemonService, QStringLiteral("/"), kDaemonInterface,
                      QStringLiteral("ModeChanged"), this,
                      SLOT(onModeChanged(quint32)));
        m_daemonSignalsConnected = true;
    }
    rebuildDiagnostics();
    // First check once the UI is up.
    QTimer::singleShot(0, this, &NfcBackend::refresh);
}

NfcBackend::~NfcBackend()
{
    // Best effort: hand modes back and unregister. These are
    // fire-and-forget; nfcd also drops everything when our bus
    // connection closes.
    if (m_ceRegistered) {
        QDBusMessage msg = QDBusMessage::createMethodCall(
            kDaemonService, QStringLiteral("/"), kDaemonInterface,
            QStringLiteral("UnregisterLocalHostApp"));
        msg << QVariant::fromValue(QDBusObjectPath(kHostAppPath));
        m_bus.asyncCall(msg);
    }
    releaseModeRequest(m_readerRequestId);
    releaseModeRequest(m_ceRequestId);
    if (m_bus.isConnected())
        m_bus.unregisterObject(kHostAppPath);
    delete m_hostApp;
}

void NfcBackend::callAsync(const QString &service, const QString &path,
                           const QString &interface, const QString &method,
                           const QVariantList &args, ReplyHandler handler)
{
    if (!m_bus.isConnected()) {
        QDBusMessage err = QDBusMessage::createError(
            QStringLiteral("org.asteroid.nfctools.NoBus"),
            QStringLiteral("No system bus connection"));
        handler(err);
        return;
    }
    QDBusMessage msg =
        QDBusMessage::createMethodCall(service, path, interface, method);
    msg.setArguments(args);
    auto *watcher = new QDBusPendingCallWatcher(
        m_bus.asyncCall(msg, 5000), this);
    connect(watcher, &QDBusPendingCallWatcher::finished, this,
            [watcher, handler](QDBusPendingCallWatcher *w) {
                handler(w->reply());
                watcher->deleteLater();
            });
}

void NfcBackend::daemonCall(const QString &method, const QVariantList &args,
                            ReplyHandler handler)
{
    callAsync(kDaemonService, QStringLiteral("/"), kDaemonInterface, method,
              args, std::move(handler));
}

void NfcBackend::setStatus(const QString &text)
{
    m_statusText = text;
    rebuildDiagnostics();
    emit changed();
}

void NfcBackend::rebuildDiagnostics()
{
    QStringList lines;
    lines << QStringLiteral("System bus: ")
                 + (m_bus.isConnected() ? QStringLiteral("connected")
                                        : QStringLiteral("NOT connected"));
    lines << QStringLiteral("nfcd daemon: ")
                 + (m_daemonPresent
                        ? QStringLiteral("running")
                        : QStringLiteral("not running (service is "
                                         "disabled by default)"));
    if (m_daemonPresent && m_daemonVersion >= 0)
        lines << QStringLiteral("nfcd version code: %1, interface "
                                "version: %2")
                     .arg(m_daemonVersion)
                     .arg(m_interfaceVersion);
    lines << QStringLiteral("NFC adapter: ")
                 + (m_adapterPresent
                        ? m_adapterPath
                        : QStringLiteral("none reported by nfcd"));
    if (m_adapterPresent) {
        lines << QStringLiteral("Adapter enabled: ") + yesNo(m_enabled);
        lines << QStringLiteral("Adapter powered: ") + yesNo(m_powered);
        lines << QStringLiteral("Supported modes: ")
                     + modeNames(m_supportedModes);
        lines << QStringLiteral("Current mode: ") + modeNames(m_mode);
    }
    lines << QStringLiteral("Reader requested by this app: ")
                 + yesNo(m_readerWanted);
    lines << QStringLiteral("Card emulation requested: ")
                 + yesNo(m_ceWanted)
                 + (m_ceRegistered ? QStringLiteral(" (registered)")
                                   : QString());
    lines << QStringLiteral("Tag present: ") + yesNo(m_tagPresent);
    lines << QStringLiteral("Active profile: %1 NDEF bytes")
                 .arg(m_activeNdef.size());
    m_diagnostics = lines;
}

void NfcBackend::refresh()
{
    if (!m_bus.isConnected()) {
        m_daemonPresent = false;
        setStatus(QStringLiteral(
            "No system bus connection, so NFC cannot be checked."));
        return;
    }
    // GetAll3 (interface v3, nfcd 1.1+): version, adapters,
    // daemon_version, mode. Fall back to GetAll on older nfcd.
    daemonCall(QStringLiteral("GetAll3"), {},
               [this](const QDBusMessage &reply) {
        if (reply.type() == QDBusMessage::ErrorMessage) {
            daemonCall(QStringLiteral("GetAll"), {},
                       [this](const QDBusMessage &fallback) {
                if (fallback.type() == QDBusMessage::ErrorMessage) {
                    m_daemonPresent = false;
                    m_adapterPresent = false;
                    m_tagPresent = false;
                    // Short on purpose: this text sits on the
                    // home page above the menu; the raw D-Bus
                    // error made it a wall that pushed the menu
                    // off-screen in the emulator. Diagnostics
                    // carries the detail.
                    setStatus(QStringLiteral(
                        "nfcd is not running (disabled by "
                        "default). See Diagnostics."));
                    return;
                }
                m_daemonPresent = true;
                m_interfaceVersion =
                    fallback.arguments().value(0).toInt();
                const auto adapters = qdbus_cast<QList<QDBusObjectPath>>(
                    fallback.arguments().value(1));
                if (adapters.isEmpty()) {
                    m_adapterPresent = false;
                    setStatus(QStringLiteral(
                        "nfcd is running but reports no NFC "
                        "adapter. On most AsteroidOS watches NFC "
                        "hardware is not working yet."));
                    return;
                }
                refreshAdapter(adapters.first().path());
            });
            return;
        }
        m_daemonPresent = true;
        m_interfaceVersion = reply.arguments().value(0).toInt();
        m_daemonVersion = reply.arguments().value(2).toInt();
        m_mode = static_cast<int>(reply.arguments().value(3).toUInt());
        const auto adapters = qdbus_cast<QList<QDBusObjectPath>>(
            reply.arguments().value(1));
        if (adapters.isEmpty()) {
            m_adapterPresent = false;
            setStatus(QStringLiteral(
                "nfcd is running but reports no NFC adapter. On "
                "most AsteroidOS watches NFC hardware is not "
                "working yet."));
            return;
        }
        refreshAdapter(adapters.first().path());
    });
}

void NfcBackend::refreshAdapter(const QString &adapterPath)
{
    m_adapterPath = adapterPath;
    connectAdapterSignals(adapterPath);
    // Adapter GetAll: version, enabled, powered, supported_modes,
    // mode, target_present, tags.
    callAsync(kDaemonService, adapterPath, kAdapterInterface,
              QStringLiteral("GetAll"), {},
              [this, adapterPath](const QDBusMessage &reply) {
        if (reply.type() == QDBusMessage::ErrorMessage) {
            m_adapterPresent = false;
            setStatus(QStringLiteral("Could not read the NFC "
                                     "adapter state (%1).")
                          .arg(errorText(reply)));
            return;
        }
        m_adapterPresent = true;
        m_enabled = reply.arguments().value(1).toBool();
        m_powered = reply.arguments().value(2).toBool();
        m_supportedModes =
            static_cast<int>(reply.arguments().value(3).toUInt());
        m_mode = static_cast<int>(reply.arguments().value(4).toUInt());
        const auto tags = qdbus_cast<QList<QDBusObjectPath>>(
            reply.arguments().value(6));
        m_tagPresent = !tags.isEmpty();
        if (!m_enabled) {
            setStatus(QStringLiteral(
                "NFC adapter found but disabled in nfcd."));
        } else if (!m_powered) {
            setStatus(QStringLiteral(
                "NFC adapter found but not powered. Turning on "
                "reader or share mode should power it."));
        } else {
            setStatus(QStringLiteral("NFC adapter ready."));
        }
        if (m_tagPresent)
            readTag(tags.first().path());
    });
}

void NfcBackend::connectAdapterSignals(const QString &adapterPath)
{
    if (m_signalsAdapterPath == adapterPath)
        return;
    m_signalsAdapterPath = adapterPath;
    m_bus.connect(kDaemonService, adapterPath, kAdapterInterface,
                  QStringLiteral("TagsChanged"), this,
                  SLOT(onTagsChanged(QList<QDBusObjectPath>)));
    m_bus.connect(kDaemonService, adapterPath, kAdapterInterface,
                  QStringLiteral("EnabledChanged"), this,
                  SLOT(onEnabledChanged(bool)));
    m_bus.connect(kDaemonService, adapterPath, kAdapterInterface,
                  QStringLiteral("PoweredChanged"), this,
                  SLOT(onPoweredChanged(bool)));
    m_bus.connect(kDaemonService, adapterPath, kAdapterInterface,
                  QStringLiteral("ModeChanged"), this,
                  SLOT(onModeChanged(quint32)));
}

void NfcBackend::onAdaptersChanged(const QList<QDBusObjectPath> &adapters)
{
    if (adapters.isEmpty()) {
        m_adapterPresent = false;
        m_tagPresent = false;
        setStatus(QStringLiteral("NFC adapter disappeared."));
    } else {
        m_daemonPresent = true;
        refreshAdapter(adapters.first().path());
    }
}

void NfcBackend::onModeChanged(quint32 mode)
{
    m_mode = static_cast<int>(mode);
    rebuildDiagnostics();
    emit changed();
}

void NfcBackend::onEnabledChanged(bool enabled)
{
    m_enabled = enabled;
    rebuildDiagnostics();
    emit changed();
}

void NfcBackend::onPoweredChanged(bool powered)
{
    m_powered = powered;
    rebuildDiagnostics();
    emit changed();
}

void NfcBackend::onTagsChanged(const QList<QDBusObjectPath> &tags)
{
    m_tagPresent = !tags.isEmpty();
    if (tags.isEmpty()) {
        m_tagPath.clear();
        m_tagInterfaces.clear();
        rebuildDiagnostics();
        emit changed();
        return;
    }
    readTag(tags.first().path());
}

void NfcBackend::startDaemon()
{
    setStatus(QStringLiteral("Asking systemd to start nfcd…"));
    callAsync(QStringLiteral("org.freedesktop.systemd1"),
              QStringLiteral("/org/freedesktop/systemd1"),
              QStringLiteral("org.freedesktop.systemd1.Manager"),
              QStringLiteral("StartUnit"),
              {QStringLiteral("nfcd.service"),
               QStringLiteral("replace")},
              [this](const QDBusMessage &reply) {
        if (reply.type() == QDBusMessage::ErrorMessage) {
            setStatus(QStringLiteral(
                "Could not start nfcd (%1). You can start it "
                "over SSH: systemctl start nfcd")
                          .arg(errorText(reply)));
            return;
        }
        setStatus(QStringLiteral(
            "systemd accepted the nfcd start request; "
            "checking again…"));
        QTimer::singleShot(1000, this, &NfcBackend::refresh);
    });
}

void NfcBackend::releaseModeRequest(quint32 &requestId)
{
    if (requestId == 0)
        return;
    const quint32 id = requestId;
    requestId = 0;
    daemonCall(QStringLiteral("ReleaseMode"), {id},
               [](const QDBusMessage &) {});
}

void NfcBackend::requestMode(bool reader, bool on)
{
    const quint32 bit = reader ? kModeReaderWriter : kModeCardEmulation;
    quint32 &slot = reader ? m_readerRequestId : m_ceRequestId;
    if (!on) {
        releaseModeRequest(slot);
        rebuildDiagnostics();
        emit changed();
        return;
    }
    // RequestMode(enable, disable) -> id. We only ever enable our
    // own bit; disabling other modes is not ours to do.
    daemonCall(QStringLiteral("RequestMode"), {bit, quint32(0)},
               [this, reader](const QDBusMessage &reply) {
        if (reply.type() == QDBusMessage::ErrorMessage) {
            if (reader) m_readerWanted = false;
            else m_ceWanted = false;
            setStatus(QStringLiteral(
                "nfcd refused %1 mode (%2). Is nfcd running "
                "and the adapter enabled?")
                          .arg(reader ? QStringLiteral("reader")
                                      : QStringLiteral("card emulation"),
                               errorText(reply)));
            return;
        }
        const quint32 id = reply.arguments().value(0).toUInt();
        if (reader) {
            m_readerRequestId = id;
            if (!m_readerWanted) // toggled off while in flight
                releaseModeRequest(m_readerRequestId);
            else
                setStatus(QStringLiteral(
                    "Reader on. Hold a tag against the watch."));
        } else {
            m_ceRequestId = id;
            if (!m_ceWanted)
                releaseModeRequest(m_ceRequestId);
        }
        rebuildDiagnostics();
        emit changed();
    });
}

void NfcBackend::setReaderMode(bool on)
{
    if (m_readerWanted == on)
        return;
    m_readerWanted = on;
    if (!m_daemonPresent && on) {
        m_readerWanted = false;
        setStatus(QStringLiteral(
            "nfcd is not running, so reader mode cannot start. "
            "See Diagnostics."));
        return;
    }
    requestMode(true, on);
    if (!on)
        setStatus(QStringLiteral("Reader off."));
}

void NfcBackend::setCardEmulation(bool on)
{
    if (m_ceWanted == on)
        return;
    m_ceWanted = on;
    if (!on) {
        if (m_ceRegistered) {
            m_ceRegistered = false;
            daemonCall(QStringLiteral("UnregisterLocalHostApp"),
                       {QVariant::fromValue(
                           QDBusObjectPath(kHostAppPath))},
                       [](const QDBusMessage &) {});
        }
        requestMode(false, false);
        setStatus(QStringLiteral("Sharing off."));
        return;
    }
    if (!m_daemonPresent) {
        m_ceWanted = false;
        setStatus(QStringLiteral(
            "nfcd is not running, so the watch cannot act as a "
            "tag. See Diagnostics."));
        return;
    }
    // RegisterLocalHostApp(path, name, aid, flags) — interface
    // v4, nfcd 1.2.0+. flags 0x01 = implicit selection allowed.
    daemonCall(QStringLiteral("RegisterLocalHostApp"),
               {QVariant::fromValue(QDBusObjectPath(kHostAppPath)),
                QStringLiteral("Wrist NFC Tools"), kNdefAid, quint32(1)},
               [this](const QDBusMessage &reply) {
        if (reply.type() == QDBusMessage::ErrorMessage) {
            m_ceWanted = false;
            m_ceRegistered = false;
            setStatus(QStringLiteral(
                "Card emulation could not be registered (%1). "
                "It needs nfcd 1.2 or newer; reader features "
                "still work without it.")
                          .arg(errorText(reply)));
            return;
        }
        m_ceRegistered = true;
        if (!m_ceWanted) { // toggled off while in flight
            setCardEmulation(false);
            m_ceWanted = false;
            daemonCall(QStringLiteral("UnregisterLocalHostApp"),
                       {QVariant::fromValue(
                           QDBusObjectPath(kHostAppPath))},
                       [](const QDBusMessage &) {});
            m_ceRegistered = false;
            return;
        }
        setStatus(QStringLiteral(
            "Sharing on. Tap the watch against a phone."));
        rebuildDiagnostics();
        emit changed();
    });
    requestMode(false, true);
}

void NfcBackend::setActiveNdefHex(const QString &hex)
{
    ndef::Bytes bytes;
    if (!ndef::fromHex(hex.toStdString(), bytes)) {
        setStatus(QStringLiteral(
            "Active profile is not valid NDEF hex; keeping the "
            "previous one."));
        return;
    }
    m_activeNdef = bytes;
    m_tag.setNdef(bytes);
    rebuildDiagnostics();
    emit changed();
}

QString NfcBackend::encodeProfile(const QString &kind, const QString &value,
                                  const QString &extra) const
{
    const ndef::Bytes bytes = ndef::encodeProfile(
        kind.toStdString(), value.toStdString(), extra.toStdString());
    return QString::fromStdString(ndef::toHex(bytes));
}

void NfcBackend::writeActiveToTag()
{
    if (m_activeNdef.empty()) {
        setStatus(QStringLiteral(
            "No active profile to write. Pick one first."));
        return;
    }
    writeToTag(ndef::tlvWrap(m_activeNdef),
               QStringLiteral("Wrote the active profile to the tag."));
}

void NfcBackend::eraseTag()
{
    writeToTag(ndef::tlvWrap(ndef::Bytes()),
               QStringLiteral("Tag erased (empty NDEF)."));
}

void NfcBackend::writeToTag(const ndef::Bytes &tlv, const QString &what)
{
    if (m_tagPath.isEmpty() || !m_tagPresent) {
        setStatus(QStringLiteral(
            "No tag in range. Turn the reader on and hold a "
            "tag against the watch."));
        return;
    }
    if (!m_tagInterfaces.contains(kTagType2Interface)) {
        setStatus(QStringLiteral(
            "This tag is not a Type 2 tag (NTAG/Ultralight). "
            "Writing other tag types is not supported yet."));
        return;
    }
    // TagType2 WriteData(offset, data) -> written.
    callAsync(kDaemonService, m_tagPath, kTagType2Interface,
              QStringLiteral("WriteData"),
              {quint32(0), toByteArray(tlv)},
              [this, what, tlv](const QDBusMessage &reply) {
        if (reply.type() == QDBusMessage::ErrorMessage) {
            setStatus(QStringLiteral("Writing the tag failed "
                                     "(%1). Keep it still against "
                                     "the watch and retry.")
                          .arg(errorText(reply)));
            return;
        }
        const quint32 written = reply.arguments().value(0).toUInt();
        if (written < tlv.size()) {
            setStatus(QStringLiteral(
                "Only %1 of %2 bytes were written — the tag "
                "may be too small for this profile.")
                          .arg(written)
                          .arg(tlv.size()));
            return;
        }
        setStatus(what);
    });
}

void NfcBackend::readTag(const QString &tagPath)
{
    m_tagPath = tagPath;
    auto handle = [this, tagPath](const QDBusMessage &reply, bool withPoll) {
        if (reply.type() == QDBusMessage::ErrorMessage) {
            setStatus(QStringLiteral(
                "A tag appeared but could not be read (%1).")
                          .arg(errorText(reply)));
            return;
        }
        const QVariantList a = reply.arguments();
        const quint32 technology = a.value(2).toUInt();
        const quint32 protocol = a.value(3).toUInt();
        m_tagInterfaces = a.value(5).toStringList();
        const auto records =
            qdbus_cast<QList<QDBusObjectPath>>(a.value(6));

        QStringList lines;
        const QString techName =
            technology == 1 ? QStringLiteral("NFC-A")
            : technology == 2 ? QStringLiteral("NFC-B")
            : technology == 4 ? QStringLiteral("NFC-F")
                              : QStringLiteral("unknown technology");
        const QString protoName =
            protocol == 1 ? QStringLiteral("Type 1")
            : protocol == 2 ? QStringLiteral("Type 2")
            : protocol == 4 ? QStringLiteral("Type 3")
            : protocol == 8 ? QStringLiteral("Type 4A")
            : protocol == 16 ? QStringLiteral("Type 4B")
                             : QStringLiteral("unknown type");
        lines << QStringLiteral("Tag: %1, %2").arg(protoName, techName);

        if (withPoll) {
            const QVariantMap poll =
                qdbus_cast<QVariantMap>(a.value(7));
            QByteArray uid = poll.value(QStringLiteral("NFCID1"))
                                 .toByteArray();
            if (uid.isEmpty())
                uid = poll.value(QStringLiteral("NFCID0")).toByteArray();
            if (!uid.isEmpty())
                lines << QStringLiteral("UID: ") + hexOf(uid);
        }
        if (!m_tagInterfaces.isEmpty())
            lines << QStringLiteral("Interfaces: ")
                         + m_tagInterfaces.join(", ");

        m_tagPresent = true;
        if (records.isEmpty()) {
            lines << QStringLiteral("No NDEF records on this tag.");
            m_lastTagSummary = lines.join("\n");
            setStatus(QStringLiteral("Tag read: no NDEF data."));
            return;
        }

        // Fetch every record (GetAll for display, GetRawData to
        // reconstruct the message for save-as-profile).
        struct Pending {
            QStringList lines;
            QMap<int, QString> recordLines;
            QMap<int, QByteArray> rawParts;
            int remaining = 0;
        };
        auto pending = std::make_shared<Pending>();
        pending->lines = lines;
        pending->remaining = records.size() * 2;
        auto finishOne = [this, pending]() {
            if (--pending->remaining > 0)
                return;
            QStringList all = pending->lines;
            QByteArray raw;
            for (auto it = pending->recordLines.constBegin();
                 it != pending->recordLines.constEnd(); ++it)
                all << it.value();
            for (auto it = pending->rawParts.constBegin();
                 it != pending->rawParts.constEnd(); ++it)
                raw += it.value();
            m_lastTagSummary = all.join("\n");
            setStatus(QStringLiteral("Tag read."));
            if (!raw.isEmpty())
                emit tagRead(hexOf(raw));
        };
        for (int i = 0; i < records.size(); ++i) {
            const QString recordPath = records[i].path();
            callAsync(kDaemonService, recordPath, kNdefInterface,
                      QStringLiteral("GetAll"), {},
                      [pending, finishOne, i](const QDBusMessage &r) {
                if (r.type() == QDBusMessage::ErrorMessage) {
                    pending->recordLines[i] = QStringLiteral(
                        "Record could not be read (%1).")
                                                  .arg(errorText(r));
                } else {
                    // version, flags, tnf, interfaces, type, id,
                    // payload
                    pending->recordLines[i] = describeRecord(
                        r.arguments().value(2).toUInt(),
                        r.arguments().value(4).toByteArray(),
                        r.arguments().value(6).toByteArray());
                }
                finishOne();
            });
            callAsync(kDaemonService, recordPath, kNdefInterface,
                      QStringLiteral("GetRawData"), {},
                      [pending, finishOne, i](const QDBusMessage &r) {
                if (r.type() != QDBusMessage::ErrorMessage)
                    pending->rawParts[i] =
                        r.arguments().value(0).toByteArray();
                finishOne();
            });
        }
    };

    // Tag GetAll3 (interface v3) adds poll parameters (UID);
    // fall back to GetAll on older nfcd.
    callAsync(kDaemonService, tagPath, kTagInterface,
              QStringLiteral("GetAll3"), {},
              [this, tagPath, handle](const QDBusMessage &reply) {
        if (reply.type() == QDBusMessage::ErrorMessage) {
            callAsync(kDaemonService, tagPath, kTagInterface,
                      QStringLiteral("GetAll"), {},
                      [handle](const QDBusMessage &fallback) {
                          handle(fallback, false);
                      });
            return;
        }
        handle(reply, true);
    });
}

Type4Tag::Response NfcBackend::processApdu(quint8 cla, quint8 ins, quint8 p1,
                                           quint8 p2,
                                           const ndef::Bytes &data,
                                           quint32 le)
{
    Type4Tag::Response response = m_tag.process(cla, ins, p1, p2, data, le);
    ndef::Bytes learned;
    if (m_tag.takeLearned(learned)) {
        m_activeNdef = learned;
        setStatus(QStringLiteral(
            "Learned a new tag from the phone (%1 bytes). It is "
            "now the active profile.")
                      .arg(learned.size()));
        emit learnedTag(
            QString::fromStdString(ndef::toHex(learned)));
    }
    return response;
}

void NfcBackend::hostReset()
{
    m_tag.reset();
}

// ---- org.sailfishos.nfc.LocalHostApp (called by nfcd) ----

QString HostAppObject::introspect(const QString & /*path*/) const
{
    return QStringLiteral(
        "<interface name=\"org.sailfishos.nfc.LocalHostApp\">"
        "<method name=\"GetInterfaceVersion\">"
        "<arg name=\"version\" type=\"i\" direction=\"out\"/>"
        "</method>"
        "<method name=\"Start\">"
        "<arg name=\"host\" type=\"o\" direction=\"in\"/>"
        "</method>"
        "<method name=\"Restart\">"
        "<arg name=\"host\" type=\"o\" direction=\"in\"/>"
        "</method>"
        "<method name=\"Stop\">"
        "<arg name=\"path\" type=\"o\" direction=\"in\"/>"
        "</method>"
        "<method name=\"ImplicitSelect\">"
        "<arg name=\"host\" type=\"o\" direction=\"in\"/>"
        "</method>"
        "<method name=\"Select\">"
        "<arg name=\"host\" type=\"o\" direction=\"in\"/>"
        "</method>"
        "<method name=\"Deselect\">"
        "<arg name=\"path\" type=\"o\" direction=\"in\"/>"
        "</method>"
        "<method name=\"Process\">"
        "<arg name=\"host\" type=\"o\" direction=\"in\"/>"
        "<arg name=\"CLA\" type=\"y\" direction=\"in\"/>"
        "<arg name=\"INS\" type=\"y\" direction=\"in\"/>"
        "<arg name=\"P1\" type=\"y\" direction=\"in\"/>"
        "<arg name=\"P2\" type=\"y\" direction=\"in\"/>"
        "<arg name=\"data\" type=\"ay\" direction=\"in\"/>"
        "<arg name=\"Le\" type=\"u\" direction=\"in\"/>"
        "<arg name=\"response\" type=\"ay\" direction=\"out\"/>"
        "<arg name=\"SW1\" type=\"y\" direction=\"out\"/>"
        "<arg name=\"SW2\" type=\"y\" direction=\"out\"/>"
        "<arg name=\"response_id\" type=\"u\" direction=\"out\"/>"
        "</method>"
        "<method name=\"ResponseStatus\">"
        "<arg name=\"response_id\" type=\"u\" direction=\"in\"/>"
        "<arg name=\"ok\" type=\"b\" direction=\"in\"/>"
        "</method>"
        "</interface>");
}

bool HostAppObject::handleMessage(const QDBusMessage &message,
                                  const QDBusConnection &connection)
{
    if (message.interface() != kHostAppInterface)
        return false;
    const QString method = message.member();
    const QVariantList args = message.arguments();

    auto replyEmpty = [&]() {
        connection.send(message.createReply());
        return true;
    };

    if (method == QStringLiteral("GetInterfaceVersion")) {
        connection.send(message.createReply(QVariantList{1}));
        return true;
    }
    if (method == QStringLiteral("Start")
        || method == QStringLiteral("Restart")
        || method == QStringLiteral("ImplicitSelect")) {
        m_backend->hostReset();
        return replyEmpty();
    }
    if (method == QStringLiteral("Select")
        || method == QStringLiteral("Deselect")
        || method == QStringLiteral("Stop")
        || method == QStringLiteral("ResponseStatus")) {
        if (method == QStringLiteral("Deselect")
            || method == QStringLiteral("Stop"))
            m_backend->hostReset();
        return replyEmpty();
    }
    if (method == QStringLiteral("Process")) {
        // Process(host, CLA, INS, P1, P2, data, Le)
        //   -> (response, SW1, SW2, response_id)
        if (args.size() < 7) {
            connection.send(message.createErrorReply(
                QDBusError::InvalidArgs,
                QStringLiteral("Process needs 7 arguments")));
            return true;
        }
        const Type4Tag::Response response = m_backend->processApdu(
            static_cast<quint8>(args.value(1).toUInt()),
            static_cast<quint8>(args.value(2).toUInt()),
            static_cast<quint8>(args.value(3).toUInt()),
            static_cast<quint8>(args.value(4).toUInt()),
            toBytes(args.value(5).toByteArray()),
            args.value(6).toUInt());
        QVariantList out;
        out << toByteArray(response.data);
        out << QVariant::fromValue<quint8>(response.sw1);
        out << QVariant::fromValue<quint8>(response.sw2);
        out << quint32(0); // no ResponseStatus callback wanted
        connection.send(message.createReply(out));
        return true;
    }
    connection.send(message.createErrorReply(
        QDBusError::UnknownMethod,
        QStringLiteral("Unknown LocalHostApp method: ") + method));
    return true;
}
