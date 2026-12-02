/**
 * Provider resolver (ported from the Android client).
 *
 * The agenda hands us provider pages such as
 * `https://tvf90.com/1.php?stream=disney7`. That page embeds an iframe
 * (`/5.php?stream=disney7`) whose HTML contains the real `.m3u8`. Other
 * mirrors publish the manifest as plain text or hide it behind a small
 * obfuscator (streamxhd1: base64 -> digits -> subtract k -> char).
 *
 * The resolver walks that chain, probes each manifest and ranks the results:
 * 2 = live signal, 1 = static playlist, 0 = unverified.
 */

import {
  DEFAULT_UA,
  GOOGLEBOT_UA,
  decodeBase64,
  fetchText,
  isKnownProviderHost,
  isManifest,
  isPublicHttpUrl,
  labelOfEntry,
  originOf,
  queryParam,
  stripLabel,
} from "../http";
import type { StreamSource } from "../types";
import { proxyPath } from "./sign";

const MAX_TEXT = 400_000;
const PROBE_TIMEOUT = 9_000;

const MIRRORS = {
  streamtp: "https://streamtp99a.sbs/global1.php?stream=",
  tvf90: "https://tvf90.com/1.php?stream=",
  la18: "https://la18hd.su/vivo/canales.php?stream=",
  streamx: "https://streamxhd1.com/live1.php?stream=",
};

export interface ResolvedSource {
  url: string;
  referer: string;
  label: string;
  quality: number;
}

