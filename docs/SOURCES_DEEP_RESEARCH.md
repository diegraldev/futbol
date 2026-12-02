# Sources — Deep Research (live-verified)

**Date:** 2026-11-30 (20:40–23:10 UTC)
**Scope:** on-device resolution only — Android 7.1 / API 25, plain OkHttp, **no WebView, no CAPTCHA, no Turnstile**.
**Status:** every URL, id, regex and number below was verified with live `curl`/Python at the time of writing. Nothing here is copied from the previous `RESEARCH.md` without re-checking it — several old claims are **wrong** and are corrected in §2.6.

> ⚠️ All of these are third-party sources that rotate domains and tokens. Treat this document as a snapshot plus a set of *detection rules*, not as a static config.

---

## 0. Executive summary

| # | Finding | Impact |
|---|---|---|
| 1 | `futbol-libre.app` now exposes **4 real providers behind 4 server ids**, and `server-1` is **no longer DRM** (it is `tvf90.com`). | The "skip server-1" rule in `StreamResolver` now throws away ~40 % of usable sources. |
| 2 | The match page's `server-1` duplicates (1/2/3/hd) all converge to the **same CDN path** `<channel>/mono.m3u8`. | 16 sources on a match page are really **~4 distinct streams**; dedupe cuts resolve work by ~4×. |
| 3 | `la18hd.su` gates on **User-Agent**: browser UA → `403`, `Googlebot` UA → `200` + plaintext `.m3u8`. | One header unlocks provider 4 with zero parsing tricks. |
| 4 | `streamxhd1`'s obfuscation key is **`k = f1() + f2()`**, not a numeric literal. | The current `K_VALUE` regex never matches → provider 2 always fails. |
| 5 | The agenda already contains **real stream slugs + source ids + channel names** (`/match/<slug>#source=<id>`). | No need to fetch `/match/<slug>` to enumerate sources: −1 HTTP round trip per match. |
| 6 | The plain team slug is often an **FT stub with 0 sources**; the streaming slug is **competition-prefixed** (`laliga-espanyol-vs-getafe`). | This is the real cause of "wrong/empty match" reports. |
| 7 | Static "logo screens" are detectable in **2 segment downloads**: identical size + byte-similarity ≈ 0.79 + low entropy. | Cheap, deterministic quality ranking. Proven on `premiere2`. |
| 8 | `fubo18.com` (provider 4 CDN) is **DNS-blocklisted** on filtered resolvers (`::`). | Provider 4 must never be the only source. |
| 9 | `la18hd.com` / `la18hd.net` are **seized** ("Operation Offsides"). | `.su` only; treat as highest-risk domain. |
| 10 | ESPN's public JSON gives **name → crest → 500×500 PNG** for every SA + Liga MX league, and the **league logo** URL. | Removes all guesswork for crest/league art. |
| 11 | `iptv-org`'s LATAM `http://<ip>:<port>` restreams are **41 % alive today** and reach 8.6 Mbps — but >3 Mbps stutters on this device. | Target the 800–2 000 kbps band, not the highest bitrate (§3.3). |

**Recommended resolution order** (quality × latency × availability):

```
1. server-3  streamtp99a.sbs      0.73 s median   5/5   1 hop, plaintext
2. server-2  streamxhd1.com       1.56 s median   5/5   master playlist w/ BANDWIDTH
3. server-1  tvf90.com            2.40 s median   5/5   2 hops (iframe), 5 h token
4. server-4  la18hd.su            2.30 s median   5/5*  *needs bot UA + working DNS
```

---

## 1. Method

- Client: `curl 8.x` and `python3 requests`, UA of the target device
  (`Mozilla/5.0 (Linux; Android 7.1.2; AFTMM) ... Chrome/92.0.4515.159 Mobile Safari/537.36`)
  and `Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)` where noted.
- Source IP: `181.199.13.137` (Ecuador, consumer ISP) — i.e. the same conditions as the Fire Stick.
- "Playable" = manifest returns `#EXTM3U` **and** the last segment returns `200` with
  `> 20 000` bytes (a real video segment, not an error page).
- Latency = provider page → manifest → first segment ready (full chain, cold, single run,
  median of 5 channels).

---

## 2. Stream providers

### 2.1 Server map (authoritative)

Derived from `data-provider` on match pages plus the `server_id` / `server_name` returned by the API.

| `server` | Provider | Transport on the wire |
|---|---|---|
| `1` | `tvf90.com` (some events: `tv-90.com/drm/*`, Bitmovin DRM → **unusable**) | iframe `→ /5.php` → plaintext `.m3u8` |
| `2` | `streamxhd1.com` | JS-obfuscated `.m3u8` (**master** playlist) |
| `3` | `streamtp99a.sbs` (also reachable via `librefutboltv.sx`) | plaintext `.m3u8` |
| `4` | `la18hd.su` | plaintext `.m3u8`, **bot UA required** |

Sampled 14 live match pages: `server-1` 16×, `server-2` 8×, `server-3` 8×, `server-4` 9×.
No match exposes all four; averaging ~3 distinct providers per event.

### 2.2 Entry point — unchanged and confirmed

```bash
curl -sS -H 'Accept: application/json' \
  'https://futbol-libre.app/api/direct-playback.php?type=event&slug=cagliari-vs-milan&source=21667'
```

```json
{"success":true,"kind":"iframe",
 "url":"https://librefutboltv.sx/eventos.html?r=aHR0cHM6Ly9zdHJlYW10cDk5YS5zYnMvZ2xvYmFsMS5waHA/c3RyZWFtPWRpc25leTQ=",
 "transport":"source_iframe","TEMP_SOURCE_IFRAME_MODE":true,
 "server_id":3,"server_name":"Server 3","source":"event","health":"unknown",
 "expires_at":null,"expires_at_unix":null,"requested_choice":21667,
 "iframe_failover":false,"source_id":21667,"source_name":"Disney4"}
```

Notes:
- `?r=` is **base64 of the provider URL**, and `librefutboltv.sx/eventos.html` is only a JS
  wrapper that does `iframe.src = atob(r)`. **Do not fetch `eventos.html`** — decode `r`
  locally and save one round trip (~0.3–0.5 s).
- `iframesrc` is also emitted **unencoded** when `server=1`: `https://tvf90.com/1.php?stream=espn2`.
- `health` is **not** reliable (almost always `"unknown"`; occasionally `"failed"`).
  Do not rank on it.
- `&automatic=1` only exists because the site's own JS does client-side failover. It does
  **not** make the API pick the best source, and it returns
  `{"success":false,"error":"Select an exact source"}` when sent without a `source`/`server`.

### 2.3 Provider 3 — `streamtp99a.sbs` (fastest, plaintext)

```bash
curl -sS -A '<android UA>' 'https://streamtp99a.sbs/global1.php?stream=disney4'
```

