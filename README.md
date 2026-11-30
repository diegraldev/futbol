# ⚽ Mi Fútbol TV

An Android app **specialized in football (soccer)** for the **Amazon Fire TV Stick 4K (1st gen)**.

It lists the day's matches with team crests, Ecuador time and a **LIVE** badge, and plays
them **inside the app itself** — no PC, no server, no third-party dependency.

> **Coding agents: read [`AGENTS.md`](AGENTS.md) before touching anything.**

## What it does

- **Daily agenda** scraped from public Spanish-language football sources.
- **Times in `America/Guayaquil` (UTC-5)** plus an "starts in Xh Ym" countdown.
- **LIVE badge** with the current minute, only for matches in progress.
- **Real crests** (offline pack in `assets/crests/`: Europe, South America and Liga MX) with an initials fallback.
- **League ordering**: the top 5 competitions first, everything else grouped, with a small
  competition emblem on every chip and match card.
- **On-device playback** with ExoPlayer 1.8.1 and failover across sources.
- **Local HLS proxy** and M3U export for external players (optional).

## Target device

AFTMM · Fire OS 6.7.1.1 · Android 7.1 / **API 25** · **armeabi-v7a (32-bit)** · 1.5 GB RAM · no root.

## Build

Requirements: **JDK 17**, Android SDK with **platform 35** and **build-tools 34**.

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleRelease
```

The APK lands in `app/build/outputs/apk/release/`. Signing: [`docs/SIGNING.md`](docs/SIGNING.md).

## Install

```bash
adb connect <FIRE_TV_IP>:5555
adb install -r apk/miptv-max-release.apk
adb shell am start -n tv.miptv.max/.ui.MainActivity
```

## Documentation

| File | Contents |
|---|---|
| [`AGENTS.md`](AGENTS.md) | Rules, context and playback flow (the essentials) |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Components and data flow |
| [`docs/RESEARCH.md`](docs/RESEARCH.md) | Verified sources and technical findings |
| [`docs/SIGNING.md`](docs/SIGNING.md) | APK signing |

## Status

- ✅ Agenda, crests, ECU times, LIVE badge, league ordering.
- ✅ Playback flow solved and verified.
- ⏳ "Fútbol Libre"-style UI: league chips, featured live card, Yesterday/Today/Tomorrow tabs.
- ⏳ Polish real playback on the device.

License: personal use. Data sources and crests belong to their respective owners.
