/**
 * The public "diario" JSON used by the live Fútbol Libre mirrors.
 * It is the only lane that publishes per-match provider embeds, so it is what
 * makes a match actually playable.
 *
 * Shape (verified 2026-12-02):
 * {"data":[{"id":43941,"attributes":{
 *    "diary_description":"Copa de Italia: \nComo vs Cremonese",
 *    "diary_hour":"15:00:00","date_diary":"2026-12-02",
 *    "embeds":{"data":[{"attributes":{"embed_name":"Dsports 2",
 *      "embed_iframe":"/embed/eventos.html?r=aHR0cHM6..."}}]}}}]}
 */

import { filterFootball } from "../catalog";
import { decodeBase64, fetchJson, fetchText } from "../http";
import { makeMatch } from "../match";
import { isoUtc, horaEcu, parseEcuDateTime } from "../time";
import type { Match } from "../types";

export const DIARY_URL = "https://api.wqxag.com/diaries.json";

const DISCOVERY_CONFIGS = [
  "https://futbollibrego.org/js/config.js",
  "https://futbollibretvhd.org/js/config.js",
  "https://futbollibretvplus.org/js/config.js",
];

const AGENDA_DECL = /AGENDA_URL\s*=\s*["']([^"']+)["']/;
const EMBED_B64 = /[?&]r=([A-Za-z0-9+/=_-]{16,})/;
const EVENT = /^(?:(.+?):\s*)?(.+?)\s+vs\.?\s+(.+)$/is;

interface DiaryEmbedAttributes {
  embed_name?: string;
  embed_iframe?: string;
}

interface DiaryEvent {
  id?: number | string;
  attributes?: {
    diary_description?: string;
    diary_hour?: string;
    date_diary?: string;
    embeds?: { data?: { attributes?: DiaryEmbedAttributes }[] };
  };
}

/** Provider URL hidden in `/embed/eventos.html?r=<base64>`. */
export function decodeEmbed(iframe: string): string | null {
  if (!iframe) return null;
  const match = EMBED_B64.exec(iframe);
  if (match) {
    const decoded = decodeBase64(match[1]);
    if (decoded && /^https?:\/\//i.test(decoded.trim())) return decoded.trim();
  }
  if (iframe.startsWith("//")) return `https:${iframe}`;
  if (iframe.startsWith("/")) return null;
  return /^https?:\/\//i.test(iframe) ? iframe : null;
}

function entryUrl(entry: string): string {
  const bar = entry.indexOf("|");
  return (bar < 0 ? entry : entry.slice(0, bar)).trim();
}

/** Diary payload -> matches. Never throws on individual events. */
export function parseDiary(payload: string): Match[] {
  const root = JSON.parse(payload) as { data?: DiaryEvent[] } | DiaryEvent[];
  const events = Array.isArray(root) ? root : Array.isArray(root.data) ? root.data : [];
  const out: Match[] = [];

  for (const event of events) {
    const attrs = event.attributes ?? (event as DiaryEvent["attributes"]);
    if (!attrs) continue;
    const description = (attrs.diary_description ?? "").replace(/\n/g, " ").trim();
    const parsed = EVENT.exec(description);
    if (!parsed) continue;

    const league = (parsed[1] ?? "").trim();
    const home = parsed[2].trim();
    const away = parsed[3].trim();
    if (!home || !away) continue;

    const startMs = parseEcuDateTime(attrs.date_diary ?? "", attrs.diary_hour ?? "");
    const plain: string[] = [];
    const drm: string[] = [];
    for (const embed of attrs.embeds?.data ?? []) {
      const iframe = embed.attributes?.embed_iframe ?? "";
      const name = (embed.attributes?.embed_name ?? "").trim();
      const url = decodeEmbed(iframe);
      if (!url) continue;
      const entry = name ? `${url}|${name}` : url;
      const target = /\/drm\//i.test(url) ? drm : plain;
      if (!target.includes(entry)) target.push(entry);
    }
    const providers = [...plain, ...drm];

    out.push(
      makeMatch({
        id: `diary-${event.id ?? Math.abs(hash(description)).toString(16)}`,
        home,
        away,
        league,
        kickoff: startMs > 0 ? isoUtc(startMs) : "",
        timeEcu: startMs > 0 ? horaEcu(startMs) : "",
        links: providers,
        url: providers.length ? entryUrl(providers[0]) : "",
        sources: providers.length,
      }),
    );
  }
  return filterFootball(out);
}

function hash(value: string): number {
  let h = 0;
  for (let i = 0; i < value.length; i++) h = (Math.imul(31, h) + value.charCodeAt(i)) | 0;
  return h;
}

/** Fetch the diary, retrying a discovered mirror when the primary host moves. */
export async function fetchDiary(): Promise<Match[]> {
  const candidates = [DIARY_URL];
  const discovered = await discoverAgendaUrl();
  if (discovered && !candidates.includes(discovered)) candidates.push(discovered);

  for (const url of candidates) {
    try {
      const payload = await fetchJson<unknown>(url, { timeoutMs: 9000 });
      const text = typeof payload === "string" ? payload : JSON.stringify(payload);
      if (!text.includes("attributes") && !text.includes("diary")) continue;
      const matches = parseDiary(text);
      if (matches.length) return matches;
    } catch {
      // Try the next candidate.
    }
  }
  return [];
}

async function discoverAgendaUrl(): Promise<string | null> {
  for (const config of DISCOVERY_CONFIGS) {
    try {
      const { body } = await fetchText(config, { timeoutMs: 5000 });
      const match = AGENDA_DECL.exec(body);
      if (match && match[1].startsWith("http")) return match[1];
    } catch {
      // Mirror down: keep looking.
    }
  }
  return null;
}
