/**
 * JSON agenda from streamxhd1.com. Unlike the diary, it publishes a list of
 * per-event servers, which adds playable matches the diary does not carry.
 *
 * {"sports":[{"id":"football","leagues":[{"name":"Copa del Rey","events":[
 *   {"title":"Numancia vs Athletic Club","homeTeam":"Numancia",
 *    "awayTeam":"Athletic Club","time":"2026-12-01T15:00:00-05:00",
 *    "servers":[{"name":"ESPN +","url":"https://…/live1.php?stream=espnplus1",
 *                "active":true}]}]}]}]}
 */

import { isAllowedCompetition } from "../catalog";
import { fetchJson } from "../http";
import { makeMatch } from "../match";
import { dayOffsetEcu, horaEcu, isoUtc, parseEcuDateTime } from "../time";
import type { Match } from "../types";

export const STREAMX_URL = "https://streamxhd1.com/eventos.json";
const REFERER = "https://streamxhd1.com/";

const DATE_TIME = /(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2})(?::(\d{2}))?/;
const OFFSET = /([+-])(\d{2}):?(\d{2})\s*$/;
const VS = /\s+vs\.?\s+/i;
const ECU_OFFSET_MINUTES = -300;

/** Provider hosts the resolver knows how to open. */
const KNOWN_PROVIDER_HOSTS = ["//streamtp99a.sbs", "//tvf90.com", "//tv-90.com", "//la18hd.su", "//streamxhd1.com"];

interface StreamxServer {
  name?: string;
  url?: string;
  active?: boolean;
}

interface StreamxEvent {
  title?: string;
  league?: string;
  time?: string;
  homeTeam?: string;
  awayTeam?: string;
  status?: string;
  servers?: StreamxServer[];
}

interface StreamxLeague {
  name?: string;
  events?: StreamxEvent[];
}

interface StreamxSport {
  id?: string;
  name?: string;
  leagues?: StreamxLeague[];
}

function isFootballSport(sport: StreamxSport): boolean {
  const id = (sport.id ?? "").toLowerCase();
  if (["football", "futbol", "fútbol", "soccer"].includes(id)) return true;
  const name = (sport.name ?? "").toLowerCase();
  return name.includes("fútbol") || name.includes("futbol") || name.includes("football");
}

function slugOf(url: string): string {
  const at = url.indexOf("?stream=") >= 0 ? url.indexOf("?stream=") : url.indexOf("&stream=");
  if (at < 0) return "";
  const rest = url.slice(at + "?stream=".length);
  const amp = rest.indexOf("&");
  return (amp < 0 ? rest : rest.slice(0, amp)).trim();
}

const isDrm = (url: string) => /\/drm\//i.test(url);

/** Normalise an unknown provider URL onto a mirror the resolver can play. */
export function canonicalProvider(url: string): string {
  if (!url) return "";
  const lower = url.toLowerCase();
  if (KNOWN_PROVIDER_HOSTS.some((host) => lower.includes(host))) return url;
  if (isDrm(lower)) return url;
  const slug = slugOf(url);
  return slug ? `https://streamxhd1.com/live1.php?stream=${encodeURIComponent(slug)}` : url;
}

/** Kickoff instant from `2026-12-01T15:00:00-05:00` or `2026-12-01 15:00`. */
export function parseStreamxStart(value: string): number {
  if (!value) return -1;
  const match = DATE_TIME.exec(value);
  if (!match) return -1;
  const date = match[1];
  const hour = match[3] ? `${match[2]}:${match[3]}` : `${match[2]}:00`;
  // The wall clock is first read as Ecuador (UTC-5)…
  const wall = parseEcuDateTime(date, hour);
  if (wall <= 0) return -1;
  // …and corrected when the event declares another offset.
  const offset = OFFSET.exec(value.slice(match.index + match[0].length));
  let offsetMinutes = ECU_OFFSET_MINUTES;
  if (offset) {
    const sign = offset[1] === "+" ? 1 : -1;
    offsetMinutes = sign * (Number(offset[2]) * 60 + Number(offset[3]));
  }
  return wall + (ECU_OFFSET_MINUTES - offsetMinutes) * 60_000;
}

function isFinished(event: StreamxEvent): boolean {
  const status = (event.status ?? "").toLowerCase();
  if (!status) return false;
  return /final|finito|termin|ended/.test(status);
}

function serversOf(event: StreamxEvent): string[] {
  const plain: string[] = [];
  const drm: string[] = [];
  for (const server of event.servers ?? []) {
    if (server.active === false) continue;
    const url = canonicalProvider((server.url ?? "").trim());
    if (!url.startsWith("http")) continue;
    const name = (server.name ?? "").trim();
    const entry = name ? `${url}|${name}` : url;
    const target = isDrm(url) ? drm : plain;
    if (!target.includes(entry)) target.push(entry);
  }
  return [...plain, ...drm];
}

/** Parse the agenda, keeping football, the curated catalog and ±1 day. */
export function parseStreamx(payload: string, now = Date.now()): Match[] {
  const root = JSON.parse(payload) as { sports?: StreamxSport[] };
  const out: Match[] = [];
  for (const sport of root.sports ?? []) {
    if (!isFootballSport(sport)) continue;
    for (const league of sport.leagues ?? []) {
      for (const event of league.events ?? []) {
        let name = (event.league ?? "").trim();
        if (!name) name = (league.name ?? "").trim();
        if (!name || !isAllowedCompetition(name, null)) continue;

        let home = (event.homeTeam ?? "").trim();
        let away = (event.awayTeam ?? "").trim();
        if (!home || !away) {
          const parts = (event.title ?? "").trim().split(VS);
          if (parts.length !== 2) continue;
          home = parts[0].trim();
          away = parts[1].trim();
        }
        if (!home || !away) continue;

        const start = parseStreamxStart(event.time ?? "");
        if (start <= 0) continue;
        const offset = dayOffsetEcu(isoUtc(start), now);
        if (offset !== -1 && offset !== 0 && offset !== 1) continue;

        const links = serversOf(event);
        out.push(
          makeMatch({
            id: `sx-${hash(`${home}${away}${start}`)}`,
            home,
            away,
            league: name,
            kickoff: isoUtc(start),
            timeEcu: horaEcu(start),
            links,
            url: links.length ? links[0].split("|")[0] : "",
            sources: links.length,
            finished: isFinished(event),
          }),
        );
      }
    }
  }
  return out;
}

function hash(value: string): string {
  let h = 0;
  for (let i = 0; i < value.length; i++) h = (Math.imul(31, h) + value.charCodeAt(i)) | 0;
  return (h >>> 0).toString(16);
}

export async function fetchStreamx(): Promise<Match[]> {
  try {
    const data = await fetchJson<unknown>(STREAMX_URL, { referer: REFERER, timeoutMs: 9000 });
    const text = typeof data === "string" ? data : JSON.stringify(data);
    if (!text.includes("sports")) return [];
    return parseStreamx(text, Date.now());
  } catch {
    return [];
  }
}