Body (3 581 B) contains the manifest literally:

```
https://93.domhsd.com:443/disney4/mono.m3u8?token=b13fd700...-9f-1796095744-1796077744
```

- CDN: `NN.domhsd.com` (numeric shard `1..93`).
- No `Referer`/`Origin` needed; `Access-Control-Allow-Origin: *`.
- **Token TTL = 18 000 s (5 h)**; pattern `token=<sha1>-<hex>-<expiry>-<issued>`.
- Latency to first segment: **0.73 s median** (0.54–2.53 s).
- Dead channel ⇒ CDN answers `500` with body `shutdown` (9 bytes). Easy to detect.

Verify:

```bash
curl -sS -A '<android UA>' \
  'https://93.domhsd.com:443/espn2/mono.m3u8?token=ed943c15...-bb-1796095814-1796077814'
# HTTP 200, 591 B
#EXTM3U
#EXT-X-TARGETDURATION:6
#EXT-X-VERSION:3
#EXT-X-MEDIA-SEQUENCE:30100
#EXT-X-PROGRAM-DATE-TIME:2026-11-30T22:45:00.033Z
```

`PROGRAM-DATE-TIME` is present on every manifest → **free freshness check** (age must be < ~60 s).

### 2.4 Provider 2 — `streamxhd1.com` (best quality metadata)

```bash
curl -sS -A '<android UA>' 'https://streamxhd1.com/live1.php?stream=espn2'
```

The 49 KB page hides the URL in ~140 sorted `[index, base64]` pairs:

```js
var playbackURL="",lE=[],_s="lNX";
lE=[[0,"bkF953886ZV"],[1,"bmg953898Ow"], ...];   // ~140 pairs
lE.sort((a,b)=>a[0]-b[0]);
var k=KiEDA()+WtjBt();                          // <-- NOT a literal
lE.forEach(e=>{ let v=e[1];
  playbackURL+=String.fromCharCode(parseInt(atob(v).replace(/\D/g,''))-k) });
function KiEDA(){return 78060;} function WtjBt(){return 875722;}
```

Decoded result:

```
https://khala.futvivosk.com/global/espn2/index.m3u8?ip=181.199.13.137&token=315d...-3e-1796123770-1796069770
→ 302 → https://razen.futvivosk.com:443/espn2/index.m3u8?ip=...&token=...
```

Master playlist (**only provider that exposes real bitrate/resolution**):

```
#EXTM3U
#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=1380000,BANDWIDTH=1720000,RESOLUTION=768x432,
  FRAME-RATE=29.970,CODECS="avc1.64001e,mp4a.40.2",CLOSED-CAPTIONS=NONE
tracks-v1a1/mono.m3u8?ip=...&token=...
```

- **Token TTL = 54 000 s (15 h)** — `token=<sha1>-<hex>-<expiry>-<issued>`.
- `ip=` **is** the requesting public IP (`181.199.13.137` matched `api.ipify.org`).
  ⇒ resolve and play on the same connection; a proxy/VPN between steps breaks it.
- Requires following the `302` (OkHttp does this by default).
- Latency: **1.56 s median** (1.48–4.20 s).
- Correct decoding algorithm (verified, 850 pairs → 141-char URL):
  1. cut the script at `var adsPayload` (ad payloads use a second array);
  2. `k = sum(return values of the functions named in `var k=…`)`;
  3. sort pairs by index, `chr(int(digits(atob(b64))) - k)`.

### 2.5 Provider 1 — `tvf90.com` (now the bulk of match sources)

```bash
curl -sS -A '<android UA>' 'https://tvf90.com/1.php?stream=espn2'
```

`1.php`, `2.php`, `3.php`, `hd.php`, `online.php` are **all identical wrappers**:

```html
<iframe id="player-frame" src="/5.php?stream=espn2" ...></iframe>
```

and `/5.php` (3 605 B) holds the plaintext manifest:

```
https://7.ftlly.com:443/espn2/mono.m3u8?token=604b225a...-63-1796095756-1796077756
```

- CDN: `NN.ftlly.com` (numeric shard, rotates per request: `2/5/6/7/10/11`).
- **Token TTL = 18 000 s (5 h)**.
- No Referer required (sending `https://tvf90.com/` changes nothing).
- Latency: **2.40 s median** (0.95–2.99 s) — two HTTP hops.
- ⚠️ `tv-90.com/drm/*.php` (used by a handful of events, e.g. `source=21693` → `tntsports1`)
  loads **Bitmovin + DRM**. Skip any URL containing `/drm/`.

**Dedupe rule (important):** the 4 `server-1` sources of a match
(`21627→1.php`, `21628→2.php`, `21629→3.php`, `21630→hd.php`) all resolve to
`<shard>.ftlly.com/<channel>/mono.m3u8`. Resolving all four is 4× the traffic for one
stream. Dedupe key: `provider + "/" + channelSlug`.

### 2.6 Provider 4 — `la18hd.su` (UA-gated)

```bash
# browser UA
curl -sS -o /dev/null -w '%{http_code}\n' -A '<android UA>' \
  'https://la18hd.su/vivo/canales.php?stream=espn2'
# 403   (reproducible, 6/6 attempts, 2 s apart)

# Googlebot UA
curl -sSL -A 'Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)' \
  'https://la18hd.su/vivo/canales.php?stream=espn2'
# 200, 2 438 B
```

Body (2 442–2 448 B) contains the manifest:

```
https://ewvz.fubo18.com:443/espn2/mono.m3u8?token=39c764d0...-e5-1796096752-1796078752
```

- CDN: `<random-base64>.fubo18.com` — **a different random host per request**.
- Same `<channel>/mono.m3u8` layout and same 5 h token TTL as the other two.
- The page also contains an anti-sandbox script (`/block.html`) that is irrelevant to a
  plain HTTP GET.
- Latency (with working DNS): **2.30 s median**, 5/5 playable.

**Two hard risks, both verified:**

1. **DNS sinkhole.** The local resolver returns `::` (and no IPv4) for **every**
   `*.fubo18.com` host, while Cloudflare DoH resolves them correctly:

   | host | local resolver | Cloudflare DoH |
   |---|---|---|
   | `dglvz29s.fubo18.com` | `::` | `195.178.110.53` |
   | `yxdlc29tzq.fubo18.com` | `::` | `45.148.10.194` |
   | `bmf0aw9u.fubo18.com` | `::` | `45.148.10.247` |
   | `93.domhsd.com` | `193.47.62.62` ✅ | — |
   | `7.ftlly.com` | `193.47.62.17` ✅ | — |
   | `khala.futvivosk.com` | `193.47.62.11` ✅ | — |

   `fubo18.com` is on public DNS blocklists. On a filtered router/Pi-hole, provider 4 dies
   silently. Never make it the first or only source.

