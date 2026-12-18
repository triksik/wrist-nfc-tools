# Wrist NFC Tools

An NFC Tools equivalent for **Wear OS** and **AsteroidOS** watches —
flipped for what watch platforms actually allow. Design and the
verified platform constraints are in [SPEC.md](SPEC.md).

The watch becomes a programmable NFC tag: pick a profile (link,
text, contact card, Wi-Fi, location, phone/email/SMS, Bluetooth,
crypto address, live TOTP, fortune, tap counter, or a tag learned
from your phone), tap your wrist to a phone, and the phone
receives it — no app needed on the phone. Secret profiles are
AES-256-GCM encrypted with your password, so a tap only ever
shares ciphertext, and an optional PIN locks the app. A
saved-tags library (favorite, emulate, write, rename), a Detect
Reader APDU log, and — where a watch exposes a real NFC reader —
a tag toolbox (memory dump, clone, erase, NTAG passwords, MIFARE
Classic dictionary attack on Wear OS) make it a lab, not just a
form. A diagnostics screen shows exactly what each watch
exposes, because that varies wildly by model and firmware.

## Download

Prebuilt packages are on the
[Releases page](https://github.com/triksik/wrist-nfc-tools/releases):
`wrist-nfc-tools.apk` for Wear OS, `asteroid-nfc-tools.ipk` for
AsteroidOS. CI rebuilds and republishes both on every push to
`main`, after running both host logic test suites.

## Wear OS

`wearos/` — Java, zero dependencies, API 26+. Tag sharing works
through host card emulation (Type 4 NDEF). Tag reading/writing
activates only on watches that expose `FEATURE_NFC` to apps; most
current Wear OS watches reserve NFC for payments/HCE, and the app
says so plainly instead of pretending to scan.

Install (sideload): enable Wireless debugging on the watch, then
`adb connect <ip>:<port>` and `adb install wrist-nfc-tools.apk`.
Build: `wearos/build.sh` (JDK 17 + Android SDK, no Gradle).

## AsteroidOS

`asteroid/` — QML in the launcher design language plus a C++
backend talking to Sailfish `nfcd` over D-Bus (reader/writer and
card emulation). The IPK depends on `nfcd` and
`nfcd-binder-plugin`, which are not in the default image, and
`nfcd.service` is disabled by default — the app tries to start it
and diagnostics report what actually happened. Hardware reality:
no AsteroidOS watch has NFC rated "good" yet; aurora (Pixel
Watch 2) and beluga (OPPO Watch) are "partial", rubyfish is "bad".

Install: copy the `.ipk` to the watch and `opkg install` it.
Build notes in `asteroid/README.md`.

## Status

v0.2, built 2026-12-18 (v0.1 on 2026-12-17). Cross-compiled
packages, host-side logic tests (121 Wear OS, 81 AsteroidOS), and
the AsteroidOS UI verified in the official emulator; **not yet
verified on real NFC hardware** on either platform. The first real test is the Wear OS APK on a TicWatch
Pro 3 Ultra: diagnostics screen first, then tap-to-phone.
