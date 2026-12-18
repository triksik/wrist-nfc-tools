# Wrist NFC Tools — Wear OS (v0.2.0)

Watch-as-tag NFC for Wear OS, plus a Flipper-style tag toolbox where
the hardware allows. The watch emulates a writable NFC Forum Type 4
tag over host card emulation, serving the active profile to any phone
that taps it. A phone NFC app (e.g. NFC Tools) can also *write* to the
watch; the message is captured as a "Learned tag" profile.
Shared format and protocol: see `../SPEC.md`.

The UI matches the AsteroidOS version: faceted deep-teal
FlatMesh-style background (#04252E centre to #0E7C86 edges),
centred light titles, and bare icon+text list rows with no pills
or cards — same pages, same order, same teal on both watches.

## Profiles

URL, text, phone, email, SMS, geo, vCard, Wi-Fi, learned raw tags —
plus v0.2 kinds:

- **Encrypted secret** — AES-256-GCM + PBKDF2-HMAC-SHA256 (100k),
  `WNFC1` payload in a `application/vnd.wristnfc.secret` record.
  Tapping shares ciphertext only; the password never leaves the
  watch. Learned/read secrets prompt for the password on-watch.
- **Bluetooth pairing** (OOB record), **crypto address**
  (bitcoin/ethereum/litecoin/dogecoin URI), **TOTP** (live 6-digit
  code + countdown on the watch; tap shares the otpauth link),
  **fortune** (random line per tap), **tap counter** (increments
  per tap).
- **App PIN lock** (optional, 4–8 digits, PBKDF2 hash+salt; asked on
  launch and before revealing/editing secrets; no recovery).

## Saved tags, detect reader

Flipper-style library: read/learn/dump results can be saved named,
with chip-type guess (ATQA/SAK/memory), UID, records and dump.
Actions: emulate (serve its NDEF via HCE), write to a tag, clone
dump, rename, delete, favorite (pinned on home), add manually by
UID + type. **Detect reader** shows the APDUs a phone/reader sends
the watch, live. UID emulation is honestly impossible on Wear OS
HCE (random UID, apps can't set it) — Diagnostics says so.

## Tag toolbox (reader-gated)

Most Wear OS watches do not expose tag reading to apps (NFC is
payments/HCE only), so these screens explain that instead of
pretending to scan. Where `FEATURE_NFC` is exposed:

- Memory dump (hex+ASCII), clone dump→tag (skips UID/lock/CC and
  config pages, verify by re-read), erase/format with confirm.
- NTAG/Ultralight password: set PWD+PACK+AUTH0, remove,
  authenticate+dump. Never sets PROT/lock bits; permanent-lock
  warnings in UI.
- MIFARE Classic sector dump with default-key dictionary + custom/
  pasted/saved keys, per-sector progress, found keys highlighted
  and remembered; single-block write (trailer blocks refused).
  Only where `MifareClassic` is exposed — reported, never faked.
- Raw NDEF hex viewer/editor, history log (100 entries, no secrets).

## Tools

Password generator (length/charset, SecureRandom, save as encrypted
secret or text), dice/coin with share-by-tap.

## Build

Manual pipeline, zero dependencies (aapt2 + javac + d8 + apksigner),
JDK 17 + Android SDK platform 30:

    ./build.sh        # -> wrist-nfc-tools.apk (debug-signed)
    ./tests/run.sh    # host tests: codec, Type 4, crypto vector,
                      # TOTP RFC vectors, NTAG commands, chip ID…

Install with `adb install wrist-nfc-tools.apk` (wireless debugging).
No NFC radio behavior is hardware-verified yet; Diagnostics shows
exactly what a given watch exposes.
