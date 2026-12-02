/**
 * Agenda orchestrator: three independent lanes (diary JSON, Streamx JSON,
 * ESPN calendar) merged into one list. Every lane is optional: a failed fetch
 * never empties the agenda while another one answered.
 */

import { flat, sameTeams } from "./normalize";
import { fetchDiary } from "./sources/diary";
import { loadEspnWindow, verifyWithEspn, type EspnGame, type EspnWindow, startMs } from "./sources/espn";
import { fetchStreamx } from "./sources/streamx";
import { sortMatches } from "./catalog";
import type { AgendaResponse, Match, SourceHealth } from "./types";

const CACHE_TTL_MS = 45_000;
const MAX_REFINE_MS = 6 * 60 * 60 * 1000;

let cache: { at: number; data: AgendaResponse } | null = null;
let inflight: Promise<AgendaResponse> | null = null;

interface Timed<T> {
  ok: boolean;
  value: T | null;
  ms: number;
}

async function timed<T>(run: () => Promise<T>): Promise<Timed<T>> {
  const started = Date.now();
  try {
    return { ok: true, value: await run(), ms: Date.now() - started };
  } catch {
    return { ok: false, value: null, ms: Date.now() - started };
  }
}

/** Merge two cards that describe the SAME match (fuzzy teams + close kickoff). */
function sameMatch(a: Match, b: Match): boolean {
  const ta = startMs(a);
  const tb = startMs(b);
  if (ta > 0 && tb > 0) {
    if (Math.abs(ta - tb) > MAX_REFINE_MS) return false;
  } else {
    const ha = (a.timeEcu ?? "").trim();
    const hb = (b.timeEcu ?? "").trim();
    if (ha && hb && ha !== hb) return false;
  }
  return sameTeams(a.home, a.away, b.home, b.away) >= 0.8;
}

function addLink(match: Match, link: string) {
  if (link && !match.links.includes(link)) match.links.push(link);
}

function mergeInto(keep: Match, drop: Match) {
  for (const link of drop.links) addLink(keep, link);
  if (keep.sources <= 0 && drop.sources > 0) keep.sources = drop.sources;
  if (!keep.url && drop.url) keep.url = drop.url;
  if (drop.expiresAt > 0 && (keep.expiresAt <= 0 || drop.expiresAt < keep.expiresAt)) {
    keep.expiresAt = drop.expiresAt;
  }
  if (drop.finished) keep.finished = true;

  const keepStart = startMs(keep);
  const dropStart = startMs(drop);
  const dropIsEspn = drop.id.startsWith("espn-");
  if (keepStart <= 0 && dropStart > 0) {
    keep.kickoff = drop.kickoff;
    keep.timeEcu = drop.timeEcu;
  } else if (dropIsEspn && dropStart > 0 && dropStart !== keepStart && Math.abs(dropStart - keepStart) <= MAX_REFINE_MS) {
    keep.kickoff = drop.kickoff;
    keep.timeEcu = drop.timeEcu;
  }

  const keepLiga = (keep.league ?? "").trim();
  const dropLiga = (drop.league ?? "").trim();
  if ((!keepLiga || flat(keepLiga) === "futbol") && dropLiga) keep.league = dropLiga;
}

/** The playable card wins; it keeps its provider links and order. */
function deduplicate(input: Match[]): Match[] {
  const out: Match[] = [];
  for (const match of input) {
    const index = out.findIndex((existing) => sameMatch(existing, match));
    if (index < 0) {
      out.push(match);
      continue;
    }
    const existing = out[index];
    const keepNew = match.sources > 0 && existing.sources <= 0;
    const keep = keepNew ? match : existing;
    const drop = keepNew ? existing : match;
    mergeInto(keep, drop);
    if (keepNew) out[index] = match;
  }
  return out;
}

async function build(): Promise<AgendaResponse> {
  const now = Date.now();
  const [diary, streamx, espn] = await Promise.all([
    timed(fetchDiary),
    timed(fetchStreamx),
    timed<EspnWindow>(() => loadEspnWindow(now)),
  ]);

  const diaryMatches = diary.value ?? [];
  const streamxMatches = streamx.value ?? [];
  const espnWindow = espn.value;
  const espnMatches = espnWindow?.matches ?? [];
  const games: EspnGame[] = espnWindow?.games ?? [];

  const all = [...diaryMatches, ...streamxMatches, ...espnMatches];
  verifyWithEspn(all, games);

  const sorted = sortMatches(deduplicate(all), now);

  const health: SourceHealth[] = [
    { lane: "diario", ok: diary.ok && diaryMatches.length > 0, count: diaryMatches.length, ms: diary.ms },
    { lane: "streamx", ok: streamx.ok && streamxMatches.length > 0, count: streamxMatches.length, ms: streamx.ms },
    { lane: "espn", ok: espn.ok && espnMatches.length > 0, count: espnMatches.length, ms: espn.ms },
  ];

  return {
    updatedAt: Date.now(),
    matches: sorted,
    health,
    unplayable: sorted.filter((m) => m.sources <= 0).length,
  };
}

/** Agenda for yesterday/today/tomorrow, cached for a few seconds. */
export async function getAgenda(force = false): Promise<AgendaResponse> {
  const fresh = cache && Date.now() - cache.at < CACHE_TTL_MS;
  if (!force && fresh) return cache!.data;
  if (inflight) return inflight;
  inflight = build()
    .then((data) => {
      // Never cache an empty agenda: the next request should retry the sources.
      if (data.matches.length) cache = { at: Date.now(), data };
      return data;
    })
    .finally(() => {
      inflight = null;
    });
  return inflight;
}
