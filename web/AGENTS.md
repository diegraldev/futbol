# AGENTS.md — `web/`

Next.js 16 client for Mi Fútbol TV. Read the root [`AGENTS.md`](../AGENTS.md) first.

## Commands

```bash
npm install
npm run dev        # http://localhost:3000
npm run typecheck  # tsc --noEmit
npm run build      # must pass before committing
npm run crests:sync
```

## Map

| Path | What |
|---|---|
| `src/app/api/agenda/route.ts` | 3-day agenda (diary + Streamx + ESPN) |
| `src/app/api/stream/route.ts` | Provider → manifest resolution (GET/POST) |
| `src/app/api/hls/route.ts` | Signed HLS proxy fallback |
| `src/app/api/channels/route.ts` | 24/7 channel catalog |
| `src/lib/agenda.ts` | Lanes, dedupe, ESPN verification, cache |
| `src/lib/catalog.ts` | Curated competitions + league rank/category |
| `src/lib/time.ts` | Ecuador time + LIVE classification |
| `src/lib/stream/resolver.ts` | Provider resolver (mirrors, obfuscator, probes) |
| `src/components/Player.tsx` | hls.js player + failover + OSD |
| `public/crests`, `public/leagues` | Art synced from `android/` |

## Non-negotiables

- Keep API routes on the Node runtime. No Edge runtime for provider fetching.
- Keep `/api/hls` signed, expiring and limited to public hosts.
- Never cache stream/manifest URLs (tokens rotate).
- Never commit `.env.local` or `HLS_SECRET`.
- Any catalog/dedupe/time change must also be applied to the Java sources under
  `android/app/src/main/java/tv/miptv/max/`.
- Art is offline: no external crest or league-logo URLs.
