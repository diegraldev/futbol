# Deploy on Vercel

The web client is a standard Next.js 16 app. It needs no database, no cron and no
long-running server.

## Option A — Vercel dashboard (recommended)

1. **Add New → Project** and import `diegraldev/mifutboltv`.
2. Set **Root Directory = `web`** (important: the repo root also contains the
   Android app).
3. Framework preset: **Next.js**. Build command `next build`, output `.next`.
4. **Environment Variables** (Production + Preview):

   | Key | Value |
   |---|---|
   | `HLS_SECRET` | a long random string (e.g. `openssl rand -hex 32`) |

5. Deploy.
6. **Settings → Deployment Protection**: disable *Vercel Authentication* if you want
   the site public (otherwise every visit returns `302` to `vercel.com/sso-api`).
   The protection setting applies to the project, not to one deployment.
7. Optional: **Settings → Domains** → add your own domain.

Every push to the default branch redeploys automatically.

## Option B — CLI

With the project's **Root Directory set to `web`**, deploy from the **repo root**
(Vercel applies the root directory before building):

```bash
cd <repo>
npx vercel login                      # or use a token

npx vercel link --yes \
  --scope <team-slug> \
  --project <project-name>

# optional but recommended
npx vercel env add HLS_SECRET production
npx vercel env add HLS_SECRET preview

npx vercel deploy --prod
```

With a token (CI):

```bash
VERCEL_TOKEN=… npx vercel deploy --prod --yes --scope <team-slug>
```

Notes:

- `.vercelignore` at the repo root keeps `android/`, `docs/` and `logs/` out of the
  upload.
- Do **not** run `vercel deploy` from inside `web/` while the project's Root
  Directory is `web`: the CLI would upload only `web/` and Vercel would then look
  for a nested `web/` folder (`The specified Root Directory "web" does not exist`).
  If you prefer deploying from `web/`, clear the Root Directory in the project
  settings first.
- `web/vercel.json` pins the functions to `iad1`; change `regions` if your audience
  or the providers are closer to another region.
- The CLI writes `.env.local` when linking; it is git-ignored.

## Verify the deployment

```bash
BASE=https://your-project.vercel.app

curl -s "$BASE/api/agenda" | jq '{total:(.matches|length), health, unplayable}'
curl -s "$BASE/api/channels" | jq '.channels | length'

# resolve the first playable match of the agenda
ENTRY=$(curl -s "$BASE/api/agenda" | jq -r '.matches[]|select(.sources>0)|.links[0]' | head -1)
curl -s -X POST "$BASE/api/stream" -H 'content-type: application/json' \
  -d "{\"entries\":[\"$ENTRY\"]}" | jq '.sources[] | {label,quality,host:(.url|split("/")[2])}'
```

Expected: `total > 0`, `health.ok = true` for at least `espn` and usually
`diario`/`streamx`; `sources` with `quality: 2`.

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `302` to `vercel.com/sso-api` | Deployment Protection is on. Disable *Vercel Authentication* in project settings. |
| `The specified Root Directory "web" does not exist` | You deployed from `web/` while the project Root Directory is `web`. Deploy from the repo root or clear the Root Directory. |
| `404` on every route | Wrong Root Directory. It must be `web`. |
| `/api/agenda` returns `503` | The three sources failed (network/DNS). Retry; check `health` and the Vercel function logs. |
| Agenda works, stream says “No se encontró una señal” | Provider changed or the event is over. Tokens expire: resolve at play time. Try another match/channel. |
| Video player shows a network error | CDN blocked by CORS/Referer/geo. Press **Proxy** in the player; if it still fails, switch source. |
| Proxy returns `403` | Signature expired (2 h) or `HLS_SECRET` changed. Reload the resolver (back and play again). |
| Function timeout / `504` | Provider is slow. The resolver's per-request timeouts usually return partial results; retry. |
| High bandwidth bill | You are using `/api/hls` a lot. Prefer direct playback; the proxy is a fallback. |
| Crests/emblems missing | Run `cd web && npm run crests:sync` and redeploy. |

## Security notes

- `/api/hls` is HMAC-signed and rejects private/local targets; do not remove those
  checks.
- Never commit `.env.local` or `HLS_SECRET`.
- The app only reads public provider pages. It does not download or store media.
