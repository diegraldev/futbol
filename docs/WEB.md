# Web client — Mi Fútbol TV

A full TypeScript port of the Android client, running on **Next.js 16 (App Router)**
and deployable on **Vercel** with no database and no machine of your own.

Production: <https://mi-futbol-tv.vercel.app>

## Why it works on Vercel

- The heavy work is **plain HTTP fetching**: agenda JSON, ESPN scoreboard and the
  provider pages. That fits a serverless function perfectly.
- Playback is **not** proxied by default: the verified CDNs answer
  `access-control-allow-origin: *`, so the browser plays the `.m3u8` directly with
  hls.js. Vercel only serves the app and resolves links.
- When a signal needs a `Referer`, is HTTP-only or does not send CORS, the signed
  `/api/hls` route acts as a fallback. It rewrites playlists and streams segments,
  so keep an eye on egress if you use it a lot (Hobby includes 100 GB/month).
- Nothing is persisted server-side: tokens and manifests are resolved at play time
  and cached for seconds at most.

## Architecture

```
Browser (React 19 + hls.js)
  │
  ├─ GET  /api/agenda ──────►  serverless function
  │                             ├─ diaries.json        (playable matches)
  │                             ├─ streamx eventos.json (event servers)
  │                             └─ ESPN scoreboard ×3  (calendar + truth)
  │                             → catalog → dedupe → verify → sort
  │
  ├─ POST /api/stream ──────►  provider page → iframe/JS → .m3u8
  │                             → probe quality → mirrors → signed proxy URLs
  │
  ├─ GET  /api/channels ────►  curated 24/7 channel list
  │
  └─ GET  /api/hls?u&r&e&s ─►  signed HLS fallback
                                manifest rewritten (URIs → signed proxy)
                                segments streamed from the CDN
```

### Agenda route

`src/lib/agenda.ts` runs the three lanes with `Promise.all` (each with its own
timeout), then:

1. `verifyWithEspn(games)` — marks matches that already finished and corrects
   kickoff times (fixes the known +24 h re-dating of the feed).
2. `deduplicate()` — fuzzy team similarity (`teamSim ≥ 0.8`) + kickoff within 6 h;
   the playable card wins and keeps its provider links.
3. `sortMatches()` — LIVE → UPCOMING → FINISHED, league prestige, kickoff.

The response is cached in-process for 45 s and at the edge with
`s-maxage=45, stale-while-revalidate=240`. The UI refreshes every 150 s and when
the tab becomes visible.

### Stream route

`src/lib/stream/resolver.ts` is a direct port of `StreamResolver.java`:

- browser UA (Googlebot for `la18hd`), origin Referer;
- JS redirects, one iframe hop, plain `.m3u8`, generic `atob` mining and the
  streamx digit obfuscator;
- quality probe: `2` playlist with segments, `1` static playlist, `0` dead;
- failover to the same channel slug on `streamtp99a.sbs`, `tvf90.com`, `la18hd.su`
  and `streamxhd1.com`;
- rejects DRM (`/drm/`) and private hosts. Max 3 agenda links / 6 results.

`POST /api/stream` accepts `{ entries: ["url|Label", …] }` or
`{ channel: { slug, provider } }`. Results are cached for 12 s because manifest
tokens rotate.

### Signed proxy

`/api/hls` only accepts requests signed by `/api/stream` (HMAC-SHA256 with
`HLS_SECRET`, 2 h expiry, bound to the Referer). Playlists are rewritten line by
line; `URI="…"` attributes in `EXT-X-KEY`, `EXT-X-MAP` and `EXT-X-MEDIA` are
rewritten too. Segments are streamed with the provider headers and CORS enabled.
`OPTIONS`/`HEAD` are supported. Private IPs, `localhost` and `.internal` hosts are
rejected.

### Client

- `Home.tsx`: state, tabs, filters, sections, favorites (`localStorage`), deep
  links, auto-refresh, toasts.
- `MatchCard.tsx` / `ChannelCard.tsx`: crest + league emblem + LIVE minute +
  sources + favorite star.
- `Player.tsx`: hls.js with fatal-error → proxy → next source failover, 8 s stall
  watchdog, source picker, PiP, fullscreen, live edge, wake lock, keyboard
  shortcuts, copy link.
- `Crest.tsx` / `leagues.ts`: offline art from `/public`, aliases generated from
  `CrestCache.java` (804 aliases).

## Local development

```bash
cd web
npm install
npm run dev          # http://localhost:3000
npm run typecheck
npm run build && npm start
```

Optional environment:

| Variable | Purpose |
|---|---|
| `HLS_SECRET` | HMAC secret for the proxy. Any long random string. |

Create `.env.local` (never commit) or set it in Vercel → Settings → Environment
Variables.

## Sync with Android

The art pack and alias map live in the Android app:

```bash
cd web
npm run crests:sync
```

This copies `android/app/src/main/assets/crests/*` → `web/public/crests`,
`drawable-nodpi/league_*.png` → `web/public/leagues`, and regenerates
`src/lib/crests.generated.ts` from `CrestCache.java`.

## Known limitations

- **Geo-blocking**: some providers restrict by country. The UI reports the failure
  and offers another mirror; a VPN on the client is the only workaround.
- **DRM** streams (`/drm/`, DASH + ClearKey) are skipped: hls.js cannot play them.
- **Vercel egress**: prefer direct playback. The proxy exists for stubborn signals.
- **No server-side M3U export** (still available in the Android client).
- Reminders are not implemented yet; favorites persist locally.
- Provider pages contain ads and redirects; only the final manifest is used.
