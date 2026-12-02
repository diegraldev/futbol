# Research notes

All findings verified on 2026-11-30 with live HTTP requests, GitHub APIs and decompiled APKs.

## Device

- AFTMM / Fire OS 6.7.1.1 = Android 7.1 (**API 25**), **armeabi-v7a**, 1.5 GB RAM (~540 MB free).
- Media3 **1.8.1** is the last version that runs on API 25 (1.9.0 raised minSdk to 23).
- Kodi 19+ is out (Python 3 add-ons); Kodi 18.9 is the ceiling. No Kodi add-ons used.

## Verified data sources (agenda)

| Source | Notes |
|---|---|
| `futbol-libre.app/futbollibre` + `/agenda` | **Primary.** Server-side rendered agenda, ISO timestamps, Spanish. |
| `rojadirecta.st`, `tvrojadirecta.info` | Spanish indexers; strong metadata. |
| `pirlotv.la/home.php` | Popular but rotates domains aggressively. |
| `alangulotv.cx` | Fallback. |

Dead/seized and removed from `DEFAULT_SOURCES`: `pelotalibres.net`, `futbollibre.kim`,
`futbol-libres.su`, `futbollibrex.net`.

## Playback (most valuable finding)

`type=event` is the only working API form:

```
GET https://futbol-libre.app/api/direct-playback.php?type=event&slug=<slug>&source=<id>
Accept: application/json
→ {"success":true,"kind":"iframe","url":"https://librefutboltv.sx/eventos.html?r=<base64>"}
```

`?r=` is base64 of the provider URL (`streamtp99a.sbs`, `la18hd.su`, `streamxhd1.com`).
Two providers expose the `.m3u8` in plain text; `streamxhd1.com` obfuscates it
(`atob` → keep digits → subtract `k` → `char`).

Verified CDN behaviour: CORS `*`, no Referer/Origin required, token valid ~15 h,
`ip=` param not enforced. `server-1` is DASH + ClearKey DRM → unusable.

## Crest pack

`luukhopman/football-logos` (139×181 PNG, transparent). 10 crests bundled offline in
`android/app/src/main/assets/crests/`. Teams without a crest fall back to generated initials.

## Things ruled out

- Third-party "catálogo embebido" APKs: require a paid provider login.
- Public Xtream codes: dead within hours.
- DaddyLive/DLHD resellers: domains rotate, tokens + Cloudflare Turnstile block on-device playback.
- Glide, Compose, Leanback: too heavy for 1.5 GB / API 25.
