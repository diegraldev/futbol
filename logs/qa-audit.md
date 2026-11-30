# QA Audit — Mi Fútbol TV (`tv.miptv.max`)

**Date:** Mon 30 Nov 2026, ~17:45–18:05 ECU (UTC−5)
**Device:** AFTMM (mantis) `192.168.1.40:5555`, Fire OS 6.7.1.1 (API 25), installed APK `2.0-max`
**Scope:** Fire TV cleanup, live match + 24/7 channel playback, crest coverage.
**No Java/XML source was modified.**

---

## 1. Fire TV cleanup — DONE

| Package | Action | Result |
|---|---|---|
| `com.livetv.app` (LiveTV, v4.6.1, installed 30-nov 00:56) | `adb uninstall` | ✅ `Success`, gone from `pm list packages -3` |

Untouched as required: `tv.miptv.max`, `tv.dumbtv.home`, `dnsfilter.android`
(other 3rd-party apps left alone: `org.smarttube.stable`, `com.github.razenfr.xtratv`,
`tv.mxliptv.app`, `ar.tvplayer.tv`, `io.github.jqssun.airplay`, `com.esaba.downloader`, `com.stremio.one`).

---

## 2. Real-device playback (logcat `MediaCodecLogger`)

| Content | Source | Result | Codec / video bitrate |
|---|---|---|---|
| **ESPN** (24/7) | `stream=espn` | ✅ Real video (Vélez–Independiente) | `HW.video.avc` **1280×720**, 1121–1435 kbps, AAC 64–66 kbps |
| **Fox Sports 1** (24/7) | `stream=fox1ar` | ✅ Real moving video (RMSE 0.152 between frames) | `HW.video.avc`, 1270–1529 kbps |
| Internacional vs RB Bragantino | `Premiere2` | ❌ **Static "PREMIERE" ident** | 110 kbps, RMSE **0.000** (no motion) |
| Mirassol vs Athletico-PR | `Premiere4` | ❌ **Static "PREMIERE" ident** | 74 kbps, RMSE 0.0004 |
| Corinthians vs Grêmio | `Amazon1` | ❌ **Static "PREMIERE" ident → wrong channel** | 74 kbps |
| **DAZN 1** (24/7) | `stream=dazn1` | ⚠️ Graceful failure: "Ninguna señal está disponible…" | `ExoPlaybackException 2004 Source error` |

Process health during playback: 47 threads, VmRSS 134 MB — comfortable on the 1.5 GB stick.
HW AVC decoder initialises in ~250 ms; first frame render ~4 s after activity start.

---

## 3. Matches — 16 tested, 7 playable / 9 with no usable source

Flow used (identical to `StreamResolver`): `/match/<slug>` → `data-source`/`data-provider`
→ `api/direct-playback.php?type=event` → base64 `?r=` → provider page → `.m3u8` → **segment fetch + ffprobe**.

### Playable (manifest served real TS segments)
| Match | Status | Sources that worked |
|---|---|---|
| Deportes Concepción vs Universidad Chile | LIVE | Tntsportscl |
| Internacional vs RB Bragantino | LIVE | Premiere2 *(static ident)* |
| Mirassol vs Athletico-PR | LIVE | Premiere4 *(static ident)* |
| Medellín vs Once Caldas | UPCOMING | Win Sports Plus |
| Boca Juniors vs Gimnasia La Plata | UPCOMING | Disney5, Tntar, ESPN 1 |
| Panthers vs Buccaneers (NFL) | UPCOMING | ESPN 2, ESPN Deportes |
| Cruz Azul vs León | UPCOMING | Tudnus, TUDN MX |

### No playable source
| Match | Cause |
|---|---|
| Brasil vs México · Chile vs Rep. Dominicana · Toros vs Leones | provider page has no `.m3u8` |
| Pittsburgh, NY Rangers, Detroit, Charlotte (NBA/NHL) | `server-1` only (DASH+ClearKey) or provider **HTTP 403** |
| Tampa Bay vs Carolina | **all** sources are `server-1` (DASH/DRM) |
| Universidad Católica vs Huachipato | manifest **HTTP 500** (Max4) |

### Patterns worth noting
- `server-1` (DASH + ClearKey) is present on 5 of 16 events and is correctly skipped — but when it is the *only* source the match is dead in the app (Tampa Bay, 4 NHL/NBA games).
- Some providers return **HTTP 403** to our UA from this network (streamxhd-family) — 4 games affected.
- Every resolved match playlist is **LIVE, 4-segment window, 5–6 s segments**, `MEDIA-SEQUENCE` advances every poll → genuine live edge, no looping.

---

## 4. 24/7 channels — 10 / 15 working

