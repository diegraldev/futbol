# APK signing

The keystore is kept in the private repository under `android/keystore/`; without
it you cannot ship compatible updates, so keep a copy in a secret manager.

## Create the keystore (once)

```bash
keytool -genkeypair -keystore miptv.jks -storepass <PASS> -keypass <PASS> \
  -alias miptv -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=MIPtvMax, OU=MIPtv, O=MIPtvMax, L=Bogota, ST=Bogota, C=CO"
```

## Build and sign

From the `android/` directory:

```bash
cd android
./gradlew :app:assembleRelease

$ANDROID_HOME/build-tools/34.0.0/apksigner sign \
  --ks keystore/miptv.jks --ks-pass pass:<PASS> --key-pass pass:<PASS> \
  --out apk/miptv-max-release.apk \
  app/build/outputs/apk/release/app-release-unsigned.apk

$ANDROID_HOME/build-tools/34.0.0/apksigner verify apk/miptv-max-release.apk
```

## Notes

- Alias `miptv`, RSA 2048, 10000-day validity.
- Updates must be signed with **the same** keystore.
- The web client (`web/`) does not need this keystore.
