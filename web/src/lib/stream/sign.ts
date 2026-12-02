import { createHmac, timingSafeEqual } from "node:crypto";

/**
 * The HLS proxy is signed so the deployment never becomes an open relay:
 * only manifests discovered by `/api/stream` (or URLs derived from them) can
 * be proxied. Signatures carry an expiry and are bound to the provider Referer.
 * Set HLS_SECRET in Vercel to rotate them.
 */
const SECRET = process.env.HLS_SECRET ?? "mi-futbol-tv-web-proxy-v1";
const TTL_MS = 2 * 60 * 60 * 1000;

function sign(url: string, referer: string, exp: number): string {
  return createHmac("sha256", SECRET).update(`${url}\n${referer}\n${exp}`).digest("base64url").slice(0, 32);
}

export function signProxy(url: string, referer: string, exp = Date.now() + TTL_MS): string {
  return sign(url, referer, exp);
}

export function verifyProxy(url: string, referer: string, exp: string, signature: string): boolean {
  const expiry = Number(exp);
  if (!Number.isFinite(expiry) || expiry < Date.now()) return false;
  const expected = sign(url, referer, expiry);
  if (!signature || signature.length !== expected.length) return false;
  try {
    return timingSafeEqual(Buffer.from(expected), Buffer.from(signature));
  } catch {
    return false;
  }
}

/** Build a signed proxy path for a manifest discovered behind another one. */
export function proxyPath(url: string, referer: string): string {
  const exp = Date.now() + TTL_MS;
  return `/api/hls?u=${encodeURIComponent(url)}&r=${encodeURIComponent(referer)}&e=${exp}&s=${sign(url, referer, exp)}`;
}
