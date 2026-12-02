import { NextRequest, NextResponse } from "next/server";
import { DEFAULT_UA, GOOGLEBOT_UA, isPublicHttpUrl } from "@/lib/http";
import { proxyPath, verifyProxy } from "@/lib/stream/sign";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";
export const maxDuration = 60;

/**
 * HLS fallback proxy.
 *
 * Direct playback is the happy path (the CDNs answer with `access-control-
 * allow-origin: *`), but some manifests need a Referer, are HTTP-only or do
 * not send CORS headers at all. This route fetches the manifest, rewrites every
 * URI to a signed same-origin proxy URL and streams the segments back.
 *
 * It is signed with HLS_SECRET so it cannot be used as an open relay.
 */

const CORS: Record<string, string> = {
  "access-control-allow-origin": "*",
  "access-control-allow-methods": "GET, HEAD, OPTIONS",
  "access-control-allow-headers": "range, origin, accept, content-type",
  "access-control-expose-headers": "content-length, content-range, accept-ranges",
  "cache-control": "no-store",
};

export function OPTIONS() {
  return new NextResponse(null, { status: 204, headers: CORS });
}

export async function HEAD() {
  return new NextResponse(null, { status: 204, headers: CORS });
}

function rewriteManifest(body: string, baseUrl: string, referer: string): string {
  return body
    .split(/\r?\n/)
    .map((line) => {
      const trimmed = line.trim();
      if (!trimmed) return line;
      if (trimmed.startsWith("#")) {
        // EXT-X-KEY / MAP / MEDIA URIs may be relative too.
        return line.replace(/URI="([^"]+)"/g, (_all, uri: string) => {
          try {
            return `URI="${proxyPath(new URL(uri, baseUrl).toString(), referer)}"`;
          } catch {
            return _all;
          }
        });
      }
      try {
        return proxyPath(new URL(trimmed, baseUrl).toString(), referer);
      } catch {
        return line;
      }
    })
    .join("\n");
}

export async function GET(request: NextRequest) {
  const params = request.nextUrl.searchParams;
  const target = params.get("u") ?? "";
  const referer = params.get("r") ?? "";
  const exp = params.get("e") ?? "";
  const signature = params.get("s") ?? "";

  if (!target || !isPublicHttpUrl(target) || !verifyProxy(target, referer, exp, signature)) {
    return new NextResponse("Solicitud no autorizada", { status: 403, headers: CORS });
  }

  const range = request.headers.get("range");
  let upstream: Response;
  try {
    upstream = await fetch(target, {
      headers: {
        "user-agent": target.includes("la18hd") ? GOOGLEBOT_UA : DEFAULT_UA,
        accept: "*/*",
        ...(referer ? { referer, origin: new URL(referer).origin } : {}),
        ...(range ? { range } : {}),
      },
      redirect: "follow",
      cache: "no-store",
      signal: AbortSignal.timeout(25_000),
    });
  } catch {
    return new NextResponse("Origen no disponible", { status: 502, headers: CORS });
  }

  if (!upstream.ok && upstream.status !== 206) {
    return new NextResponse("Origen no disponible", { status: upstream.status, headers: CORS });
  }

  const contentType = (upstream.headers.get("content-type") ?? "").toLowerCase();
  const looksLikePlaylist =
    contentType.includes("mpegurl") ||
    /\.m3u8(\?|#|$)/i.test(target) ||
    (contentType.startsWith("text/") && Number(upstream.headers.get("content-length") ?? "0") < 1_000_000);

  if (looksLikePlaylist) {
    const body = await upstream.text();
    if (!body.includes("#EXTM3U")) {
      return new NextResponse("El origen no es un manifiesto HLS", { status: 502, headers: CORS });
    }
    return new NextResponse(rewriteManifest(body, upstream.url || target, referer), {
      status: 200,
      headers: {
        ...CORS,
        "content-type": "application/vnd.apple.mpegurl",
      },
    });
  }

  const headers: Record<string, string> = {
    ...CORS,
    "content-type": upstream.headers.get("content-type") ?? "application/octet-stream",
  };
  const length = upstream.headers.get("content-length");
  const contentRange = upstream.headers.get("content-range");
  const acceptRanges = upstream.headers.get("accept-ranges");
  if (length) headers["content-length"] = length;
  if (contentRange) headers["content-range"] = contentRange;
  if (acceptRanges) headers["accept-ranges"] = acceptRanges;

  return new NextResponse(upstream.body, { status: upstream.status, headers });
}