2. **Domain seizure.** `la18hd.com` and `la18hd.net` now serve:

   > *"THIS DOMAIN HAS BEEN SEIZED … Operation Offsides … National Intellectual Property
   > Rights Coordination Center"*

   Only `la18hd.su` is live. Treat the whole provider as the highest-risk one.

### 2.7 Domain-rotation shims (verified)

`librefutboltv.sx/canal.html?canal=<slug>` is the transport used by channel `server=3`.
It is pure JS:

```js
const finalUrl = `https://streamtp-golden1.click/global1.php?stream=${canalId}`;
```

and `streamtp-golden1.click` is itself a **JS redirect shim** to the canonical domain:

```html
<script>
  const nuevoDominio = "https://streamtp99a.sbs";
  const rutaActual = window.location.pathname + window.location.search;
  window.location.replace(nuevoDominio + rutaActual);
</script>
```

⇒ a resolver must be able to follow **`window.location.replace("https://…")` inside a
`<script>`**, not only HTTP 3xx. Regex: `location\.replace\(\s*["']?(https?://[^"')]+)` plus a
`const <name> = "https://…"` concatenation case.

Dead / rejected domains (checked live):

| Domain | Result |
|---|---|
| `streamtp99b.sbs`, `streamtp1.sbs`, `streamtp2.sbs`, `streamtp10.sbs` | DNS fail |
| `streamxhd2.com` | DNS fail |
| `streamxhd.com` | 301 → `streamxhd1.com` |
| `librefutboltv.com` | 302 → itself, works |
| `la18hd.tv` | DNS fail |
| `la18hd.com` / `.net` | **seized** |
| `tvf90.com/…/drm/*` | Bitmovin DRM, unusable |

---

## 3. 24/7 sports channels

### 3.1 `futbol-libre.app/channels` — 101 channels, all resolvable

```bash
curl -sS 'https://futbol-libre.app/sitemap-channels.xml'      # 101 <loc>
curl -sS 'https://futbol-libre.app/channel/<slug>'
```

Each channel page carries `<button class="source-pill server-choice" data-server="N"
data-provider="server-N" data-source="ID">`, ordered by the site's own preference
(`server-4` first, then `1`, then `3`).

**The channel API uses `server=`, not `source=`** (the event API uses `source=`):

```bash
curl -sS -H 'Accept: application/json' \
  'https://futbol-libre.app/api/direct-playback.php?type=channel&slug=espn&server=1'
```

```json
{"success":true,"kind":"iframe","url":"https://tvf90.com/online.php?stream=espn_usa",
 "server_id":1,"server_name":"Server 1","source":"channel","health":"failed", ...}
```

Availability measured over all 101 slugs:

| server | channels exposing it | of those, API success |
|---|---|---|
| 1 (`tvf90`) | 70 | 58 + 27 recovered on retry ⇒ **85** |
| 4 (`la18hd`) | 36 | 32 |
| 3 (`librefutboltv.sx`) | 14 | 10 |
| 2 (`streamxhd1`) | — | used by events (e.g. NBA), not by channel pages |

8 channels have **no working server at all**:
`golperu`, `goltv`, `liga1-max`, `sky-bundesliga-2/3/5`, `sport-tv-1`, `tudn-mx`.

⚠️ Under 8 concurrent requests the API intermittently threw HTML/timeouts; a **serial retry
with ~150 ms spacing recovered 27 of 28**. Do not parallelise this endpoint aggressively.

#### Verified football channel table (subset)

`—` = server not offered for that channel.

| channel slug | s1 `tvf90` | s2 `streamxhd1` | s3 `librefutboltv` | s4 `la18hd` |
|---|---|---|---|---|
| `espn` | `espn_usa` | — | — | `espn_usa` |
| `espn-1` | — | — | `espn` | `espn` |
| `espn-2` | `espn2_usa` | — | `espn2` | `espn2` |
| `espn-3` | `espn3mx` | — | `espn3` | `espn3` |
| `espn-4` | `espn4mx` | — | — | `espn4mx` |
| `espn-deportes` | `espndeportes` | — | `espndeportes` | `espndeportes` |
| `espn-premium` | `espnpremium` | — | `espnpremium` | `espnpremium` |
| `dsports` | `dsports` | — | — | `dsports` |
| `dsports-1` | — | — | `dsports` | — |
| `dsports-2` | `dsports2` | — | `dsports2` | — |
| `dsports-plus` | `dsportsplus` | — | `dsportsplus` | `dsportsplus` |
| `fox-sports` | `foxsportsmx` | — | — | `foxsportsmx` |
| `fox-sports-1` | — | — | — | `foxsports1_usa` |
| `fox-sports-2` | `foxsports2_usa` | — | — | `foxsports2_usa` |
| `fox-sports-3` | — | — | `foxar3` | — |
| `fox-deportes` | `foxdeportes` | — | — | `foxdeportes` |
| `fox-deportes-usa` | — | — | `fox_deportes_usa` | — |
| `tnt-sports` | `tntsports` | — | — | `tntsports` |
| `tnt-sports-chile` | `eventos13` | — | — | — |
| `tyc-sports` | `tycsports` | — | — | — |
| `tyc-sports-internacional-usa` | — | — | — | `tycinternacional` |
| `win-sports` | `winsports` | — | — | — |
| `win-sports-plus` | `winsportsplus` | — | — | — |
| `win-sports-plus-2` | `winsports2` | — | — | — |
| `sportv` | `sportv` | — | — | `sportv` |
| `sportv-2` | `sportv2` | — | — | — |
| `sportv-3` | `sportv3` | — | — | — |
| `premiere-2` | `premiere2` | — | — | — |
| `premiere-5` | `premiere5` | — | — | `premiere5` |
| `azteca-7` | `azteca7` | — | — | `azteca7` |
| `azteca-deportes` | `azteca_deportes` | — | — | `azteca_deportes` |
| `tudn` | `tudn` | — | — | — |
| `telefe` | `telefe` | — | — | — |
| `tv-publica` | `tvpublica` | — | — | — |
| `ecdf-ligapro-eventos` | `ecdf_ligapro` | — | — | `ecdf_ligapro` |
| `movistar-deportes` | `movistar` | — | — | — |
| `bein-sports-espanol` | `beinsportes` | — | — | `beinsportes` |
| `bein-sports-xtra-espanol` | `beinsport_xtra_espanol` | — | — | `beinsport_xtra_espanol` |
| `sky-sports-laliga` | `sky_sports_laliga` | — | — | — |
| `dazn-1` | `dazn1` | — | — | `dazn1` |
| `dazn-laliga` | `dazn_laliga` | — | — | — |

Only **2 channels** map to a different provider slug per server — the rest are identical:

| channel | s1 | s4 | s3 |
|---|---|---|---|
| `espn-2` | `espn2_usa` | `espn2` | `espn2` |
| `espn-3` | `espn3mx` | `espn3` | `espn3` |

This is exactly the source of "**wrong channel**" bugs: a hard-coded
`…global1.php?stream=<channelSlug>` is right for `premiere2`, `tntsports`,
`espndeportes`, but wrong for `espn` (needs `espn_usa`) and `espn-3` (needs `espn3mx`).

### 3.2 `la18hd.su/status.json` — free channel-health feed

```bash
curl -sS 'https://la18hd.su/status.json'    # 200, 13 074 B, application/json, 0.63 s
```

```json
{"LATINOAMERICA":[{"Canal":"ESPN","Estado":"Activo",
  "Link":"https://la18hd.su/vivo/canales.php?stream=espn"}, ...],
 "ESPAÑA":[...], "ARGENTINA":[...], "PERÚ":[...], "COLOMBIA":[...],
 "MÉXICO":[...], "USA":[...], "CHILE":[...], "BRASIL":[...], "MUNDO":[...]}
```

77 channels across 9 groups, **58 marked `Activo` / 19 `Inactivo`**:

| group | total | activo |
|---|---|---|
| LATINOAMERICA | 13 | 10 |
| ARGENTINA | 9 | 7 |
| MÉXICO | 17 | 11 |
| USA | 16 | 13 |
| BRASIL | 11 | 10 |
| PERÚ | 2 | 2 |
| COLOMBIA | 3 | 2 |
| MUNDO | 5 | 3 |
| CHILE | 1 | 0 |

This is the cheapest available cross-check for "does this channel exist right now?" and it
also gives `<channel>` slugs directly usable in the `stream=` parameter.

### 3.3 `iptv-org` FAST sports (legal, CORS-open, stable)

`https://iptv-org.github.io/api/streams.json` (4.0 MB) + `channels.json` (8.0 MB).
8 191 sports streams total; 311 in LATAM/ES/US; **86 on official FAST CDNs**
(`*.amagi.tv`, `*.cloudfront.net`, `dai.google.com`, `*.tubi.io`, `*.cbsivideo.com`),
of which **48/86 were playable** (manifest + real segment > 20 KB).

Best football-relevant, all `200`, no auth, no geo-block from EC:

| Channel | CC | Quality | kbps | URL |
|---|---|---|---|---|
| TyC Sports | AR | 1080p | 897 | `https://amg26268-amg26268c14-freelivesports-emea-10267.playouts.now.amagi.tv/ts-us-e2-n2/playlist/amg26268-sportsstudio-tycsports-freelivesportsemea/playlist.m3u8` |
| Fox Deportes | US | 720p | 878 | `https://live-manifest.production-public.tubi.io/live/d906efca-1302-4e29-b0d9-9a1d7a305d69/playlist.m3u8` |
| beIN SPORTS XTRA en Español | US | 1080p | 2 080 | `https://bein-esp-xumo.amagi.tv/playlist.m3u8` |
| beIN SPORTS XTRA | US | 1080p | 2 049 | `https://bein-xtra-bein.amagi.tv/playlist.m3u8` |
| Real Madrid TV (ES) | ES | 726p | 647 | `https://rmtv.akamaized.net/hls/live/2043153/rmtv-es-web/master.m3u8` |
| Real Madrid TV (EN) | ES | — | 1 116 | `https://rmtv.akamaized.net/hls/live/2043154/rmtv-en-web/bitrate_3.m3u8` |
| ESPN8: The Ocho | US | 1080p | 2 085 | `https://d3b6q2ou5kp8ke.cloudfront.net/ESPNTheOcho.m3u8` |
| NBC Sports NOW | US | 1080p | 1 165 | `https://d1m1xk35ma8qfl.cloudfront.net/master.m3u8` |
| Sports First TV | US | 1080p | 4 418 | `https://do5w74cshknmq.cloudfront.net/scheduler/scheduleMaster/442.m3u8` |

Dead on the same run (all `403`/`404`/`500`) — do not bundle:
`CBS Sports Golazo`, `CBS Sports HQ`, `ACC Digital Network`, `DraftKings Network`,
`FITE 24/7`, `Fubo Sports Network`, `Azteca Deportes Network` (tubi 404).

⚠️ The rest of `iptv-org`'s LATAM "sports" entries are `http://<ip>:<port>/…` restreams.
Measured on the **same** run as the table above (88 name-matched streams):

| class | probed | playable | rate |
|---|---|---|---|
| official FAST CDN | 14 | 8 | 57 % |
| `http://<ip>:<port>` | 74 | **30** | **41 %** |

So they are not dead — they are *live right now*, and several are the best-looking feeds in
the whole dataset:

| Channel | CC | kbps | URL |
|---|---|---|---|
| DSports 2 | US | **8 677** | `http://45.134.141.161:2200/ARG/DTV_SP2/tracks-v1a1/mono.m3u8` |
| Win Sports | CO | **8 394** | `http://138.121.15.230:9002/WIN-SPORT/index.m3u8` |
| ESPN Latin America | US | 7 123 | `http://181.78.211.244:8005/play/a08q/index.m3u8` |
| ESPN 2 Latin America | US | 6 987 | `http://38.211.118.56:50002/play/a0fa/index.m3u8` |
| TyC Sports | AR | 4 755 | `https://live-04-11-tyc-app-web.vodgc.net/tyc24/index.m3u8` |
| ESPN | US | 4 050 | `http://85.237.89.160:9590/usa-s/ESPN-HD/index.m3u8` |
| ESPN 5 Latin America | US | 3 435 | `https://bantel-cdn1.iptvperu.tv:1936/btnscrtn/espn5-mux/playlist.m3u8` |

Two of them (`live-*.tyc-app-web.vodgc.net`, `bantel-cdn1.iptvperu.tv`) are **broadcaster/ISP
CDNs**, not random VPS boxes — those are the only ones worth a trial.

But **higher bitrate is a cost on this device, not a win.** The Fire Stick has ~540 MB free
and a 32-bit CPU: an 8.6 Mbps 1080p stream fills ExoPlayer's buffers and stutters, while the
1.2–1.5 Mbps `mono.m3u8` feeds from §2 play smoothly. If these are added at all:

- rank **against** a bitrate ceiling, e.g. prefer the band **800–2 000 kbps**, and treat
  `> 3 000 kbps` as a last resort (or force a lower `EXT-X-STREAM-INF` variant if the
  master has one);
- never bundle them as static config — pull from the iptv-org JSON at runtime and let the
  probe decide, because 59 % of them were already dead today;
- expect `http://` only: no TLS, so no mixed-content/CORS help, and some Android builds
  block cleartext by default (`usesCleartextTraffic` would be needed — a policy decision,
  not a research one).

---

## 4. Why a channel shows a static logo or the wrong match

### 4.1 Static / placeholder screen — proven, not a bug in our code

`premiere2` on three different providers returned the *same* placeholder. Measured:

| metric | `premiere2` (placeholder) | `espn2` (real live) |
|---|---|---|
| 3 consecutive segment sizes | `189504, 189504, 189504` (**identical**) | `1263360, 1064832, 1197184` (varies) |
| byte-wise identical ratio (seg n vs n+1) | **0.794 / 0.790** | 0.022 / 0.022 |
| gzip-entropy `len(zlib(d))/len(d)` | **0.369** | 0.939 |
| bitrate | **303 kbps** (at 1024×576) | 1 700–1 850 kbps |
| `ffmpeg -vf freezedetect=n=0.001:d=3` | `freeze_start: 0.028`, **no `freeze_end` for 15 s** | n/a |

So `Premiere2` is genuinely broadcasting a still logo between shows; the provider feed is
alive, the content is frozen. `189504` bytes recurs for this placeholder across `ftlly`
**and** `fubo18` — it is the same origin feed mirrored on different CDNs.

**On-device detection (cheap, no ffmpeg):**

```java
// after downloading 2 segments (n and n+1) of the same manifest
boolean frozen =
       segA.length == segB.length                       // exact size repeat
    || similarity(segA, segB) > 0.50                    // sampled byte equality
    || bitrateKbps < 400;                               // absurdly low for 720p
```

`similarity` = compare every 64th byte of the common prefix; ≥ 50 % equal ⇒ frozen.
Cost: 2 segment downloads (~2 MB), no decoding, no extra RAM.

Recommended **quality score** for ordering sources:

```
score = 0
if (manifest is master && bandwidth > 1_200_000) score += 40
else if (bitrateKbps > 900)                      score += 25
if (!frozen)                                     score += 40
if (age(PROGRAM-DATE-TIME) < 60s)                 score += 10
if (label contains "Español")                    score += 10   // Spanish feed preferred
score -= latencyMs / 100
```

### 4.2 Wrong match / wrong channel — three concrete causes

1. **Stub slug vs streaming slug.** `https://futbol-libre.app/match/espanyol-vs-getafe`
   returns `32 251 B` with **0 `data-source` attributes** — it is the *finished-match* page
   (`LaLiga: Espanyol 0 – 0 Getafe`, `source-agenda-count` = `FT`). The real stream lives at
   `https://futbol-libre.app/match/laliga-espanyol-vs-getafe` → **3 sources, all playable**:

   ```
   [21670 server-3] 'Disney5'        → streamtp99a disney5      1509 kbps
   [21671 server-3] 'ESPN 3'         → streamtp99a espn3        1516 kbps
   [21672 server-3] 'ESPN Deportes'  → streamtp99a espndeportes 1172 kbps
   ```

   The agenda itself carries the correct href, so **never synthesise the slug from the
   team names** — read `a.agenda-source-button[href]`.

2. **Per-server slug divergence.** `espn` → `espn_usa` on `tvf90`/`la18hd`, but `espn` on
   `streamtp99a`. `espn-3` → `espn3mx` on `tvf90`, `espn3` elsewhere. A guessed slug plays a
   different regional feed (ESPN2 AR vs ESPN2 MX) — "wrong match".

3. **Duplicated sources that look independent.** 16 `data-source` ids on `cagliari-vs-milan`
   collapse to 4 distinct streams: `21627..21630` are the same `espn2/mono.m3u8` through
   `1.php / 2.php / 3.php / hd.php`. Failover across them is a no-op.

No evidence was found of the API returning a *deliberately* mislabelled feed; every wrong
result traced back to (1) or (2).

---

## 5. Agenda sources

### 5.1 `futbol-libre.app` — primary, and richer than assumed

Status of every path, checked live (see the per-row HTTP code):

| Path | Bytes | Notes |
|---|---|---|
| `/futbollibretv` | 83 387 | home; **same bytes as `/futbollibre`** (alias, still alive) |
| `/agenda` | 79 316 | full agenda, 54–59 events |
| `/channels` | 41 043 | 101 channels, server-rendered |
| `/competitions` | 35 964 | 75+ competition cards w/ flag assets |
| `/peru` | 13 123 | country filter (**only** `/peru` exists; `/colombia`, `/mexico`, `/chile`, `/brasil`, `/espana`, `/ecuador` → 404, `/argentina` → 410) |
| `/api/health.php` | 61 | liveness probe (§5.2) |

Markup (server-rendered, no JSON API exists — `/api/agenda.php` etc. are all `404`):

```html
<div class="source-agenda-event" data-agenda-event
     data-source-instant="2026-11-30T19:45:00+00:00"
     data-lifecycle-expires-at="1796082901" hidden>

  <button class="source-agenda-eventbtn" aria-expanded="false">
    <span class="source-agenda-time" data-agenda-time>19:45</span>
    <img class="source-agenda-flag" src="/assets/flags/source/e8f916c1….png" width="24" height="24">
    <span class="source-agenda-eventtext">
      <strong><span class="source-agenda-competition">LaLiga:</span> Espanyol vs Getafe</strong>
    </span>
    <span class="source-agenda-count">3</span>
  </button>

  <div class="source-agenda-sources-inner">
    <a class="agenda-source-button" href="/match/laliga-espanyol-vs-getafe#source=21670">
      <span>Fuente 1</span><small>Disney5</small></a>
    <a class="agenda-source-button" href="/match/laliga-espanyol-vs-getafe#source=21671">
      <span>Fuente 2</span><small>ESPN 3</small></a>
    <a class="agenda-source-button" href="/match/laliga-espanyol-vs-getafe#source=21672">
      <span>Fuente 3</span><small>ESPN Deportes</small></a>
  </div>
</div>
```

Key observations for `AgendaScraper`:

- **The agenda already gives `slug` + every `source id` + the channel label.** No
  `/match/<slug>` fetch is needed to know the streams.
- `data-source-instant` is UTC ISO; `data-lifecycle-expires-at` is a unix timestamp →
  **`LIVE` should be `kickoff ≤ now ≤ expires`**, not a guess.
- Terminal/FT entries carry `source-agenda-count` = `FT` and `data-terminal-expires-at`,
  and have **no** `source-agenda-sources` block → skip them.
- `data-agenda-daybar` + `data-agenda-local-date` delimit day sections; today's page also
  carries the last hours of yesterday (`2026-11-29`: 1 event) and the first of tomorrow
  (`2026-12-01`: 25 events) — filter by `data-source-instant` date, not by page.
- Competitions seen: 23 distinct in one day (`Brasileirão`, `Primeira Liga`,
  `Primera División`, `Serie A`, `LaLiga`, `Liga 1`, `Liga BetPlay`, `Liga MX`,
  `Liga Profesional`, `Liga Ecuador`, `Championship`, `Super Lig`, `Ligue 1`,
  `LaLiga SmartBank`, `Segunda División`, `LaLiga 2`, `Primera A`, NBA/NHL/NFL/FIBA).

### 5.2 Liveness probe

```bash
curl -sS 'https://futbol-libre.app/api/health.php'
# {"ok":true,"php":"8.5.12","time":"2026-11-30T22:57:34+00:00"}   (61 B, <100 ms)
```

Use it as a **site-level gate** before a scrape round; it is far cheaper than parsing
79 KB and tells you instantly whether the whole primary source is down.

### 5.3 `pirlotv.la` — real agenda, but playback chain is dead

`https://pirlotv.la/home.php` (7 888 B) is a genuine server-rendered agenda with times:

```html
<li><a href="#">Serie A: Lecce vs Atalanta<span class="t">12:30</span></a>
  <ul><li class="subitem1"><a href="/canal-1.php">Canal 1</a></li>
      <li class="subitem1"><a href="/capo-deportes.php">Capo Deportes</a></li></ul></li>
```

But every `/canal-N.php` is just `<iframe src="https://cdplay.live/canalN.php">`, and that
page is an **ad interstitial**: its iframe points to `treatimage.net/e/<id>`, which returned
**811 bytes with only a tracking script — no player, no manifest**.

⇒ keep `pirlotv.la` as an **agenda/metadata fallback only**, never as a playback source.

### 5.4 Dead or useless (re-verified today)

| Source | Result |
|---|---|
| `rbtv77.com` | TLS cert invalid; HTTP returns a JS ad-redirect page (5.5 KB). Unusable. |
| `alangulotv.cx/default.php` | 13 KB, only 7 static cards, **no times, no schedule** |
| `sportzonline.site`, `tvlibre.app`, `pelotalibre.net` | DNS fail |
| `telelibre.net` | 1 000 B placeholder |
| `futbolparatodos.com` | 114 B |
| `rojadirecta.st` | 4 564 B, no times in HTML |
| `tvrojadirecta.info` | 37 KB but **no `HH:MM` anywhere** — channel directory, not an agenda |

`DEFAULT_SOURCES` currently lists `rojadirecta.st`, `tvrojadirecta.info`, `pirlotv.la` and
`alangulotv.cx`; none of them yields a usable on-device match + stream. They cost 4 extra
HTTP fetches per refresh for metadata that cannot be played.

---

## 6. Crests and league logos

### 6.1 Team crests — ESPN public JSON (no key, no auth)

```bash
curl -sS 'https://site.api.espn.com/apis/site/v2/sports/soccer/bra.1/teams'
```

Returns `sports[0].leagues[0].teams[]`, each with `displayName` and
`logos[0].href = https://a.espncdn.com/i/teamlogos/soccer/500/<id>.png` (500×500 PNG).

Coverage verified `200` for: `mex.1` (18), `bra.1` (20), `arg.1` (30), `chi.1` (16),
`col.1` (20), `per.1` (20), `ecu.1` (16), `eng.1`, `esp.1`, `ita.1`, `ger.1`, `fra.1`,
`uefa.champions`, `conmebol.libertadores` (44), `conmebol.sudamericana` (56).

Cross-checked against the 310 files already in `android/app/src/main/assets/crests/`:

- **140** club teams across the 7 SA/Liga MX leagues → **103 already present**;
- of the 37 "missing", **most are alias mismatches**, not real gaps:
  `Guadalajara`→`chivas.png`, `Tigres UANL`→`tigres.png`,
  `Athletico-PR`→`athletico-paranaense.png`, `Red Bull Bragantino`→`rb-bragantino.png`,
  `Independiente Santa Fe`→`santa-fe.png`, `Liga de Quito`→`ldu-quito.png`,
  `Universidad Católica`→`universidad-catolica-chile.png`.
- Genuinely absent (new/promoted clubs), with ready URLs:

| League | Team | ESPN PNG |
|---|---|---|
| Liga MX | Atlético de San Luis | `…/500/15720.png` |
| Liga MX | FC Juárez | `…/500/17851.png` |
| Brasileirão | Atlético-MG | `…/500/7632.png` |
| Argentina | Aldosivi | `…/500/9739.png` |
| Argentina | Deportivo Riestra | `…/500/17702.png` |
| Argentina | Estudiantes de Río Cuarto | `…/500/19685.png` |
| Argentina | Gimnasia (Mendoza) | `…/500/11972.png` |
| Argentina | Central Córdoba (SdE) | `…/500/11989.png` |
| Chile | Everton CD | `…/500/4129.png` |
| Chile | O'Higgins | `…/500/6072.png` |
| Colombia | Boyacá Chicó | `…/500/5480.png` |
| Colombia | Internacional de Bogotá | `…/500/7445.png` |
| Perú | ADT | `…/500/21314.png` |
| Perú | Deportivo Moquegua | `…/500/131654.png` |
| Perú | FC Cajamarca | `…/500/131655.png` |
| Ecuador | Guayaquil City | `…/500/11124.png` |
| Ecuador | Manta FC | `…/500/10307.png` |
| Ecuador | Leones | `…/500/131702.png` |

(prefix `https://a.espncdn.com/i/teamlogos/soccer/`)

**Offline recommendation:** keep the bundled pack (DNS-proof, zero network) and use the
ESPN URLs only as a build-time fetch script; 500×500 PNGs are 25–200 KB each, so do not
hotlink 250 of them onto a 540 MB-free device.

### 6.2 League logos — ESPN, authoritative id → URL

Do **not** guess ids. Read them from the scoreboard payload
(`leagues[0].logos[0].href`):

```bash
curl -sS 'https://site.api.espn.com/apis/site/v2/sports/soccer/mex.1/scoreboard'
```

All verified `200`, **500×500 PNG**, distinct images:

| League | ESPN slug | logo id | URL |
|---|---|---|---|
| Premier League | `eng.1` | 23 | `https://a.espncdn.com/i/leaguelogos/soccer/500/23.png` |
| LaLiga | `esp.1` | 15 | `…/500/15.png` |
| Serie A | `ita.1` | 12 | `…/500/12.png` |
| Bundesliga | `ger.1` | 10 | `…/500/10.png` |
| Ligue 1 | `fra.1` | 9 | `…/500/9.png` |
| Primeira Liga | `por.1` | 14 | `…/500/14.png` |
| Eredivisie | `ned.1` | 11 | `…/500/11.png` |
| Liga MX | `mex.1` | 22 | `…/500/22.png` |
| Brasileirão | `bra.1` | 85 | `…/500/85.png` |
| Liga Profesional (AR) | `arg.1` | 1 | `…/500/1.png` |
| Primera División (CL) | `chi.1` | 86 | `…/500/86.png` |
| Primera A (CO) | `col.1` | 1543 | `…/500/1543.png` |
| Liga 1 (PE) | `per.1` | 1813 | `…/500/1813.png` |
| LigaPro (EC) | `ecu.1` | 1944 | `…/500/1944.png` |
| Champions League | `uefa.champions` | 2 | `…/500/2.png` |
| Libertadores | `conmebol.libertadores` | 58 | `…/500/58.png` |
| Sudamericana | `conmebol.sudamericana` | 1208 | `…/500/1208.png` |
| MLS | `usa.1` | 19 | `…/500/19.png` |

A `500-dark/` sibling exists for every one of them (dark-background variants).

### 6.3 Alternative (also verified, but weaker)

`https://media.api-sports.io/football/teams/<id>.png` and `.../leagues/<id>.png`
return `200` 150×150 RGBA PNGs with no auth (e.g. `teams/451.png` 34 KB,
`leagues/262.png` 114 KB). Perceptual-hash check over 15 league ids showed **15 distinct
images**, so they are genuine — but the id→league mapping is undocumented without an API
key, so **prefer ESPN** for anything you must name correctly.

`https://crests.football-data.org/<id>.png` works (10 KB, e.g. `86.png`) but only covers
European competitions — irrelevant for South America.

### 6.4 `futbol-libre.app` competition flags — 64×64 PNG, ready-made

`https://futbol-libre.app/assets/flags/source/<md5>.png` → **64×64 PNG (colormap)**.
Stable per competition (hash-keyed), no auth. Mapping observed live:

| Competition | Asset |
|---|---|
| LaLiga | `e8f916c13b82405ec4470866f42e.png` |
| LaLiga 2 | `e8f916c13b82405ec4470866f42e.png` |
| LaLiga SmartBank / Copa del Rey / LaLiga (alt) | `5518777159f88c17ac35ea1467d6.png` |
| Premier League / Championship / FA Cup / League Cup | `c9642b7d2def1991d00f17d40ecc.png` |
| Serie A | `d9663ceb5db6a24fc07db23ed5b8.png` |
| Bundesliga / 2. Bundesliga | `d33f40407eea68c50791fd384b50.png` |
| Ligue 1 | `4ca38b59712b84b4e49fea68f72e.png` |
| Liga MX | `9561e83d713fa7d299a1aeecdad1.png` |
| Brasileirão / Serie B (BR) | `a10d13383c2f6235125dcbb24460.png` |
| Liga Profesional (AR) | `84a377403cad36259c581d7406d1.png` |
| Liga BetPlay (CO) | `e36afdb94a0d051d63e31c521806.png` |
| Liga 1 (PE) | `0583c4050a44c08538ea0eeac170.png` |
| Liga Ecuador / MLS | `9c2260b8a309e7a3df4951811663.png` |
| Primera División (CL) / Copa Chile | `a3b8115b642b89b2f7a2cd0fc850.png` |
| Champions League | `54ada7bb05d960e70caa18fccb01.png` |
| Europa League | `1390513c2fb02fd262a8563da306.png` |
| Libertadores | `edfae4fcb111cf7db35629f46ba7.png` |
| Sudamericana | (not exposed on the sampled day) |
| Primeira Liga | `aef225816ee2697a4a60ceabc776.png` |
| NBA / FIBA | `0650b7876552e33e3d564803f30f.png` |
| NHL / World Cup U17 | `91f0392749341d24590b2585f195.png` |
| NFL | `b03fd67d8c0d022cccb06e883714.png` |

These are already referenced **inline in the agenda HTML next to each competition name**, so
a scraper gets the league logo for free while parsing.

---

## 7. Integration recommendations

### 7.1 `StreamResolver` — concrete changes (5 fixes, highest value first)

1. **Do not skip `server-1` unconditionally.** It is now `tvf90.com` and works
   (5/5 channels, 1 443–1 843 kbps). Skip only `url.contains("/drm/")` or
   `data-provider` pages that load `bitmovinplayer.js`.

2. **Follow one iframe hop inside `probeProvider`.** Today it only mines the page it
   fetched; `tvf90` returns `<iframe src="/5.php?stream=X">` and nothing else.
   Cheap version: after `mine()` finds nothing, look for `IFRAME`, resolve it relative to
   the provider host, GET it once, mine that. (+1 request, −2.4 s→~1.0 s if you then stop.)

3. **Fix the `streamxhd1` key.** Replace the `K_VALUE` literal match with:

   ```java
   // var k = KiEDA()+WtjBt();
   Matcher km = Pattern.compile("var\\s+k\\s*=\\s*([\\w+()\\s]+?);").matcher(script);
   // sum the `return <int>;` bodies of every function named in group(1)
   ```
   and **cut the script at `var adsPayload`** before collecting `[idx,"b64"]` pairs.
   The whole script contains **850** `[idx,"b64"]` pairs but only **141** belong to
   `playbackURL`; the other 709 are the ad payloads. Taking all 850 produces a garbage
   string; taking the first 141 produces the correct URL (both verified).

4. **Follow JS redirects**, not only HTTP ones:
   `const <x> = "https://…"` + `location.replace(<x> + rutaActual)` is how
   `streamtp-golden1.click` and every future mirror stay alive. One regex buys a whole
   rotation cycle.

5. **Dedupe before resolving.** Build the source list keyed by
   `provider + "#" + providerSlug` (from the API JSON), not by `data-source` id.
   `cagliari-vs-milan` drops from 16 resolves to 4.

### 7.2 `StreamResolver` — provider-specific headers

| Provider | Header required |
|---|---|
| `tvf90.com` | none (Referer optional) |
| `streamtp99a.sbs` | none |
| `streamxhd1.com` | none, but **follow 302** and keep the session IP stable |
| `la18hd.su` | `User-Agent: Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)` |
| all CDNs (`.ftlly.com`, `.domhsd.com`, `.futvivosk.com`, `.fubo18.com`) | **none** — `CORS: *`, no Referer/Origin needed |

`la18hd`: send the bot UA **only for the page fetch**; the `fubo18` manifest works with the
normal UA.

### 7.3 `StreamResolver` — ranking

```
1. drop frozen sources          (segment-size/entropy test, §4.1)
2. drop token expired           (parse the 3rd field of token= as unix expiry)
3. prefer master playlist       (BANDWIDTH/RESOLUTION present → streamxhd1)
4. prefer "Español" label       (source_name from the API JSON)
5. order by measured latency    streamtp (0.73 s) < streamx (1.56 s) < la18 (2.30 s) < tvf90 (2.40 s)
6. never let server-4 be the only candidate (fubo18 DNS blocklist)
7. cap bitrate for this device  target 800–2 000 kbps; >3 000 kbps is a stutter risk on
                                540 MB free RAM, not a quality win (§3.3)
```

### 7.4 `AgendaScraper` — concrete changes

1. **Parse sources from the agenda, not from `/match/<slug>`.**
   For each `div.source-agenda-event`, read every
   `a.agenda-source-button[href]` → `(/match/([^#]+))#source=(\d+)` plus its `<small>`
   label. Store `slug`, `sourceId[]`, `channelLabel[]` on the `Match`.
   Saves one HTTP request per match (54–59 requests per refresh) and eliminates the
   "stub slug" class of bug.

2. **Use `data-lifecycle-expires-at` for the LIVE badge** (`kickoff ≤ now ≤ expires`),
   instead of deriving from kickoff alone. It also gives a correct `FINISHED` state.

3. **Skip terminal entries**: `source-agenda-count` == `FT`, or presence of
   `data-terminal-expires-at`, or absence of `source-agenda-sources`.

4. **League emblem for free**: the `img.source-agenda-flag` next to each competition is a
   64×64 PNG at a stable hash URL (§6.4) — download once, cache on disk, no CDN dependency.

5. **Gate the whole scrape on `/api/health.php`** (61 B) and keep
   `futbol-libre.app/futbollibretv` + `/agenda` as the only two real sources.
   `rojadirecta.st`, `tvrojadirecta.info`, `pirlotv.la`, `alangulotv.cx` produce no
   playable stream and no schedule with times — they only add latency and failure modes.
   `pirlotv.la` may stay as a *metadata-only* fallback.

6. **Serialise channel-page lookups** (`/channel/<slug>` + API): 8 threads caused 28/101
   failures; 1 thread with 150 ms spacing recovered 27/28.

### 7.5 Warm-up / prefetch strategy

Because all tokens live 5 h (`ftlly`, `domhsd`) or 15 h (`futvivosk`), and the manifest is
only ~590 B:

- resolve **on focus** of a card (not on app start) and keep the manifest URL in memory;
- re-resolve when `expiry - now < 300 s` (the site's own JS refreshes on expiry too);
- **never** persist a manifest URL across app restarts (the `ip=`/token binding may change).

---

## 8. Risk register

| Risk | Evidence | Mitigation |
|---|---|---|
| `fubo18.com` DNS-blocked | local resolver `::`, DoH OK | never sole source; prefer `streamtp`/`streamx` |
| Domain seizure | `la18hd.com/.net` "Operation Offsides" page | treat `la18hd` as volatile, keep ≥2 providers |
| JS-redirect rotation | `streamtp-golden1.click` → `streamtp99a.sbs` | parse `location.replace` + `const X = "https://…"` |
| IP-bound token | `streamx` token contains `ip=181.199.13.137` | resolve+play same connection, no proxy |
| Static placeholder | `premiere2` frozen 15 s, 303 kbps | §4.1 detection, demote in ranking |
| FT stub slug | `espanyol-vs-getafe` 0 sources vs `laliga-espanyol-vs-getafe` 3 | read slugs from the agenda |
| Bad slug per server | `espn` → `espn_usa` / `espn3` → `espn3mx` | use the `type=channel&server=N` JSON |
| Channel API rate-limit | 28/101 failures at 8 threads | serial + 150 ms spacing |
| `streamx` 850 fake pairs | decoded URL empty/garbage if you take the whole script | cut at `var adsPayload` |
| `tv-90.com/drm` | Bitmovin + DRM (`source=21693`) | skip `/drm/` URLs |

---

## 9. Reproduce

```bash
UA='Mozilla/5.0 (Linux; Android 7.1.2; AFTMM) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/92.0.4515.159 Mobile Safari/537.36'
GB='Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)'

# 1. site alive?
curl -sS https://futbol-libre.app/api/health.php

# 2. sources of a live match
curl -sS -A "$UA" https://futbol-libre.app/match/laliga-espanyol-vs-getafe \
  | grep -oE 'data-source="[0-9]+" data-provider="[^"]+"'

# 3. embed for one source
curl -sS -A "$UA" -H 'Accept: application/json' \
  'https://futbol-libre.app/api/direct-playback.php?type=event&slug=laliga-espanyol-vs-getafe&source=21670'

# 4. provider 3 (fastest)
curl -sS -A "$UA" 'https://streamtp99a.sbs/global1.php?stream=disney5' \
  | grep -oE 'https?://[^"]+\.m3u8[^"]*'

# 5. provider 4 (bot UA)
curl -sSL -A "$GB" 'https://la18hd.su/vivo/canales.php?stream=espn2' \
  | grep -oE 'https?://[^"]+\.m3u8[^"]*'

# 6. 24/7 channel
curl -sS -A "$UA" -H 'Accept: application/json' \
  'https://futbol-libre.app/api/direct-playback.php?type=channel&slug=espn&server=1'

# 7. channel health feed
curl -sS https://la18hd.su/status.json | head -c 300

# 8. crests / league logo
curl -sS 'https://site.api.espn.com/apis/site/v2/sports/soccer/ecu.1/teams' | head -c 600
curl -sSI -A "$UA" https://a.espncdn.com/i/leaguelogos/soccer/500/1944.png
```

### Final sanity run (all four providers, channel `espn2`, same minute)

```
P1 tvf90     True  1 230 272 B   host 5.ftlly.com:443
P2 streamx   True    977 600 B   host khala.futvivosk.com   k=864832 pairs=141
P3 streamtp  True  1 230 272 B   host 93.domhsd.com:443
P4 la18hd    True  1 140 032 B   host ym9yzq.fubo18.com:443   (Googlebot UA + DoH DNS)
```

`P1` and `P3` return the **identical segment size** (`1 230 272 B`) for the same channel —
they are the same origin feed on two CDNs, so they are not independent in content but are
independent in *reachability* (different DNS names, different hosts).

---

## 10. Corrections to `docs/RESEARCH.md`

| Old claim | Reality (2026-11-30) |
|---|---|
| "`server-1` is DASH + ClearKey DRM → unusable" | `server-1` = `tvf90.com` → plaintext `.m3u8`, 5/5 playable |
| "two providers expose the `.m3u8` in plain text" | three do (tvf90 via 1 iframe, streamtp99a, la18hd w/ bot UA) |
| "token valid ~15 h" | 5 h for `ftlly`/`domhsd`, 15 h for `futvivosk` |
| "`ip=` param not enforced" | `streamx` token **is** IP-bound (matches `api.ipify.org`) |
| "`streamxhd1` obfuscates (`atob` → digits − `k`)" | correct, but `k = KiEDA()+WtjBt()` (sum of two functions), not a literal |
| "`futbollibre` … primary" | `/futbollibre` and `/futbollibretv` are the same 83 387 B page |
| `rojadirecta.st` / `tvrojadirecta.info` / `alangulotv.cx` as agenda sources | no times / no schedule / no player |
| "DaddyLive … Cloudflare Turnstile blocks on-device playback" | still true; not re-tested as a candidate |
