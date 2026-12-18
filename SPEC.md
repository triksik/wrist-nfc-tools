# Wrist NFC Tools — shared spec (v0.1)

An NFC Tools equivalent for watches, flipped for what watch platforms
actually allow. Broad by design: runtime capability detection, no
model-specific code, graceful degradation per feature.

## Platform reality (verified 2026-12-17)

- **Wear OS**: third-party tag *reading* is not exposed on most
  watches (NFC limited to host card emulation for payments;
  `FEATURE_NFC` absent, `enableReaderMode` throws). HCE *does* work
  for third parties (TapDrop on Galaxy/Pixel). Some devices may
  expose reader mode — detect `PackageManager.FEATURE_NFC` and use
  it when present, explain when absent.
- **AsteroidOS**: meta-asteroid carries Sailfish `nfcd` +
  `nfcd-binder-plugin` + `libnfcdef`, but nfcd is not in the default
  image and `nfcd.service` is disabled by default. Hardware table:
  no watch has NFC "good"; aurora (Pixel Watch 2) and beluga
  (OPPO Watch) are "partial"; rubyfish is "bad". The IPK therefore
  `Depends: nfcd, nfcd-binder-plugin`, the app tries to start the
  service over systemd D-Bus, and diagnostics report the truth.

## Shared profile format (both platforms, JSON)

```json
{ "version": 1, "activeId": "p1",
  "profiles": [ { "id": "p1", "name": "My link", "kind": "url",
                  "value": "https://example.org", "extra": "" } ] }
```

Kinds and their NDEF record:

| kind   | record |
|--------|--------|
| url    | Well-known URI (`U`), prefix byte 0x00 + full URI |
| text   | Well-known Text (`T`), UTF-8, language `en` |
| phone  | URI `tel:<value>` |
| email  | URI `mailto:<value>` |
| sms    | URI `sms:<value>` (+ `?body=<extra>` if extra set) |
| geo    | URI `geo:<value>` (value = `lat,lon`) |
| vcard  | MIME `text/x-vCard`, value = vCard text |
| wifi   | MIME `application/vnd.wfa.wsc`, value = SSID, extra = password (empty = open). WSC TLV: Version 0x104A, Credential 0x100E { SSID 0x1045, AuthType 0x1003 (WPA2-PSK 0x0020 / Open 0x0001), EncryptionType 0x100F (AES 0x0008 / None 0x0001), NetworkKey 0x1027 } |
| custom | value = hex of a complete raw NDEF message (learned/saved tags) |

A profile's NDEF message is a single record, except `custom` which
is the stored message verbatim.

## Watch-as-tag: NFC Forum Type 4 emulation

Both platforms emulate a Type 4 tag with the NDEF AID
`D2760000850101` (Wear OS: `HostApduService`; AsteroidOS: nfcd
`RegisterLocalHostApp` + `org.sailfishos.nfc.LocalHostApp`).

APDU behaviour (ISO 7816):
- SELECT AID `D2760000850101` → `9000`
- SELECT file `E103` (Capability Container) → `9000`;
  READ BINARY → CC: `000F 20 00FF 00FF 04 06 E104 00FF 00 00`
  (mapping version 2.0, MLe=MLc=255, NDEF file E104, max 255…
  use 0x0FFF if message can exceed; keep file size field honest:
  max NDEF size = min(0xFFFE, …) — declare `0FFF` and cap messages
  at 4093 bytes) then `9000`
- SELECT file `E104` (NDEF) → `9000`;
  READ BINARY offset/len → NLEN (2 bytes, big-endian) + NDEF
  message, sliced; out-of-range → `6B00`
- UPDATE BINARY on E104 (learn mode / writable): accept writes into
  a buffer; when NLEN is complete and that many bytes arrived,
  store as a `custom` profile ("Learned tag") and make it active.
  Outside learn mode still accept (that is how NFC Tools writes to
  the watch) — same handling.
- Unknown INS → `6D00`, unknown CLA → `6E00`, wrong length → `6700`,
  file/AID not found → `6A82`.

## Read / write real tags (where the platform allows)

- Wear OS: `enableReaderMode` only if `FEATURE_NFC` present.
  Read: UID, tech list, NDEF records decoded; offer "save as
  profile". Write: active profile to `Ndef` tag (check writable +
  max size) or `NdefFormatable`. No make-read-only in v0.1
  (irreversible; deliberately omitted).
- AsteroidOS: nfcd system bus `org.sailfishos.nfc.daemon` at `/`,
  `org.sailfishos.nfc.Daemon` (GetAll3/GetAll, RequestMode
  reader=0x02 / card-emulation=0x08, ReleaseMode,
  RegisterLocalHostApp), adapter objects (`org.sailfishos.nfc.Adapter`
  GetAll, TagsChanged), tag objects (`org.sailfishos.nfc.Tag`
  GetAll3 incl. poll parameters NFCID1 = UID, ndef record paths),
  records (`org.sailfishos.nfc.NDEF` GetAll: tnf/type/payload).
  Write/erase Type 2 tags via `org.sailfishos.nfc.TagType2`
  WriteData with NDEF TLV (`03 <len> <msg> FE`, 3-byte length form
  `03 FF <len16>` when needed). API XMLs are in
  the nfcd repo (`plugins/dbus_service/*.xml` in
  https://github.com/sailfishos/nfcd).

## Diagnostics (both)

Show exactly what the watch exposes, in plain words: NFC hardware,
HCE, reader mode, adapter enabled/powered, supported modes,
daemon present (AsteroidOS), model + OS version. This screen is
the ground truth per device; nothing is assumed from the model.

## Layout

- `wearos/` — Java, zero dependencies, API 26+, manual
  aapt2/javac/d8/apksigner build like Pocket Arcade.
- `asteroid/` — QML (org.asteroid.controls, launcher design
  language) + C++ nfcd backend, CMake/ECM/AsteroidApp6 like
  Pocket Arcade, IPK via CPack.
- Pure NDEF/Type-4 logic separated from platform code on both
  sides and host-tested where possible.
