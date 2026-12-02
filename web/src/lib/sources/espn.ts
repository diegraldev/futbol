/**
 * ESPN's public scoreboard: the full calendar for yesterday/today/tomorrow and
 * the external truth used to correct wrong kickoff times. It carries no
 * streams, but it means the agenda is never empty while there is internet and
 * that a match the feed re-dated by +24 h is not shown as LIVE.
 */

import { isAllowedCompetition } from "../catalog";
import { fetchJson } from "../http";
import { makeMatch } from "../match";
import { normTeam, teamSim } from "../normalize";
import { horaEcu, isoUtc, parseIso } from "../time";
import type { Match } from "../types";

const SCOREBOARD =
  "https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard?dates=%s&limit=1000";

/** Known offset is 24 h; 36 h leaves margin without crossing days. */
const MAX_DISTANCE_MS = 36 * 60 * 60 * 1000;
/** Fine time corrections (19:45 -> 20:00) that keep the same day. */
const MAX_REFINE_MS = 6 * 60 * 60 * 1000;

const LEAGUE_NAMES: Record<string, string> = {
  "eng.1": "Premier League",
  "eng.fa": "FA Cup",
  "eng.league_cup": "EFL Cup",
  "esp.1": "LaLiga",
  "esp.copa_del_rey": "Copa del Rey",
  "esp.super_cup": "Supercopa de España",
  "ita.1": "Serie A",
  "ita.coppa_italia": "Coppa Italia",
  "ita.super_cup": "Supercoppa Italiana",
  "ger.1": "Bundesliga",
  "ger.dfb_pokal": "DFB-Pokal",
  "ger.super_cup": "DFL-Supercup",
  "fra.1": "Ligue 1",
  "fra.coupe_de_france": "Coupe de France",
  "fra.super_cup": "Trophée des Champions",
  "uefa.champions": "Champions League",
  "uefa.europa": "Europa League",
  "uefa.europa.conf": "Conference League",
  "uefa.super_cup": "Supercopa de Europa",
  "usa.1": "MLS",
  "concacaf.leagues.cup": "Leagues Cup",
  "conmebol.libertadores": "Copa Libertadores",
  "conmebol.sudamericana": "Copa Sudamericana",
  "conmebol.recopa": "Recopa Sudamericana",
  "ecu.1": "LigaPro Ecuador",
  "arg.1": "Liga Profesional",
  "arg.copa": "Copa Argentina",
  "arg.copa_de_la_superliga": "Copa de la Liga",
  "arg.supercopa": "Supercopa Argentina",
  "arg.trofeo_de_la_campeones": "Trofeo de Campeones",
  "fifa.world": "Mundial",
  "conmebol.america": "Copa América",
  "uefa.euro": "Eurocopa",
  "uefa.euroq": "Clasificación Eurocopa",
  "uefa.nations": "Nations League",
  "concacaf.nations.league": "Nations League CONCACAF",
  "concacaf.gold": "Gold Cup",
  "concacaf.gold_qual": "Clasificación Gold Cup",
  "fifa.friendly": "Amistoso Internacional",
  "global.finalissima": "Finalissima",
};

export interface EspnGame {
  id: string;
  home: string;
  away: string;
  league: string;
  startMs: number;
  finished: boolean;
}

interface EspnCompetitor {
  homeAway?: string;
  team?: { displayName?: string; name?: string };
}

interface EspnLink {
  href?: string;
}

interface EspnCompetition {
  status?: { type?: { state?: string; completed?: boolean } };
  competitors?: EspnCompetitor[];
  altGameNote?: string;
}

interface EspnEvent {
  id?: string;
  date?: string;
  name?: string;
  season?: { slug?: string };
  competitions?: EspnCompetition[];
  links?: EspnLink[];
}

interface EspnScoreboard {
  events?: EspnEvent[];
}

const ESPN_LEAGUE_IN_LINK = /\/league\/([a-z0-9_.-]+)/i;
const GENERIC_ROUND = /\b(round|phase|group|preliminar|qualif|playoff|play-offs?|leg)\b/i;

function normalizeSlug(slug: string | null | undefined): string {
  return (slug ?? "").trim().toLowerCase().split("?")[0];
}

