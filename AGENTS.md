# AGENTS.md — Mi Fútbol TV

Android app **specialized in football (soccer)** for the **Amazon Fire TV Stick 4K (1st gen)**.

## Device context (critical)

| Item | Value |
|---|---|
| Model | AFTMM (mantis) |
| OS | Fire OS 6.7.1.1 = **Android 7.1 / API 25** |
| ABI | **armeabi-v7a (32-bit)** — arm64 APKs will not install |
| RAM | 1.5 GB (~540 MB free in practice) |
| Root | No |

**Hard rules derived from this:** `minSdk 21`, `targetSdk 25`, plain Java. **Forbidden**:
Kotlin, Compose, Leanback, Glide, `java.time` (use `SimpleDateFormat` with the `X`
pattern, API 24+), any API-26+ exclusive API. Media3 max **1.8.1** (1.9+ requires
minSdk 23 and breaks API 25).

## Stack

- Java 8, AGP 8.1.4, Gradle 8.4, JDK 17, compileSdk 35, build-tools 34.
- OkHttp **3.12.13** (forced via `resolutionStrategy`; never OkHttp 4 in the DEX).
- Media3 ExoPlayer **1.8.1** (`media3-exoplayer`, `-hls`, `-ui`).
- NanoHTTPD 2.3.1 (local HLS proxy).
- No Glide: crests are loaded with `BitmapFactory` + `LruCache` (`CrestCache`).

## Architecture

```
app/src/main/java/tv/miptv/max/
├── core/
│   ├── model/Match.java           # POJO (+ kickoffIso)
│   ├── net/Http.java              # OkHttp singleton
│   ├── scraper/AgendaScraper.java # sources + parsing + sortByLeague
│   ├── scraper/StreamResolver.java# PLAYBACK FLOW (see below)
│   ├── playlist/M3UParser.java
│   ├── epg/XmlTvParser.java
│   └── storage/MatchStore.java    # JSON cache in SharedPreferences
├── ui/
│   ├── MainActivity.java          # RecyclerView 4-col grid + league chips
│   ├── MatchAdapter.java          # cards, LIVE badges
│   ├── EcuTime.java               # UTC-5 + LIVE/UPCOMING classification
│   ├── CrestCache.java            # real crests from assets/crests/
│   └── CrestDrawable.java         # fallback: initials + hash color
├── PlayerActivity.java            # ExoPlayer HLS + failover
├── M3UExportActivity.java         # exports M3U for external players
└── server/HlsProxyService.java    # NanoHTTPD 0.0.0.0:48914
```

## PLAYBACK FLOW (the most important part of the project)

Verified 2026-11-30. **Fully on-device**, no PC and no browser:

1. `GET https://futbol-libre.app/match/<slug>` → HTML with `data-source="<id>" data-provider="server-N"`.
   **Skip `server-1`** (DASH + ClearKey DRM, not playable with ExoPlayer 1.8.1).
2. `GET https://futbol-libre.app/api/direct-playback.php?type=event&slug=<slug>&source=<id>`
   with `Accept: application/json` → `{"success":true,"url":"https://librefutboltv.sx/eventos.html?r=<base64>"}`.
   ⚠️ The correct parameter is **`type=event`** (not `type=channel` / `type=source`; those return 404/400).
3. Decode the `r=<base64>` value → provider URL: `streamtp99a.sbs/global1.php?stream=X`,
   `la18hd.su/vivo/canales.php?stream=X` or `streamxhd1.com/live1.php?stream=X`.
4. `GET` the provider page → regex `https?://[^"'\s<>]+\.m3u8[^"'\s<>]*` → final `.m3u8`.
   - `la18hd.su` and `streamtp99a.sbs`: `.m3u8` appears **in plain text**.
   - `streamxhd1.com`: obfuscated (`atob` → digits − `k` → `char`); see `StreamResolver`.
5. ExoPlayer `HlsMediaSource` with `DefaultHttpDataSource` (browser UA).
   The verified CDNs **do not require Referer/Origin** (CORS `*`).
6. **Failover**: try sources in order; move to the next one on error.

Implemented in `StreamResolver.resolveForMatch(slug)` + `PlayerActivity`.

## Time zone

**Always `America/Guayaquil` (UTC-5, no DST)**. Use `EcuTime`. Feeds arrive in UTC.

## Build

```bash
export JAVA_HOME=/path/to/jdk17        # JDK 17 required
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleRelease
# APK: app/build/outputs/apk/release/app-release-unsigned.apk
```

Signing (keystore is not in the repo, see `docs/SIGNING.md`):
```bash
$ANDROID_HOME/build-tools/34.0.0/apksigner sign \
  --ks miptv.jks --ks-pass pass:**** --key-pass pass:**** \
  --out apk/miptv-max-release.apk app/build/outputs/apk/release/app-release-unsigned.apk
```

## Install on the Fire Stick

```bash
adb connect <IP>:5555
adb install -r apk/miptv-max-release.apk
adb shell am start -n tv.miptv.max/.ui.MainActivity
```

## Current state / next steps

- ✅ Agenda scraper (43+ matches for today), real crests, league ordering, ECU times, LIVE badge.
- ✅ Playback flow solved (`resolveForMatch`).
- ✅ "Mi Fútbol TV" branding: app icon, Fire TV banner (`drawable/tv_banner.png`), league emblems on
  chips/cards, crests for South America + Liga MX. No hero card: the grid starts under the filters.
- ⏳ "Fútbol Libre"-style UI: Yesterday/Today/Tomorrow tabs, "Live only" filter, reminders.
- ⏳ Test real playback on the device and polish the failover.

Details in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) and [`docs/RESEARCH.md`](docs/RESEARCH.md).

## Rules for agents

1. **Do not break API 25**: no new APIs, and no dependency bump that raises `minSdk`/`minCompileSdk` without checking.
2. **Do not add Kotlin/Compose/Glide.**
3. **Keep Java 8** and `SimpleDateFormat` (no `java.time`).
4. If you touch the scraping flow, **verify it with `curl`** first; domains rotate.
5. Stream tokens expire: resolve the `.m3u8` at play time, never cache stream URLs.
6. Small, descriptive commits. Do not commit generated binaries except the APK in `apk/`.
