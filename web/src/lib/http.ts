/** Small fetch helpers used by the server-side source lanes. */

export const DEFAULT_UA =
  "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

/** Some mirrors only answer with the manifest when shown as Googlebot. */
export const GOOGLEBOT_UA =
  "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)";

export interface FetchOptions {
  referer?: string;
  ua?: string;
  timeoutMs?: number;
  accept?: string;
  headers?: Record<string, string>;
}

export interface FetchTextResult {
  status: number;
  body: string;
  finalUrl: string;
  contentType: string;
}

function signalFor(timeoutMs: number): AbortSignal | undefined {
  try {
    return AbortSignal.timeout(timeoutMs);
  } catch {
    return undefined;
  }
}

/**
 * GET a URL as text with a hard timeout. Throws on network errors.
 * Redirects are followed manually so every hop is checked: the API accepts
 * user-provided provider URLs, and a redirect must not reach a private host.
 */
export async function fetchText(url: string, options: FetchOptions = {}): Promise<FetchTextResult> {
  const {
    referer,
    ua = DEFAULT_UA,
    timeoutMs = 12_000,
    accept = "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8",
    headers = {},
  } = options;

  let current = url;
  for (let hop = 0; hop <= 4; hop++) {
    if (!isPublicHttpUrl(current)) throw new Error(`URL no permitida: ${current}`);
    const response = await fetch(current, {
      headers: {
        "user-agent": ua,
        accept,
        "accept-language": "es-EC,es;q=0.9,en;q=0.7",
        ...(referer ? { referer } : {}),
        ...headers,
      },
      redirect: "manual",
      cache: "no-store",
      signal: signalFor(timeoutMs),
    });

    if (response.status >= 300 && response.status < 400) {
      const location = response.headers.get("location");
      if (!location) throw new Error(`Redirección sin destino: ${current}`);
      current = new URL(location, current).toString();
      continue;
    }

    const body = await response.text();
    return {
      status: response.status,
      body,
      finalUrl: current,
      contentType: response.headers.get("content-type") ?? "",
    };
  }
  throw new Error(`Demasiadas redirecciones: ${url}`);
}

/** GET a URL and parse it as JSON. Throws when the status is not 2xx. */
export async function fetchJson<T = unknown>(url: string, options: FetchOptions = {}): Promise<T> {
  const result = await fetchText(url, { ...options, accept: "application/json,text/plain,*/*" });
  if (result.status < 200 || result.status >= 300) {
    throw new Error(`HTTP ${result.status} for ${url}`);
  }
  return JSON.parse(result.body) as T;
}

/** `https://host/path?x` -> `https://host/`. */
export function originOf(url: string | null | undefined): string {
  if (!url) return "https://futbol-libre.app/";
  try {
    const parsed = new URL(url);
    return `${parsed.protocol}//${parsed.host}/`;
  } catch {
    return "https://futbol-libre.app/";
  }
}

/** `?stream=abc&x=1` -> `abc`. */
export function queryParam(url: string | null | undefined, name: string): string | null {
  if (!url) return null;
  const match = new RegExp(`[?&]${name}=([^&#]+)`).exec(url);
  if (!match) return null;
  try {
    return decodeURIComponent(match[1]);
  } catch {
    return match[1];
  }
}

/** True when the URL points at an HLS playlist. */
export function isManifest(url: string | null | undefined): boolean {
  if (!url) return false;
  return /\.m3u8(\?|#|$)/i.test(url);
}

/** Strip the `url|Label` wrapper used by the agenda. */
export function stripLabel(entry: string | null | undefined): string {
  if (!entry) return "";
  const bar = entry.indexOf("|");
  return (bar < 0 ? entry : entry.slice(0, bar)).trim();
}

export function labelOfEntry(entry: string | null | undefined): string {
  if (!entry) return "";
  const bar = entry.indexOf("|");
  return bar < 0 ? "" : entry.slice(bar + 1).trim();
}

/** Decode a value that may be standard or URL-safe base64. */
export function decodeBase64(value: string): string | null {
  if (!value) return null;
  const cleaned = value.replace(/-/g, "+").replace(/_/g, "/").replace(/\s+/g, "");
  try {
    return Buffer.from(cleaned, "base64").toString("utf8");
  } catch {
    return null;
  }
}

/** Reject obviously private targets before the server fetches a URL. */
export function isPublicHttpUrl(value: string): boolean {
  try {
    const url = new URL(value);
    if (url.protocol !== "http:" && url.protocol !== "https:") return false;
    const host = url.hostname.toLowerCase();
    if (host === "localhost" || host.endsWith(".local") || host.endsWith(".internal")) return false;
    if (host.startsWith("[") || host.includes(":")) {
      // IPv6 literals: only allow global unicast (no loopback/link-local/ULA).
      const v6 = host.replace(/^\[|\]$/g, "");
      if (v6 === "::1" || v6.startsWith("fe80") || v6.startsWith("fc") || v6.startsWith("fd") || v6 === "::") {
        return false;
      }
    }
    if (/^\d+\.\d+\.\d+\.\d+$/.test(host)) {
      const [a, b] = host.split(".").map(Number);
      if (a === 10 || a === 127 || a === 0) return false;
      if (a === 192 && b === 168) return false;
      if (a === 172 && b >= 16 && b <= 31) return false;
      if (a === 169 && b === 254) return false;
    }
    return true;
  } catch {
    return false;
  }
}

/** Provider pages the resolver knows how to open (agenda links only). */
const PROVIDER_HOSTS = [
  "tvf90.com",
  "tv-90.com",
  "streamtp99a.sbs",
  "streamtp-golden1.click",
  "la18hd.su",
  "streamxhd1.com",
  "streamxhd.click",
  "streamxhd.sbs",
  "stream04.lat",
  "futbol-libre.app",
];

export function isKnownProviderHost(value: string): boolean {
  try {
    const host = new URL(stripLabel(value)).hostname.toLowerCase().replace(/^www\./, "");
    return PROVIDER_HOSTS.some((known) => host === known || host.endsWith(`.${known}`));
  } catch {
    return false;
  }
}
