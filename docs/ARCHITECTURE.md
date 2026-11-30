# Architecture — Mi Fútbol TV

## Data flow

```
AgendaScraper.scrapeAll()
  ├─ futbol-libre.app/futbollibre   (real, server-side agenda)
  ├─ futbol-libre.app/agenda
  ├─ rojadirecta.st, tvrojadirecta.info, pirlotv.la, alangulotv.cx
  │
  ├─ parseFutbolLibreApp()  → cards: data-source-instant + <strong>league: home vs away</strong>
  ├─ formatTime()           → converts ISO to Ecuador time (UTC-5)
  └─ sortByLeague()         → top 5 leagues first, everything else under "OTROS"

MatchStore.save()  → JSON in SharedPreferences (offline cache)

MainActivity → RecyclerView (3 columns) + league chips con emblema
  └─ MatchAdapter → real crest (CrestCache) or initials (CrestDrawable)
                  → "● EN VIVO 74'" badge (EcuTime) in red #FF3D3D

Tap a match → PlayerActivity
  └─ StreamResolver.resolveForMatch(slug)
       1. /match/<slug>                     → data-source IDs (skip server-1)
       2. /api/direct-playback.php?type=event&slug&source  → JSON url
       3. base64 of ?r=                     → provider URL
       4. provider                          → regex .m3u8
  └─ ExoPlayer HlsMediaSource + DefaultHttpDataSource (UA)
  └─ automatic failover across sources
```

## Components

| Class | Responsibility |
|---|---|
| `AgendaScraper` | Sources, HTML parsing, normalization, league ordering |
| `StreamResolver` | Generic mining (regex/base64/RSC) **and** the verified `resolveForMatch` flow |
| `Match` | POJO: time, `kickoffIso`, league, teams, url, links |
| `MatchStore` | Lightweight JSON persistence (SharedPreferences) |
| `EcuTime` | UTC-5 + LIVE / UPCOMING / FINISHED classification |
| `CrestCache` | PNG crests from `assets/crests/` with an `LruCache` (32 entries) |
| `CrestDrawable` | Fallback: circle with initials and a deterministic color |
| `HlsProxyService` | NanoHTTPD `0.0.0.0:48914` — HLS proxy with headers for external players |
| `M3UExportActivity` | Writes `/sdcard/Download/miptv-max.m3u` |

## Technical decisions

- **No Glide**: loading one static image does not justify ~500 KB of DEX or its global cache.
- **No Leanback/Compose**: vanilla RecyclerView is the lightest option for API 25.
- **R8 enabled**: APK ~2.5 MB (less pressure on 540 MB free).
- **Port 48914**: 48913 is used by `livetv-android`, so they do not collide.
- **Host allowlist** in the proxy (prevents an open SSRF on the LAN).
- **`allowBackup=false`** and no unnecessary storage permissions.

## Known limitations

- `server-1` = DASH + ClearKey DRM → not playable with ExoPlayer 1.8.1.
- `.m3u8` tokens expire (~15 h); always resolve at play time.
- Scraping domains rotate: if a source fails, check `docs/RESEARCH.md` and update `DEFAULT_SOURCES`.
- Some teams have no crest in the pack → initials fallback.