/** `2026-27-english-premier-league` -> `English Premier League`. */
function prettyLeague(slug: string): string {
  const s = slug.trim().replace(/^\d{4}(-\d{2})?-/, "");
  if (!s) return "";
  return s
    .split("-")
    .filter(Boolean)
    .map((part) => part[0].toUpperCase() + part.slice(1))
    .join(" ");
}

/** `Copa del Rey, Second Round` -> `Copa del Rey`. */
function stripRound(value: string): string {
  const comma = value.indexOf(",");
  return (comma > 0 ? value.slice(0, comma) : value).trim();
}

function translateLeague(name: string): string {
  const key = name.toLowerCase();
  let suffix = "";
  if (key.includes("women") || key.includes("femenin")) suffix = " Femenino";
  if (key.includes("wwcq") || key.includes("women's world cup qualifiers")) return `Eliminatorias Mundial${suffix}`;
  if (key.includes("english premier")) return "Premier League";
  if (key.includes("spanish laliga") || key.includes("la liga")) return "LaLiga";
  if (key.includes("uefa champions")) return "Champions League";
  if (key.includes("uefa europa")) return "Europa League";
  if (key.includes("copa del rey")) return "Copa del Rey";
  if (key.includes("italian serie a") || key.includes("serie a")) return "Serie A";
  if (key.includes("german bundesliga") || key.includes("bundesliga")) return "Bundesliga";
  if (key.includes("french ligue 1") || key.includes("ligue 1")) return "Ligue 1";
  if (key.includes("copa libertadores")) return "Copa Libertadores";
  if (key.includes("copa sudamericana")) return "Copa Sudamericana";
  if (key.includes("brazil") && key.includes("serie")) return "Brasileirão";
  if (key.includes("ligamx") || key.includes("mexican liga")) return "Liga MX";
  if (key.includes("colombian")) return "Liga BetPlay";
  if (key.includes("ecuador") || key.includes("ligapro")) return "LigaPro Ecuador";
  if (key.includes("argentine") || key.includes("argentina")) return "Liga Profesional";
  if (key.includes("chilean") || key.includes("chile")) return "Liga Chile";
  if (key.includes("peruvian") || key.includes("peru")) return "Liga 1 Perú";
  if (key.includes("world-cup-qualifiers") || key.includes("world cup qualifiers") || key.includes("eliminatorias") || key.includes("clasificatorias")) {
    return `Eliminatorias Mundial${suffix}`;
  }
  if (key.includes("world cup") || key.includes("copa del mundo") || key.includes("mundial")) return `Mundial${suffix}`;
  if (key.includes("fifa")) return "FIFA";
  return name;
}

function espnLeagueName(slug: string, competition: EspnCompetition, event: EspnEvent): string {
  const mapped = LEAGUE_NAMES[normalizeSlug(slug)];
  if (mapped) return mapped;
  if (normalizeSlug(slug).startsWith("fifa.worldq.")) return "Eliminatorias Mundial";

  const seasonSlug = (event.season?.slug ?? "").trim();
  const alt = (competition.altGameNote ?? "").trim();
  const fromSlug = prettyLeague(seasonSlug);
  const fromAlt = alt ? stripRound(alt) : "";
  const best = GENERIC_ROUND.test(fromSlug) || !fromSlug ? (fromAlt || fromSlug) : fromSlug;
  return translateLeague(best || "Fútbol");
}

function slugFromEvent(event: EspnEvent): string {
  for (const link of event.links ?? []) {
    const match = ESPN_LEAGUE_IN_LINK.exec(link.href ?? "");
    if (match) return normalizeSlug(match[1]);
  }
  return "";
}

