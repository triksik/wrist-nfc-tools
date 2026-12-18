# Wrist NFC Tools — Wear OS

Watch-as-tag NFC for Wear OS: the watch emulates a writable NFC Forum
Type 4 tag over host card emulation, serving the active profile
(URL, text, phone, email, SMS, geo, vCard, Wi-Fi, or a learned raw
message) to any phone that taps it. A phone NFC app (e.g. NFC Tools)
can also *write* to the watch; the message is captured as a
"Learned tag" profile.

Read/write of physical tags is included but capability-gated: most
Wear OS watches do not expose tag reading to apps (NFC is payments/HCE
only), so those screens explain that instead of pretending to scan.
The Diagnostics screen shows exactly what a given watch exposes.
Shared format and protocol: see `../SPEC.md`.

## Build

Manual pipeline, zero dependencies (aapt2 + javac + d8 + apksigner),
JDK 17 + Android SDK platform 30:

    ./build.sh        # -> wrist-nfc-tools.apk (debug-signed)
    ./tests/run.sh    # host tests for NDEF codec + Type 4 APDUs

Install with `adb install wrist-nfc-tools.apk` (wireless debugging).
