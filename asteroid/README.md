# Wrist NFC Tools — AsteroidOS

Watch-as-tag NFC profiles plus nfcd tag read/write for
AsteroidOS. Shared contract with the Wear OS side:
[../SPEC.md](../SPEC.md). Profiles use the shared JSON format
and NDEF encodings; the watch emulates an NFC Forum Type 4 tag
(AID `D2760000850101`) so a phone can read the active profile
with a tap, and a phone running a tag-writer app (e.g. NFC
Tools) can write a new one into the watch ("learned tag").

## What it does

- **Profiles** — link, text, phone, email, SMS, location,
  contact (vCard), Wi-Fi, encrypted **secret** (AES-256-GCM,
  `WNFC1` payload, password never leaves the watch),
  Bluetooth pairing, crypto address, TOTP (live code +
  countdown page), fortune (random line per tap), counter
  (increments when a phone taps the watch — observed via
  the LocalHostApp SELECT, once per tap session), and
  custom raw-NDEF profiles, stored as the SPEC JSON in
  Qt.labs.settings. Tap a profile to make it active and
  share it; edit/delete via *Edit profiles* (ListItem has
  no long-press). Learned/read secret records prompt for
  the password on-watch; wrong password reveals nothing.
- **PIN lock** (optional, Settings) — 4-8 digit PIN stored
  as PBKDF2-HMAC-SHA256 hash+salt; asked on launch and
  before secret reveal/edit. No recovery.
- **Saved tags library** — read/dumped tags saved named
  (type/UID/memory/records), add manually by UID+type,
  Emulate (serve NDEF via card emulation), Write to tag,
  Rename, Delete, Favorite (favorites pinned on home).
- **Detect reader** — live log of APDUs a phone/reader
  sends the watch in card-emulation mode.
- **Tag toolbox** — memory dump hex viewer, clone
  (user pages only, UID/lock/config skipped, verified by
  re-read), erase/format with confirm, NTAG password
  set/remove/authenticate (PWD/PACK/AUTH0 via Transceive;
  PROT/LOCK bits never touched; permanent-lock warning
  in UI), NTAG password dictionary (candidate list tried
  via PWD_AUTH with progress; auth-limit lock warning),
  raw NDEF hex viewer/editor, history log (100 entries,
  no secrets). Chip type is guessed from UID length /
  memory size / SAK (NTAG213/215/216, Ultralight, Classic)
  and shown after a read. **MIFARE Classic is detected
  and reported unsupported**: nfcd has no Crypto1
  authentication API.
- **Tools** — password generator (CSPRNG, charset toggles,
  save as secret/text profile), dice/coin with
  share-as-text.
- **Share with phone** — registers an
  `org.sailfishos.nfc.LocalHostApp` with nfcd
  (`RegisterLocalHostApp`, implicit selection) and requests
  card-emulation mode. APDUs are handled by the host-tested
  Type 4 logic in `src/type4tag.cpp`; UPDATE BINARY writes are
  captured as a new custom profile.
- **Read tag** — requests reader/writer mode; on `TagsChanged`
  reads the tag (technology/protocol, UID from NFCID1 poll
  parameters, NDEF records decoded to readable lines) and
  offers *Save as profile*.
- **Write tag** — writes the active profile (or an empty NDEF
  to erase) to a Type 2 tag via `TagType2.WriteData` with an
  NDEF TLV. Other tag types are explained, not attempted.
  There is deliberately no make-read-only.
- **Diagnostics** — the ground truth per watch: system bus,
  nfcd running/version, adapter present/enabled/powered,
  supported and current modes. Includes a *Start nfcd* button
  (systemd `StartUnit` over D-Bus) and manual refresh.

NDEF encoding lives in `src/ndefcodec.cpp` (std-only, shared
spec table) and is used by both card emulation and tag
writing; QML never re-encodes. Crypto and toolbox pure
logic (secret payload, PIN, TOTP, NTAG commands, clone
page plan, chip identification, APDU log formatting,
saved-tag serialization) lives in `src/nfccrypto.cpp`
(OpenSSL EVP) and is host-tested, including the SPEC
pinned AES-GCM vector. NTAG password bytes are the first
4 UTF-8 chars of the password (zero-padded), PACK the
first 2 — same rule both platforms.

## Platform reality (read this first)

- nfcd + nfcd-binder-plugin are in meta-asteroid but **not in
  the default image**, and `nfcd.service` is **disabled by
  default**. The IPK therefore declares
  `Depends: libasteroidapp6-2, nfcd, nfcd-binder-plugin,
  asteroid-virtualkeyboard, libcrypto3`, and
  the app tries to start the service and reports the result.
- **No AsteroidOS watch rates NFC "good".** aurora (Pixel
  Watch 2) and beluga (OPPO Watch) are "partial"; everything
  else with NFC hardware is "bad" (including rubyfish). On
  those watches this app will install and show diagnostics,
  but no NFC operation will work until the port's NFC does.
