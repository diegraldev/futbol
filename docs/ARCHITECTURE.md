# Architecture — Mi Fútbol TV

Two clients, one data model: the Android app (`android/`, Java 8 / API 25) and the
web app (`web/`, Next.js 16 / TypeScript). The business logic is ported 1:1.

## Data flow (current, December 2026)

```
Diary JSON  api.wqxag.com/diaries.json        → playable matches (provider embeds)
Streamx     streamxhd1.com/eventos.json       → per-event servers
ESPN        site.api.espn.com/…/scoreboard    → calendar + official time/state
        │
        ├─ curated catalog (slugs + Spanish name patterns, exclusions)
        ├─ fuzzy dedupe (teams + kickoff within 6 h, playable card wins)
        ├─ ESPN verification (marks already-played matches, fixes +24 h re-dating)
        └─ sort: LIVE → UPCOMING → FINISHED, league prestige, kickoff
        │
        ├─ Android: MatchStore (SharedPreferences JSON cache)
        └─ Web:     /api/agenda (45 s memory cache + edge cache)
```

Times are always converted to **America/Guayaquil (UTC-5)** before display.

## Playback flow

```
provider page (tvf90.com/1.php?stream=X)
  ├─ browser UA (Googlebot for la18hd), origin Referer
  ├─ JS redirect / one iframe hop (/5.php)
  ├─ plain .m3u8 | streamx obfuscator (atob → digits − k → char)
  ├─ probe manifest (2 live, 1 static, 0 dead)
  └─ fallback: same ?stream=slug on streamtp99a, tvf90, la18hd, streamxhd1
        │
        ├─ Android: ExoPlayer HlsMediaSource + failover + local NanoHTTPD proxy
        └─ Web:     hls.js direct → signed /api/hls proxy → next source
```

`/match/<slug>` (futbol-libre.app) remains as a legacy branch in both resolvers;
the domain is dead (NXDOMAIN). DRM/DASH providers are skipped.

## Android components

| Class | Responsibility |
|---|---|
| `AgendaScraper` | Sources, parsing, catalog, dedupe, ESPN verification, ordering |
| `DiarySource` / `StreamxSource` | JSON agenda lanes |
| `StreamResolver` | Provider page → manifest chain, mirrors, obfuscator, ranking |
| `Match` | POJO: time, `kickoffIso`, league, teams, links, lifecycle |
| `MatchStore` | JSON persistence in SharedPreferences |
| `EcuTime` | UTC-5 + LIVE/UPCOMING/FINISHED classification |
| `CrestCache` / `CrestDrawable` | Offline crests + procedural fallback |
| `LeagueLogos` | Real competition emblems by keyword |
| `HlsProxyService` | NanoHTTPD `0.0.0.0:48914`, HLS proxy with headers |
| `M3UExportActivity` | Writes `/sdcard/Download/miptv-max.m3u` |

## Web components

| Module | Responsibility |
|---|---|
| `src/lib/sources/*` | Diary, Streamx and ESPN lanes (ports of the Java sources) |
| `src/lib/catalog.ts` | Whitelist/exclusions, canonical names, rank, categories |
| `src/lib/agenda.ts` | Parallel lanes, dedupe, verification, cache |
| `src/lib/stream/resolver.ts` | Provider resolver, quality probe, mirrors |
| `src/lib/stream/sign.ts` | HMAC signatures + expiry for `/api/hls` |
| `src/app/api/*` | Agenda, channels, stream resolution and HLS proxy |
| `src/components/Home.tsx` | Tabs, filters, sections, favorites, deep links |
| `src/components/Player.tsx` | hls.js, failover, OSD, PiP, fullscreen, shortcuts |
| `src/lib/crests.ts` + `crests.generated.ts` | 565 crests + 804 aliases |

## Technical decisions

- **Android, no Glide**: one static image does not justify ~500 KB of DEX.
- **Android, no Leanback/Compose**: vanilla RecyclerView is the lightest option for
  API 25 and 1.5 GB of RAM.
- **Port the logic, not the UI**: the web reuses catalog/time/dedupe rules exactly.
- **Web, direct HLS first**: the CDNs allow CORS; the proxy is only a fallback and is
  signed to avoid an open relay.
- **No database**: both clients are stateless; the agenda is rebuilt per request.
- **Offline art**: crests and league emblems ship with both clients.

## Known limitations

- Providers rotate domains and expire tokens; resolution always happens at play time.
- Some CDNs geo-block; the client can only offer another mirror.
- DRM/DASH (ClearKey) is not playable in hls.js or ExoPlayer 1.8.1.
- The web proxy consumes Vercel bandwidth; prefer direct playback.
- Some teams have no crest in the pack → initials fallback.

See [`WEB.md`](WEB.md), [`DEPLOY_VERCEL.md`](DEPLOY_VERCEL.md) and
[`RESEARCH.md`](RESEARCH.md).
