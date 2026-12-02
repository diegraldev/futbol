# Signing keystore

`miptv.jks` — the keystore used to sign `apk/miptv-max-release.apk`.

- alias: `miptv`
- store password: `miptv2026`
- key password: `miptv2026`
- RSA 2048, validity 10000 days

⚠️ **Private repo only.** Never publish this file or the passwords. All future updates
must be signed with this same keystore, otherwise Android will reject them as a
different app.

Usage: see [`../../docs/SIGNING.md`](../../docs/SIGNING.md).