- Card emulation needs **nfcd 1.2+**
  (`RegisterLocalHostApp`); older nfcd gets a plain-language
  status message and reader features still work.
- Text entry uses AsteroidOS's TextField/virtual keyboard;
  `asteroid-virtualkeyboard` is in Depends for that reason.
  `libcrypto3` (OpenSSL EVP) is in Depends for secret
  profiles/PIN/TOTP; verified present in the nightly feed.

## Expected diagnostics on a watch without working NFC

Typical, in order of likelihood:

1. `nfcd daemon: not running (service is disabled by
   default)` and status *"nfcd is not running…"* — tap
   *Start nfcd* (or `systemctl start nfcd` over SSH).
2. After starting: `nfcd daemon: running` but
   `NFC adapter: none reported by nfcd` and status *"nfcd is
   running but reports no NFC adapter…"* — this is the
   expected state on rubyfish and most other ports today.
3. On aurora/beluga an adapter may appear; then
   enabled/powered/supported-modes lines show what the port
   actually exposes. Reader/share toggles failing with an
   nfcd error in the status line is a port limitation, and
   the exact D-Bus error is shown.

## Build

Cross-build with the AsteroidOS Qt6 SDK, same shape as Pocket
Arcade (note `asteroid-deps/bin` must be on PATH so
`asteroid-generate-desktop` is found at configure time):

```sh
source ~/workspace/toolchains/asteroid-sdk/environment-setup-armv7vehf-neon-oe-linux-gnueabi
export PATH=$HOME/workspace/toolchains/asteroid-deps/bin:$PATH
cmake -S . -B build \
  -DCMAKE_TOOLCHAIN_FILE=$OECORE_NATIVE_SYSROOT/usr/share/cmake/OEToolchainConfig.cmake \
  -DECM_DIR=$HOME/workspace/toolchains/asteroid-deps/share/ECM/cmake \
  -DAsteroidApp6_DIR=$HOME/workspace/toolchains/asteroid-deps/lib/cmake/asteroidapp6 \
  -DCMAKE_INSTALL_PREFIX=/usr
cmake --build build -j4
cd build && cpack -G DEB   # asteroid-nfc-tools-0.2.0.ipk
```

One known cosmetic warning: Qt calls `Nfc-tools` an invalid
QML module URI (derived from the package name by
`asteroid_app_qml_module`, hyphen and all). Nothing imports
that URI — NfcBackend is registered as `org.asteroid.nfctools`
— and the resource path matches what the AsteroidApp loader
derives from the package name, same as Pocket Arcade.

Host tests for the codec + Type 4 APDU logic (no Qt needed):

```sh
g++ -std=c++17 -Wall -Wextra -Isrc \
    src/ndefcodec.cpp src/type4tag.cpp src/nfccrypto.cpp \
    tests/test_ndefcodec.cpp -lcrypto -o /tmp/test_ndefcodec \
    && /tmp/test_ndefcodec
```

## Install

```sh
opkg install asteroid-nfc-tools-0.2.0.ipk
# nfcd is pulled in by Depends; if the service stays down:
systemctl start nfcd   # or use Diagnostics -> Start nfcd
```

## Verification status (2026-12-18, v0.2.0)

Verified:

- Cross-compiled against the AsteroidOS Qt6 SDK
  (armv7vehf-neon); IPK produced by CPack and unpacked to
  check contents and the Depends line.
- Host tests pass (81): v0.1 record/TLV/Type 4 coverage
  plus bt/crypto/totp/fortune/counter encodings, SPEC
  pinned secret vector + decrypt/wrong-password, PIN
  verify, RFC 6238 TOTP vectors, NTAG command
  construction, clone page-skip, chip identification,
  APDU log formatting, saved-tag serialization,
  password generator.
- v0.1 UI ran in the official AsteroidOS emulator
  (teal theme screenshots, nfcd truthfully absent).
  v0.2 `main.qml` passes qmllint with no errors (import
  warnings only without import paths); new pages are not
  yet emulator-shot. All icon names verified against the
  asteroid-icons-ion source set.

NOT verified:

- **Not run on NFC hardware.** No AsteroidOS watch with
  working NFC is available here; every nfcd interaction
  (adapter discovery, RequestMode, tag read/write,
  LocalHostApp registration/APDU flow, Transceive toolbox
  operations, NTAG password/dictionary, clone verify) is
  implemented against the nfcd D-Bus XMLs
  (sailfishos/nfcd, plugins/dbus_service) but unproven
  against a live nfcd and real tags. Counter increments
  on the observed CE SELECT; if nfcd does not deliver
  LocalHostApp callbacks as documented, counter/fortune
  will not advance.
- Whether the systemd StartUnit call is permitted for the
  app user (polkit) on a real image.
- Round-screen layout beyond following the reference
  list-page pattern; needs Achraf's visual judgment on
  device/emulator.