/** Scoreboard for one UTC day. Never throws. */
export async function fetchEspn(instantMs: number): Promise<EspnGame[]> {
  const games: EspnGame[] = [];
  const day = new Date(instantMs).toISOString().slice(0, 10).replace(/-/g, "");
  if (day.length !== 8) return games;
  try {
    const data = await fetchJson<EspnScoreboard>(SCOREBOARD.replace("%s", day), { timeoutMs: 9000 });
    for (const event of data.events ?? []) {
      const startMs = parseIso(event.date ?? "");
      if (startMs <= 0) continue;
      const competition = event.competitions?.[0];
      if (!competition) continue;

      const state = competition.status?.type?.state ?? "";
      const finished = state.toLowerCase() === "post" || competition.status?.type?.completed === true;

      let home: string | null = null;
      let away: string | null = null;
      for (const competitor of competition.competitors ?? []) {
        const name = competitor.team?.displayName ?? competitor.team?.name ?? "";
        if (!name) continue;
        if ((competitor.homeAway ?? "").toLowerCase() === "home") home = name;
        else away = name;
      }
      if (!home || !away) {
        const name = event.name ?? "";
        const at = name.indexOf(" at ");
        if (at > 0) {
          away = name.slice(0, at).trim();
          home = name.slice(at + 4).trim();
        }
      }
      if (!home || !away) continue;

      const slug = slugFromEvent(event);
      const league = espnLeagueName(slug, competition, event);
      // Curated catalog: check the RAW competition name as well, so markers
      // like "women" or "U-20" are not lost in translation.
      const rawLeague = (competition.altGameNote ?? "").trim();
      if ((rawLeague && !isAllowedCompetition(rawLeague, slug)) || !isAllowedCompetition(league, slug)) {
        continue;
      }

      games.push({ id: event.id ?? "", home, away, league, startMs, finished });
    }
  } catch {
    // ESPN down: the agenda keeps the other lanes.
  }
  return games;
}

export interface EspnWindow {
  games: EspnGame[];
  matches: Match[];
}

/** Yesterday, today and tomorrow (Ecuador) in three parallel requests. */
export async function loadEspnWindow(now = Date.now()): Promise<EspnWindow> {
  const day = 24 * 60 * 60 * 1000;
  const chunks = await Promise.all([fetchEspn(now - day), fetchEspn(now), fetchEspn(now + day)]);
  const games = chunks.flat();
  const matches = games.map((game) =>
    makeMatch({
      id: `espn-${game.id || hash(`${game.home}${game.away}${game.league}`)}`,
      home: game.home,
      away: game.away,
      league: game.league,
      kickoff: isoUtc(game.startMs),
      timeEcu: horaEcu(game.startMs),
      finished: game.finished,
    }),
  );
  return { games, matches };
}

function hash(value: string): string {
  let h = 0;
  for (let i = 0; i < value.length; i++) h = (Math.imul(31, h) + value.charCodeAt(i)) | 0;
  return (h >>> 0).toString(16);
}

/** Start of a match in ms, or 0 when it has no valid kickoff. */
export function startMs(match: Pick<Match, "kickoff">): number {
  const ms = parseIso(match.kickoff);
  return ms < 0 ? 0 : ms;
}

/**
 * Correct date/state with ESPN's truth. If ESPN has the same match and it
 * already finished, the match becomes FINISHED and the real date is restored.
 * Fail-open: without ESPN data nothing is touched.
 */
export function verifyWithEspn(matches: Match[], games: EspnGame[]): void {
  if (!matches.length || !games.length) return;
  for (const match of matches) {
    const claimed = startMs(match);
    if (claimed <= 0) continue;

    const homeKey = normTeam(match.home);
    const awayKey = normTeam(match.away);
    let best: EspnGame | null = null;
    let bestScore = 0;
    let bestDistance = Number.MAX_SAFE_INTEGER;

    for (const game of games) {
      const distance = Math.abs(game.startMs - claimed);
      if (distance > MAX_DISTANCE_MS) continue;
      // Both teams must match; a false positive here would mark a live match
      // as finished.
      const straight = Math.min(teamSim(homeKey, normTeam(game.home)), teamSim(awayKey, normTeam(game.away)));
      const crossed = Math.min(teamSim(homeKey, normTeam(game.away)), teamSim(awayKey, normTeam(game.home)));
      const score = Math.max(straight, crossed);
      if (score < 0.8) continue;
      if (score > bestScore || (score === bestScore && distance < bestDistance)) {
        best = game;
        bestScore = score;
        bestDistance = distance;
      }
    }
    if (!best) continue;

    if (best.finished) match.finished = true;
    const move = best.finished || bestDistance <= MAX_REFINE_MS;
    if (move && best.startMs !== claimed) {
      match.kickoff = isoUtc(best.startMs);
      match.timeEcu = horaEcu(best.startMs);
    }
  }
}