All working channels were verified end-to-end: media playlist → 4 distinct segments → full segment download (~0.8–1.4 MB) → ffprobe → one decoded frame.

| Slug | Result | Resolution | Video bitrate | Seg size |
|---|---|---|---|---|
| `espn` | ✅ | 1280×720 h264 | ~1.7 Mbps | 872 KB–1.05 MB |
| `espn2` | ✅ | 1280×720 h264 | ~1.75 Mbps | 1.07–1.22 MB |
| `espn3` | ✅ | 1024×576 h264 | ~1.5 Mbps | 0.96–1.20 MB |
| `espn4` | ✅ | 1280×720 h264 | ~1.5 Mbps | 0.83–1.27 MB |
| `tntar` | ✅ | 1024×576 h264 | ~1.6 Mbps | 1.19–1.25 MB |
| `dsports` | ✅ | 1024×576 h264 | ~1.7 Mbps | 0.97–1.05 MB |
| `winplus` | ✅ | 854×480 h264 | ~1.65 Mbps | 0.96–1.36 MB |
| `fox1ar` | ✅ | 1024×576 h264 | ~1.7 Mbps | 1.20–1.29 MB |
| `fox2ar` | ✅ | 1024×576 h264 | ~1.8 Mbps | 1.11–1.40 MB |
| `liga1max` | ✅ | 858×480 h264 | ~1.14 Mbps | 0.66–1.04 MB |
| `tycsports` | ❌ manifest **HTTP 500** | — | — | — |
| `dsports2` | ❌ manifest **HTTP 500** | — | — | — |
| `dazn1` | ❌ manifest **HTTP 404** | — | — | — |
| `m_laliga` | ❌ manifest **HTTP 404** | — | — | — |
| `golperu` | ❌ manifest **HTTP 404** | — | — | — |

**Root cause (important):** `streamtp99a.sbs/global1.php?stream=<anything>` answers **HTTP 200 for every slug** and always emits an `.m3u8`; only the CDN behind it 404s. So a *page-level* check can never detect a dead channel — the failure only appears at manifest fetch. Current `StreamResolver.probeProvider` already follows that far, so the app fails cleanly, but **5 of the 15 curated slugs are simply dead upstream.**

**Quick win found:** `stream=tyc` is alive (200, 4 segments, 1.22 MB TS, real TyC Sports). Mapping `tycsports → tyc` recovers that channel. No working alias found for `dsports2`, `dazn1`, `m_laliga`, `golperu` (tried `dazn`, `movistarlaliga`, `golperu2`, `dsports1`, `mlaliga`, `laliga`, `dazn1hd`, … all 404).

### Duplicate / wrong-channel checks
- Perceptual frame hashes of all 10 working channels: **all distinct** → no duplicate feeds.
- ESPN 2 and DSports were both showing Man Utd–Brentford: legitimate simulcast, not a mapping bug.
- **Confirmed wrong mapping:** the source labelled **`Amazon1`** serves a **Premiere** feed (same ident as Premiere2/4) — upstream labelling error in futbol-libre.
- No tiny-bitrate or looping segments on the 10 live channels; window is only 4 segments (~20 s), which is tight but valid.

### Token lifetime
A segment resolved at 22:45 returned **404 when re-fetched at 22:52 (~7 min)**. Resolve at play time (already the rule) and expect a stall/failover if playback is paused more than a few minutes.

---

## 5. Crest audit

Assets: **310** PNGs · aliases in `CrestCache.java`: **387** · agenda teams today: **93**.

| Group | Teams | With real crest | Coverage |
|---|---|---|---|
| **Football** | 51 | 38 | **74.5 %** |
| Non-football (NBA/NHL/NFL/FIBA/padel) | 42 | 0 | 0 % |
| **Total** | 93 | 38 | 40.9 % |

### Missing football crests (13)
| League | Team | Slug produced |
|---|---|---|
| Championship | Cardiff City | `cardiff-city` |
| Championship | Swansea City | `swansea-city` |
| LaLiga 2 | Almería | `almeria` |
| LaLiga 2 | Sporting Gijón | `sporting-gijon` |
| LaLiga SmartBank | Real Oviedo | `real-oviedo` |
| LaLiga SmartBank | Celta de Vigo II | `celta-vigo-ii` |
| Segunda División | 2 Celta de Vigo II | `2-celta-vigo-ii` |
| Segunda División | Oviedo 2 | `oviedo-2` |
| Liga Colombia | Leones de Barranquilla | `leones-barranquilla` |
| Liga Colombia | Toros de Sincelejo | `toros-sincelejo` |
| Super Lig | BB Erzurumspor | `bb-erzurumspor` |
| Primera División | Universidad Chile | `universidad-chile` |
| Primera División | Univ. Concepción | `univ-concepcion` |