const M3U8 = /(?:https?:)?\/\/[^\s"'<>\\]+?\.m3u8[^\s"'<>\\]*/gi;
const IFRAME = /<iframe[^>]+src=['"]([^'"]+)['"]/gi;
const SMALL_TAG = /<small[^>]*>([\s\S]{0,80}?)<\/small>/i;
const CHANNEL_SPAN = /<span[^>]*class=["'][^"']*source-channel[^"']*["'][^>]*>([\s\S]{0,60}?)<\/span>/i;
const GENERIC_LABEL = /^(fuente(\s*\d+)?|server.*)$/i;
const WS = /\s+/g;

function absolute(base: string, value: string): string | null {
  if (!value) return null;
  try {
    return new URL(value.trim(), base).toString();
  } catch {
    return null;
  }
}

function cleanLabel(raw: string): string {
  return raw
    .replace(/<[^>]*>/g, " ")
    .replace(/&nbsp;/g, " ")
    .replace(/&amp;/g, "&")
    .replace(/&#0?39;/g, "'")
    .replace(/&quot;/g, '"')
    .replace(WS, " ")
    .trim()
    .slice(0, 40);
}

/** Query-value -> human channel name ("espnplus2" -> "ESPN+ 2"). */
function prettify(slug: string): string {
  return slug
    .replace(/[_-]+/g, " ")
    .trim()
    .split(" ")
    .filter(Boolean)
    .map((part) => part[0].toUpperCase() + part.slice(1))
    .join(" ");
}

function deriveLabel(label: string, providerUrl: string): string {
  const current = (label ?? "").trim();
  if (current && !GENERIC_LABEL.test(current)) return current;
  const stream = queryParam(providerUrl, "stream");
  if (!stream) return current || "Fuente";
  const key = stream.toLowerCase();
  const digits = (stream.match(/\d+/) ?? [])[0] ?? "";
  if (key === "espn") return "ESPN";
  if (key === "tntar") return "TNT Sports";
  if (key === "winplus") return "Win Sports+";
  if (key === "dsports") return "DSports";
  if (key === "m_laliga" || key === "mlaliga") return "Movistar LaLiga";
  if (key.startsWith("amazon")) return "Prime Video";
  if (key.startsWith("disney")) return digits ? `Disney+ ${digits}` : "Disney+";
  if (key.startsWith("espn")) return digits ? `ESPN ${digits}` : "ESPN";
  if (key.startsWith("dsports")) return digits ? `DSports ${digits}` : "DSports";
  if (key.startsWith("dazn")) return digits ? `DAZN ${digits}` : "DAZN";
  if (key.startsWith("tyc")) return "TyC Sports";
  if (key.startsWith("fox") && key.endsWith("ar")) return digits ? `Fox Sports ${digits}` : "Fox Sports";
  return prettify(stream);
}

function targetSlug(slug: string, providerUrl: string): string {
  const s = slug.trim().toLowerCase();
  if (providerUrl.includes("tvf90") || providerUrl.includes("tv-90")) {
    if (s === "espn") return "espn_usa";
    if (s === "espn2") return "espn2_usa";
    if (s === "espn3") return "espn3mx";
    if (s === "espn4") return "espn4mx";
    if (s === "m_laliga" || s === "movistar-laliga") return "movistar";
    if (s === "fox2ar") return "foxsports2_usa";
    return s;
  }
  if (providerUrl.includes("la18hd")) {
    if (s === "espn") return "espn_usa";
    if (s === "espn2") return "espn2";
    if (s === "espn3") return "espn3";
    if (s === "espn4") return "espn4mx";
    return s;
  }
  return s;
}

/** GET a manifest and measure its quality. */
export async function probeQuality(url: string, referer: string): Promise<number> {
  try {
    const { status, body } = await fetchText(url, {
      referer,
      ua: url.includes("la18hd") ? GOOGLEBOT_UA : DEFAULT_UA,
      timeoutMs: PROBE_TIMEOUT,
      accept: "application/vnd.apple.mpegurl,application/x-mpegURL,*/*",
    });
    if (status < 200 || status >= 300) return 0;
    if (!body.includes("#EXTM3U")) return 0;
    if (body.includes("#EXTINF") || body.includes("#EXT-X-STREAM-INF")) return 2;
    return 1;
  } catch {
    return 0;
  }
}

function collectManifests(text: string, base: string, out: Set<string>) {
  const matcher = new RegExp(M3U8.source, "gi");
  let match: RegExpExecArray | null;
  while ((match = matcher.exec(text))) {
    const found = absolute(base, match[0].replace(/&amp;/g, "&"));
    if (found) out.add(found);
  }
}

function isStreamxHost(url: string): boolean {
  return url.toLowerCase().includes("streamxhd");
}

/** JS redirect used by streamtp-golden1.click -> streamtp99a.sbs. */
function jsRedirect(html: string, base: string): string | null {
  if (!html || html.length > MAX_TEXT) return null;
  const literal = /location\s*\.\s*replace\s*\(\s*["'](https?:\/\/[^"')]+)/i.exec(html);
  if (literal) return literal[1];
  const variable = /(?:const|let|var)\s+[A-Za-z_$][\w$]*\s*=\s*["'](https?:\/\/[^"']+)["']/gi;
  let target: string | null = null;
  let match: RegExpExecArray | null;
  while ((match = variable.exec(html))) {
    if (match[1] !== base) target = match[1];
  }
  return target && html.includes("location.replace") ? target : null;
}

/**
 * streamxhd1 wrapper:
 *   var k = KiEDA() + WtjBt();
 *   [0,"bkF953886ZV"], … ; chr(parseInt(atob(blob).digits) - k)
 */
function decodeStreamx(html: string, base: string, out: Set<string>) {
  let script = html;
  const ads = script.indexOf("adsPayload");
  if (ads > 0) script = script.slice(0, ads);

  const pairs: { index: number; seq: number; blob: string }[] = [];
  const pairRe = /\[\s*(\d+)\s*,\s*["']([A-Za-z0-9+/=]{8,})["']\s*\]/g;
  let match: RegExpExecArray | null;
  let seq = 0;
  while ((match = pairRe.exec(script))) {
    pairs.push({ index: Number(match[1]), seq, blob: match[2] });
    seq++;
  }
  if (!pairs.length) return;
  pairs.sort((a, b) => a.index - b.index || a.seq - b.seq);
  const blobs = pairs.map((p) => p.blob);

  const functions = new Map<string, number>();
  const fnRe = /function\s+([A-Za-z_$][\w$]*)\s*\(\s*\)\s*\{\s*return\s+(\d{1,9})\s*;?\s*\}/g;
  while ((match = fnRe.exec(script))) functions.set(match[1], Number(match[2]));

  const keys = new Set<number>();
  const exprRe = /\b(?:var|let|const)\s+k\s*=\s*([^;]{1,200}?);/g;
  while ((match = exprRe.exec(script))) {
    const calls = [...match[1].matchAll(/([A-Za-z_$][\w$]*)\s*\(\s*\)/g)];
    if (!calls.length) continue;
    let sum = 0;
    let resolvable = true;
    for (const call of calls) {
      const value = functions.get(call[1]);
      if (value === undefined) {
        resolvable = false;
        break;
      }
      sum += value;
    }
    if (resolvable) keys.add(sum);
  }
  const literalRe = /\b(?:var|let|const)\s+k\s*=\s*(\d{1,9})\s*;/g;
  while ((match = literalRe.exec(script))) keys.add(Number(match[1]));
  keys.add(0);

  const decodeWith = (k: number): string => {
    let text = "";
    for (const blob of blobs) {
      const decoded = decodeBase64(blob);
      if (!decoded) continue;
      const digits = decoded.replace(/\D/g, "");
      if (!digits) continue;
      const code = Number(digits) - k;
      if (code > 9 && code < 127) text += String.fromCharCode(code);
    }
    return text;
  };

  for (const k of keys) {
    const text = decodeWith(k);
    if (text.includes(".m3u8")) {
      collectManifests(text, base, out);
      if (out.size) return;
    }
  }

  // Variant with the digit blob in plain text.
  const rawRe = /\d{1,3}(?:\D{1,3}\d{1,3}){20,}/g;
  while ((match = rawRe.exec(script))) {
    const codes = (match[0].match(/\d+/g) ?? []).map(Number);
    for (const k of keys) {
      let text = "";
      for (const code of codes) {
        const value = code - k;
        if (value >= 9 && value <= 126) text += String.fromCharCode(value);
      }
      if (text.includes(".m3u8")) {
        collectManifests(text, base, out);
        if (out.size) return;
      }
    }
  }
}

/** Generic last-resort mining: m3u8 literals and atob(...) blobs. */
function mine(html: string, base: string, out: Set<string>, depth = 0) {
  if (!html || html.length > MAX_TEXT || depth > 2) return;
  collectManifests(html, base, out);
  const atobRe = /(?:atob|decode|b64decode)\s*\(\s*['"]([A-Za-z0-9+/=]{16,})['"]\s*\)/g;
  let match: RegExpExecArray | null;
  while ((match = atobRe.exec(html))) {
    const decoded = decodeBase64(match[1]);
    if (decoded && (decoded.includes(".m3u8") || /^https?:/.test(decoded))) {
      mine(decoded, base, out, depth + 1);
    }
  }
}

function extractManifests(html: string, providerUrl: string): string[] {
  const found = new Set<string>();
  if (!html || html.length > MAX_TEXT) return [];
  collectManifests(html, providerUrl, found);
  if (!found.size && isStreamxHost(providerUrl)) decodeStreamx(html, providerUrl, found);
  if (!found.size) {
    const mined = new Set<string>();
    mine(html, providerUrl, mined);
    for (const url of mined) if (isManifest(url)) found.add(url);
  }
  return [...found];
}

async function mineIframes(html: string, pageUrl: string, referer: string, ua: string, hops: number): Promise<string[]> {
  if (!html || hops <= 0) return [];
  const frames: string[] = [];
  const matcher = new RegExp(IFRAME.source, "gi");
  let match: RegExpExecArray | null;
  while ((match = matcher.exec(html))) {
    const url = absolute(pageUrl, match[1].replace(/&amp;/g, "&"));
    if (url && url !== pageUrl) frames.push(url);
  }
  for (const frame of frames) {
    try {
      const { body } = await fetchText(frame, { referer, ua, timeoutMs: PROBE_TIMEOUT });
      const found = extractManifests(body, frame);
      if (found.length) return found;
      const nested = await mineIframes(body, frame, referer, ua, hops - 1);
      if (nested.length) return nested;
    } catch {
      // Iframe down: keep walking.
    }
  }
  return [];
}

/** Download the provider page, extract manifests and classify them. */
export async function probeProvider(provider: string, label: string): Promise<ResolvedSource[]> {
  const out: ResolvedSource[] = [];
  if (!provider || !isPublicHttpUrl(provider)) return out;
  if (provider.includes("/drm/")) return out;

  const ua = provider.includes("la18hd") ? GOOGLEBOT_UA : DEFAULT_UA;
  const referer = originOf(provider);
  const derived = deriveLabel(label, provider);

  if (isManifest(provider)) {
    const quality = await probeQuality(provider, referer);
    return [{ url: provider, referer, label: derived, quality }];
  }

  let html: string;
  try {
    const page = await fetchText(provider, { referer, ua, timeoutMs: PROBE_TIMEOUT });
    html = page.body;
    if (page.status < 200 || page.status >= 300) return out;
  } catch {
    return out;
  }

  const redirected = jsRedirect(html, provider);
  if (redirected && redirected !== provider && isPublicHttpUrl(redirected)) {
    try {
      const second = await fetchText(redirected, { referer, ua, timeoutMs: PROBE_TIMEOUT });
      if (second.status >= 200 && second.status < 300) {
        html = second.body;
        provider = redirected;
      }
    } catch {
      // Keep the original page.
    }
  }

  let manifests = extractManifests(html, provider);
  if (!manifests.length) manifests = await mineIframes(html, provider, referer, ua, 1);

  for (const manifest of manifests.slice(0, 3)) {
    const quality = await probeQuality(manifest, referer);
    out.push({ url: manifest, referer, label: derived, quality });
  }
  return out;
}

function bestQuality(sources: ResolvedSource[]): number {
  return sources.reduce((best, source) => Math.max(best, source.quality), 0);
}

function orderResults(input: ResolvedSource[]): ResolvedSource[] {
  const unique = new Map<string, ResolvedSource>();
  for (const source of input) {
    if (!source.url) continue;
    const previous = unique.get(source.url);
    if (!previous || source.quality > previous.quality) unique.set(source.url, source);
  }
  return [...unique.values()].sort((a, b) => b.quality - a.quality);
}

/**
 * Resolve a provider entry and, when the signal does not appear, retry the
 * same channel slug on the other known mirrors.
 */
export async function resolveProviderAll(entry: string, extra: ResolvedSource[] = []): Promise<ResolvedSource[]> {
  const results: ResolvedSource[] = [...extra];
  const provider = stripLabel(entry);
  if (!provider || !isPublicHttpUrl(provider) || !isKnownProviderHost(provider)) return orderResults(results);

  const label = labelOfEntry(entry);
  results.push(...(await probeProvider(provider, label)));

  const slug = queryParam(provider, "stream");
  if (slug) {
    const mirrors = [MIRRORS.streamtp, MIRRORS.tvf90, MIRRORS.la18, MIRRORS.streamx];
    for (const base of mirrors) {
      const candidate = base + encodeURIComponent(targetSlug(slug, base));
      if (candidate.toLowerCase() === provider.toLowerCase()) continue;
      if (bestQuality(results) >= 2 && results.length >= 2) break;
      // Skip mirrors already represented by the same final manifest.
      results.push(...(await probeProvider(candidate, label)));
    }
  }
  return orderResults(results);
}

/** Add the signed same-origin proxy URL used as a playback fallback. */
export function toStreamSources(resolved: ResolvedSource[]): StreamSource[] {
  const seen = new Map<string, number>();
  return resolved.map((source) => {
    const count = (seen.get(source.label) ?? 0) + 1;
    seen.set(source.label, count);
    return {
      url: source.url,
      proxy: proxyPath(source.url, source.referer),
      // Two mirrors of the same channel would otherwise look identical.
      label: count > 1 ? `${source.label} · ${count}` : source.label,
      referer: source.referer,
      quality: source.quality,
    };
  });
}
