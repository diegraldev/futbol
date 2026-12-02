# AGENTS.md — Mi Fútbol TV

Monorepo with **two clients over the same agenda**:

| Folder | Product | Stack |
|---|---|---|
| `android/` | Amazon Fire TV Stick 4K app | Java 8, Gradle 8.4, AGP 8.1.4, API 25 |
| `web/` | Browser app + API, deployed on Vercel | Next.js 16, React 19, TypeScript 5.9, Tailwind 4, hls.js 1.7 |

Production web: <https://mi-futbol-tv.vercel.app>

```
android/
├── app/src/main/java/tv/miptv/max/   # core/ (sources, resolver), ui/, player, proxy
├── app/src/main/assets/crests/       # 565 crest PNGs (shared art pack)
├── app/src/main/res/drawable-nodpi/  # 21 league emblems
├── apk/ scripts/ keystore/ m3u/
web/
├── src/app/                          # page + API routes (agenda, channels, stream, hls)
├── src/components/                   # Home, MatchCard, Player, …
├── src/lib/                          # catalog, time, sources, resolver, proxy signing
├── public/crests|leagues|icons|sw.js # static art served by Vercel
└── scripts/sync-assets.mjs           # copies art from android/ + regenerates aliases
```

## Data flow (both clients)

1. `DiarySource` → `GET https://api.wqxag.com/diaries.json`. Each event has
   `diary_description` (`"Liga: A vs B"`), `date_diary` + `diary_hour` **already in
   UTC-5**, and `embeds[].embed_iframe = "/embed/eventos.html?r=<base64>"`; the
   base64 decodes to a provider URL (`https://tvf90.com/1.php?stream=tudn`).
   **Only this lane brings playable matches.**
2. `StreamxSource` → `GET https://streamxhd1.com/eventos.json`, servers per event.
3. **ESPN scoreboard** (`site.api.espn.com/.../soccer/all/scoreboard?dates=YYYYMMDD&limit=1000`)
   → full calendar for yesterday/today/tomorrow + official kickoff/state. No streams.
4. Curated catalog (whitelist of ESPN slugs + Spanish name patterns, with exclusions
   for women's/U-20/second divisions) → dedupe with fuzzy team similarity → ESPN
   verification (fixes the +24 h re-dating) → sort: LIVE, UPCOMING, FINISHED.

**Always `America/Guayaquil` (UTC-5, no DST).** Android uses `EcuTime`; web uses
`src/lib/time.ts`.

## Playback flow

1. The agenda link is already a provider page (`tvf90.com`, `streamtp99a.sbs`,
   `la18hd.su`, `streamxhd1.com`, `tv-90.com`).
2. GET it with a browser UA (`la18hd` needs the **Googlebot** UA), follow JS
   redirects and one iframe hop, then extract `.m3u8`:
   - most mirrors: manifest in plain text;
   - `streamxhd1`: obfuscated (`atob` → digits − `k` → `char`).
3. Probe the manifest (2 = live, 1 = static, 0 = dead) and rank. If the signal does
   not appear, try the same `?stream=<slug>` on the other mirrors.
4. `/match/<slug>` from the dead `futbol-libre.app` is kept only as legacy in the
   resolver. `server-1`/DRM is skipped.
5. **Never cache stream URLs**: tokens expire in minutes/hours.

Web-specific: the CDNs answer `access-control-allow-origin: *`, so hls.js plays the
manifest **directly**. `/api/hls` is a signed fallback that rewrites manifests and
streams segments through Vercel for Referer/CORS/mixed-content cases.

## Android rules (do not break)

- Target **API 25** (Fire OS 6.7.1.1): `minSdk 21`, `targetSdk 25`, plain Java 8.
- **Forbidden**: Kotlin, Compose, Leanback, Glide, `java.time`, API-26+ exclusive APIs,
  Media3 > 1.8.1 (1.9+ requires minSdk 23), OkHttp 4.
- Crests load with `BitmapFactory` + `LruCache`; no image libraries.
- Build: `cd android && ./gradlew :app:assembleRelease` (JDK 17, SDK 35).
- Install: `adb install -r android/apk/miptv-max-release.apk`.

## Web rules

- API routes that touch providers must stay on the **Node runtime** (`runtime = "nodejs"`)
  because they use `Buffer`, `crypto` and long timeouts.
- `/api/hls` must stay **signed** (`HLS_SECRET`) and must reject private/local URLs.
  Never turn it into an open relay.
- Do not transcode or download full matches server-side. The proxy only rewrites
  playlists and streams segments (fallback), because Vercel bills egress.
- Keep the crest pack in sync: after changing Android art run
  `cd web && npm run crests:sync` (regenerates `src/lib/crests.generated.ts`).
- If you change the catalog, filters or dedupe rules, change **both** the Java and
  TypeScript implementations.
- Verify before commit: `cd web && npm run typecheck && npm run build`.
- Deploy: Vercel **Root Directory = `web`**; set `HLS_SECRET`. See
  [`docs/DEPLOY_VERCEL.md`](docs/DEPLOY_VERCEL.md).

## Rules for agents

1. If you touch a scraping/resolution flow, verify it with `curl` first; domains.
2. Preserve offline art: no external crest/logo URLs in cards.
3. Small descriptive commits. Do not commit generated binaries except `android/apk/`.
4. Never commit `.env*`, `HLS_SECRET` or `node_modules/`.
5. Keep the football catalog pure: no NBA/NFL/tennis, women's, U-20 or second
   divisions unless the product decision changes explicitly.

Details: [`docs/WEB.md`](docs/WEB.md), [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md),
[`docs/RESEARCH.md`](docs/RESEARCH.md).