### 🔧 Alias-only fixes (the PNG is already in the pack — cheapest wins)
The last two rows are **not** missing art, only missing aliases:

| Agenda name | Produced slug | Existing asset |
|---|---|---|
| `Universidad Chile` | `universidad-chile` | **`universidad-de-chile.png`** |
| `Univ. Concepción` | `univ-concepcion` | **`universidad-de-concepcion.png`** |
| `Celta de Vigo II`, `2 Celta de Vigo II` | `celta-vigo-ii`, `2-celta-vigo-ii` | `celta-vigo.png` (prefix rule won't reach it) |

`Deportes Concepción`, `Técnico Universitario`, `Universitario`, `Universidad Católica`,
`Vasco da Gama`, `Atlético Mineiro`, `Unión La Calera`, `Sporting de Braga` etc. already resolve correctly.

### Non-football noise
Today's agenda is **44 % non-football** (NBA 15, NHL 12, FIBA 6, NFL 4, "Sports" padel/tennis 2 + others). These will always show initials — consider a filter or an explicit "not a football event" icon instead of a fake crest.

---

## 6. Leagues present in today's agenda (23)

NBA (15) · NHL (6) · Brasileirão (6) · Primeira Liga (3) · Primera División (3) · FIBA Copa Mundial (3) ·
Sports (2) · NFL (2) · Primera A · Championship · Super Lig · LaLiga SmartBank · Ligue 1 · Serie A ·
LaLiga · LaLiga 2 · Liga 1 · Liga Ecuador · Liga Profesional · Liga BetPlay · Liga Colombia · Liga MX · Segunda División

Note: `LaLiga`, `LaLiga 2` and `LaLiga SmartBank` are three *different* labels for Spanish football —
`normalizeLeagueCategory()` folds the last two into `OTROS` (only `"laliga"`/`"la liga"` match).

---

## 7. UI issues seen on the device

1. **Misleading empty state.** With tab *En Vivo (7)* + league chip *Bundesliga* still active, the grid shows
   *"No hay partidos en vivo ahora mismo. Prueba con «Hoy»…"* while the header simultaneously reads
   *"0 partidos · 7 en vivo"*. The chip filter is the real cause; the copy blames live availability.
   (Selecting *Todas* immediately restored 7 live cards.)
2. **Match minute is raw elapsed time.** `EcuTime.clasificar()` computes `(now − kickoff)/60` with no
   half-time adjustment, so a 21:30 UTC kickoff displayed **86'** at 22:56 UTC (real match clock ≈ 71').
3. **Installed APK is stale vs. the working tree.** The device build (`2.0-max`) only knows the old
   138-crest pack, so Internacional / RB Bragantino / Mirassol / Corinthians / Grêmio all render as
   letter badges even though the current tree (310 assets) covers them. Rebuild + reinstall to see the new art.
   Same for branding: the device still shows **"MIPtv MAX"** while `AGENTS.md` now says **"Mi Fútbol TV"**.
4. Chips/hero focus order is awkward with a D-pad (hero → leagues → tabs; the tab row is skipped going down).
   Not a defect, but it makes the remote feel unpredictable.

---

## 8. Recommended actions (priority order)

1. **Fix the 5 dead channels**: map `tycsports → tyc`; drop or replace `dsports2`, `dazn1`, `m_laliga`,
   `golperu` (validate by fetching the *first segment*, not the manifest — the provider returns 200 for everything).
2. **Add the 3 alias rules** for `universidad-de-chile`, `universidad-de-concepcion`, `celta-vigo` (free crests).
3. **Flag placeholder feeds**: detect a near-static stream (video bitrate < ~150 kbps or identical frames over
   ~10 s) and show "señal no disponible" instead of a green EN VIVO badge — this is exactly what the
   Brasileirão / Premiere cards are doing right now.
4. Add crests for Championship (Cardiff, Swansea), LaLiga 2 (Almería, Sporting Gijón, Real Oviedo) and
   Colombian clubs (Leones, Toros); everything else football is already covered.
5. Rebuild + reinstall the APK on 192.168.1.40 to ship the 310-crest pack and the new branding.
6. Fix the empty-state copy to name the active filter, and subtract half-time from the displayed minute.

---

### Raw data
`/tmp/opencode/qa.json` (matches + channels), `/tmp/opencode/channels_deep.json` (bitrate/ffprobe),
`/tmp/opencode/crest_audit.json` (per-team slugs), decoded frames in `/tmp/opencode/frames/` and `/tmp/opencode/frames2/`.
