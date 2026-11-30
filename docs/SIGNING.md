# APK signing

The keystore is **not versioned** (it is in `.gitignore`). Without it you cannot ship
compatible updates, so store it in a secret manager.

## Create the keystore (once)

```bash
keytool -genkeypair -keystore miptv.jks -storepass <PASS> -keypass <PASS> \
  -alias miptv -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=MIPtvMax, OU=MIPtv, O=MIPtvMax, L=Bogota, ST=Bogota, C=CO"
```

## Build and sign

```bash
./gradlew :app:assembleRelease

$ANDROID_HOME/build-tools/34.0.0/apksigner sign \
  --ks miptv.jks --ks-pass pass:<PASS> --key-pass pass:<PASS> \
  --out apk/miptv-max-release.apk \
  app/build/outputs/apk/release/app-release-unsigned.apk

$ANDROID_HOME/build-tools/34.0.0/apksigner verify apk/miptv-max-release.apk
```

## Notes

- Alias `miptv`, RSA 2048, 10000-day validity.
- Keep `miptv.jks` and its password outside the repository.
- Updates must be signed with **the same** keystore.
