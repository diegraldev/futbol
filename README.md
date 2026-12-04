# ⚽ futbol

Live football, with **two clients sharing the same schedule**: an Android app for
the **Amazon Fire TV Stick 4K** and a **web app** that runs in any browser and is
deployed on **Vercel** (no always-on PC or self-hosted server required).

**Production web app:** <https://futbol.gotors.dev>

| Web schedule | Mobile |
|---|---|
| ![Web schedule](docs/screenshots/web-desktop.png) | ![Mobile view](docs/screenshots/web-mobile.png) |

| Today's matches by competition | 24/7 channels |
|---|---|
| ![Today's view](docs/screenshots/web-today.png) | ![Channels](docs/screenshots/web-channels.png) |

## Features

- **Daily schedule** for yesterday, today, and tomorrow in **Ecuador time (UTC-5)**.
- **Offline team crests** (565 teams) and **competition emblems** (21 leagues).
- **Competition filters**, search, **favorites**, a "sources only" view, and
  switching between Ecuador time and local time.
- **LIVE badge** with match minute, countdown, and a "Live" tab that only includes
  matches that can be played.
- **HLS browser player** (hls.js) with **source failover**, mirror selection, a
  **signed proxy** for streams that reject CORS/Referer, picture-in-picture,
  fullscreen, keyboard shortcuts, and wake lock.
- Curated **24/7 channels** (ESPN, DSports, TyC, Win Sports, Fox Sports, DAZN…).
- Deep links (`/?m=<id>`), installable PWA, and static asset caching.

## Repository

```
.
├── android/            # Android / Fire TV app (Gradle, Java 8)
│   ├── app/            # Source code and assets (crests, layouts)
│   ├── apk/            # Signed APK for installation
│   ├── scripts/        # ADB installation and verification
│   ├── keystore/       # Signing key (private repository)
│   └── gradlew
├── web/                # Web client (Next.js 16 + React 19 + Tailwind 4)
│   ├── src/app/        # Pages and API routes
│   ├── src/components/ # UI (schedule, cards, player)
│   ├── src/lib/        # Sources, catalog, HLS resolver, proxy
│   └── public/         # Crests, emblems, icons, service worker
├── docs/               # Architecture, deployment, signing, research
└── README.md
```

Both apps share the **same data and business logic**, ported from Java to
TypeScript: a curated competition catalog, Ecuador time, fuzzy match deduplication,
ESPN verification, and mirror resolution.

## Web (Vercel)

Requirements: **Node 20.9+**.

```bash
cd web
npm install
npm run dev          # http://localhost:3000
npm run typecheck
npm run build
```

### Deploy to Vercel

futbol is already deployed. To deploy your own instance:

1. Import the repository into Vercel and set **Root Directory = `web`**.
2. Framework: **Next.js** (detected automatically).
3. Optional `HLS_SECRET` environment variable (used to sign proxy URLs). If unset,
   a default value is used; set a custom value in production.
4. Deploy. No database or always-on server is needed: the API routes resolve the
   schedule and streams in serverless functions, and the browser plays HLS.

Full guide (CLI, domains, deployment protection, troubleshooting):
[`docs/DEPLOY_VERCEL.md`](docs/DEPLOY_VERCEL.md). Web architecture:
[`docs/WEB.md`](docs/WEB.md).

### API

| Route | Purpose |
|---|---|
| `GET /api/agenda` | Three-day schedule (daily JSON + Streamx + ESPN), deduplicated and verified |
| `GET /api/channels` | 24/7 channel catalog |
| `GET/POST /api/stream` | Resolves match or channel providers to `.m3u8` manifests |
| `GET /api/hls` | Signed HLS proxy fallback (rewritten manifests + segments) |

## Android / Fire TV

Target device: **AFTMM (Fire OS 6.7.1.1 = Android 7.1 / API 25)**, ABI
`armeabi-v7a`, 1.5 GB RAM, no root required.

```bash
cd android
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleRelease

adb connect <FIRE_TV_IP>:5555
adb install -r apk/miptv-max-release.apk
adb shell am start -n tv.miptv.max/.ui.MainActivity
```

Android app requirements (API 25, Java 8, no Kotlin/Compose/Glide, Media3 1.8.1)
and playback details are in [`AGENTS.md`](AGENTS.md) and
[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## Sources and playback

1. **Daily JSON** (`api.wqxag.com/diaries.json`): matches with provider embeds
   (`?r=<base64>` → e.g. `tvf90.com/1.php?stream=disney7`). This is the playable source.
2. **Streamx** (`streamxhd1.com/eventos.json`): servers for each event.
3. **ESPN scoreboard**: complete yesterday/today/tomorrow calendar and official
   kickoff times. It has no streams, but keeps the schedule populated and corrects
   matches that have already been played.

To play a stream, the server opens the provider page, follows its iframes, and
extracts the `.m3u8` URL (including the `streamxhd1` obfuscation). Verified CDNs
respond with `Access-Control-Allow-Origin: *`, so the browser plays directly. If a
stream requires a Referer or does not provide CORS, the **signed proxy** is used.

## Status

- ✅ Multi-source schedule, curated catalog, offline crests and emblems, Ecuador time.
- ✅ Full web app (schedule, channels, player, failover, proxy) deployed on Vercel.
- ✅ Android v2.4 with on-device playback and local proxy.
- ⏳ Push/PWA reminders while the tab is open (favorites already persist).
- ⏳ M3U export from the web app (still available on Android).

## Documentation

| File | Contents |
|---|---|
| [`AGENTS.md`](AGENTS.md) | Project context and agent rules (both clients) |
| [`docs/WEB.md`](docs/WEB.md) | Web client architecture and API |
| [`docs/DEPLOY_VERCEL.md`](docs/DEPLOY_VERCEL.md) | Deployment, domains, and troubleshooting |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Android components and data flow |
| [`docs/RESEARCH.md`](docs/RESEARCH.md) | Verified sources and findings |
| [`docs/SOURCES_DEEP_RESEARCH.md`](docs/SOURCES_DEEP_RESEARCH.md) | In-depth provider research |
| [`docs/SIGNING.md`](docs/SIGNING.md) | APK signing |

Data, crests, and streams belong to their respective owners. For personal use.
