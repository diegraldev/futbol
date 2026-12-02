/**
 * The curated competition catalog. Mi Fútbol TV only shows the competitions
 * the user actually watches: the top European leagues and cups, UEFA club
 * competitions, Libertadores/Sudamericana, LigaPro, Argentina and the national
 * teams. Everything else (Cyprus, Estonia, women's, U-20, second divisions…)
 * is dropped before it reaches the UI.
 */

import { flat } from "./normalize";
import { classifyMatch } from "./time";
import type { LeagueCategory, Match } from "./types";

/** Exact ESPN league slugs allowed (whitelist). */
export const ALLOWED_SLUGS = new Set([
  // England: Premier League + domestic cups
  "eng.1", "eng.fa", "eng.league_cup",
  // Spain
  "esp.1", "esp.copa_del_rey", "esp.super_cup",
  // Italy
  "ita.1", "ita.coppa_italia", "ita.super_cup",
  // Germany
  "ger.1", "ger.dfb_pokal", "ger.super_cup",
  // France
  "fra.1", "fra.coupe_de_france", "fra.super_cup",
  // UEFA club competitions
  "uefa.champions", "uefa.europa", "uefa.europa.conf", "uefa.super_cup",
  // Americas
  "usa.1", "concacaf.leagues.cup",
  "conmebol.libertadores", "conmebol.sudamericana", "conmebol.recopa",
  "ecu.1", "arg.1", "arg.copa", "arg.copa_de_la_superliga",
  "arg.supercopa", "arg.trofeo_de_la_campeones",
  // National teams / FIFA
  "fifa.world", "conmebol.america", "uefa.euro", "uefa.euroq",
  "uefa.nations", "concacaf.nations.league", "concacaf.gold",
  "concacaf.gold_qual", "fifa.friendly", "global.finalissima",
]);

const ALLOWED_SLUG_PREFIXES = ["fifa.worldq."];

const ALLOWED_NAME = new RegExp(
  "(" +
    // England
    "premier league|\\bepl\\b|fa cup|copa fa|carabao|efl cup|league cup|copa de la liga inglesa|" +
    // Spain & Italy
    "laliga|la liga|copa del rey|supercopa de espana|supercopa espana|" +
    "serie a|coppa italia|copa de italia|copa italia|supercoppa|supercopa de italia|" +
    // Germany & France
    "bundesliga|dfb.?pokal|copa de alemania|dfb-?supercup|supercopa de alemania|" +
    "ligue 1|coupe de france|copa de francia|trophee des champions|supercopa de francia|" +
    // UEFA
    "champions league|liga de campeones|copa de europa|europa league|liga europa|" +
    "conference league|conferencia|supercopa de europa|uefa super cup|" +
    // Americas
    "\\bmls\\b|major league soccer|leagues cup|mls cup|ligapro|liga pro|serie a ecuador|" +
    "copa ecuador|liga profesional|primera division|torneo betano|copa argentina|" +
    "copa de la liga|copa de la superliga|libertadores|sudamericana|recopa|" +
    // National teams
    "mundial|world cup|copa del mundo|eliminatorias|clasificatorias|copa america|" +
    "eurocopa|\\beuro\\b|uefa euro|nations league|liga de naciones|gold cup|copa oro|" +
    "amistos|friendly|fecha fifa|finalissima" +
    ")",
  "i",
);

const EXCLUDED_NAME = new RegExp(
  "(" +
    "\\bw\\b|women|nwsl|wsl|femenil|femenin|feminin|" +
    "\\bu-?1[5-9]\\b|\\bu-?2[0-3]\\b|sub-?1[5-9]|sub-?2[0-3]|juvenil|youth|academy|cantera|" +
    "reserve|reservas|\\bii\\b|\\bb\\b|next pro|championship|league one|league two|national league|" +
    "premier league 2|serie b|serie c|serie d|2\\.? ?bundesliga|bundesliga 2|ligue 2|segunda|smartbank|" +
    "expansion|ascenso|primera b|primera nacional|primera a|brasil|brazil|brasileir|liga mx|mexican|" +
    "colombia|colombian|chile|chilen|peru|peruvian|uruguay|paraguay|bolivia|venezuela|caribe|caribbean|" +
    "\\bafc\\b|\\bcaf\\b|knvb|eredivisie|scottish|spfl|indian|super lig|" +
    "de clubes|clubes del mundo|club world|intercontinental" +
    ")",
  "i",
);

const NON_FOOTBALL = new RegExp(
  "\\b(nba|nhl|nfl|mlb|fiba|ufc|wwe|boxeo|boxing|tenis|tennis|atp|wta|" +
    "formula 1|f[oó]rmula 1|f1|motogp|moto gp|ciclismo|beisbol|b[eé]isbol|" +
    "baseball|lvbp|lmp|p[aá]del|pickleball|centre court|sports)\\b",
  "i",
);

const BASEBALL_TEAMS = new RegExp(
  "(leones de barranquilla|toros de sincelejo|vaqueros de monter[ií]a|" +
    "caimanes de barranquilla|tigres de cartagena)",
  "i",
);

const LIGA_PRO_WORD = /(^|[^a-z0-9])liga pro([^a-z0-9]|$)/;

function normalizeSlug(slug: string | null | undefined): string {
  if (!slug) return "";
  let s = slug.trim().toLowerCase();
  const query = s.indexOf("?");
  if (query >= 0) s = s.slice(0, query);
  return s;
}

/** Does this competition belong to the curated catalog? */
export function isAllowedCompetition(league: string, espnSlug?: string | null): boolean {
  const slug = normalizeSlug(espnSlug);
  if (slug) {
    if (ALLOWED_SLUGS.has(slug)) return true;
    if (ALLOWED_SLUG_PREFIXES.some((p) => slug.startsWith(p))) return true;
    return false;
  }
  const name = flat(league);
  if (!name) return false;
  if (EXCLUDED_NAME.test(name)) return false;
  return ALLOWED_NAME.test(name);
}

export function isFootballEvent(match: Pick<Match, "league" | "home" | "away">): boolean {
  const league = match.league ?? "";
  const teams = `${match.home ?? ""} ${match.away ?? ""}`;
  if (NON_FOOTBALL.test(league)) return false;
  if (BASEBALL_TEAMS.test(teams)) return false;
  return true;
}

/** Canonical display name for the catalog competitions. */
export function canonicalLeague(league: string): string {
  const key = flat(league);
  if (!key) return league;
  if (key.includes("fa cup") || key.includes("copa fa")) return "FA Cup";
  if (key.includes("carabao") || key.includes("efl cup") || key.includes("league cup") || key.includes("copa de la liga inglesa")) return "EFL Cup";
  if (key.includes("premier league") || key.includes("epl")) return "Premier League";
  if (key.includes("copa del rey")) return "Copa del Rey";
  if (key.includes("supercopa de espana") || key.includes("supercopa espana")) return "Supercopa de España";
  if (key.includes("laliga") || key.includes("la liga")) return "LaLiga";
  if (key.includes("coppa italia") || key.includes("copa de italia") || key.includes("copa italia") || key.includes("italian cup")) return "Coppa Italia";
  if (key.includes("supercoppa") || key.includes("supercopa de italia")) return "Supercoppa Italiana";
  if (key.includes("ligapro") || LIGA_PRO_WORD.test(key) || key.includes("serie a ecuador") || key.includes("copa ecuador")) return "LigaPro Ecuador";
  if (key.includes("serie a")) return "Serie A";
  if (key.includes("dfb") && key.includes("pokal")) return "DFB-Pokal";
  if (key.includes("copa de alemania") || key.includes("german cup")) return "DFB-Pokal";
  if (key.includes("dfb") && key.includes("supercup")) return "DFL-Supercup";
  if (key.includes("supercopa de alemania")) return "DFL-Supercup";
  if (key.includes("bundesliga")) return "Bundesliga";
  if (key.includes("coupe de france") || key.includes("copa de francia") || key.includes("french cup")) return "Coupe de France";
  if (key.includes("trophee des champions") || key.includes("supercopa de francia")) return "Trophée des Champions";
  if (key.includes("ligue 1")) return "Ligue 1";
  if (key.includes("champions league") || key.includes("liga de campeones")) return "Champions League";
  if (key.includes("europa league") || key.includes("liga europa")) return "Europa League";
  if (key.includes("conference league") || key.includes("conferencia")) return "Conference League";
  if (key.includes("supercopa de europa") || key.includes("uefa super cup")) return "Supercopa de Europa";
  if (key.includes("leagues cup")) return "Leagues Cup";
  if (key.includes("mls") || key.includes("major league soccer")) return "MLS";
  if (key.includes("libertadores")) return "Copa Libertadores";
  if (key.includes("sudamericana")) return "Copa Sudamericana";
  if (key.includes("recopa")) return "Recopa Sudamericana";
  if (key.includes("copa argentina")) return "Copa Argentina";
  if (key.includes("copa de la liga") || key.includes("copa de la superliga")) return "Copa de la Liga";
  if (key.includes("liga profesional") || key.includes("argentina")) return "Liga Profesional";
  if (key.includes("eliminatoria") || key.includes("clasificatoria") || key.includes("world cup qualifying")) return "Eliminatorias Mundial";
  if (key.includes("mundial") || key.includes("world cup")) return "Mundial";
  if (key.includes("copa america")) return "Copa América";
  if (key.includes("eurocopa") || key.includes("uefa euro") || key.includes("euro ")) return "Eurocopa";
  if (key.includes("nations league") || key.includes("liga de naciones")) return "Nations League";
  if (key.includes("gold cup") || key.includes("copa oro")) return "Gold Cup";
  if (key.includes("finalissima")) return "Finalissima";
  if (key.includes("amistos") || key.includes("friendly")) return "Amistoso Internacional";
  return league;
}

/** League prestige (lower = more important) used for sorting. */
export function leagueRank(league: string | null | undefined): number {
  if (!league) return 12;
  const l = league.toLowerCase();
  if (l.includes("champions") || l.includes("uefa")) return 0;
  if (l.includes("premier") || l.includes("epl")) return 1;
  if (l.includes("laliga") || l.includes("la liga")) return 2;
  // Ecuador before "serie a": its league is called "LigaPro Serie A".
  if (l.includes("ligapro") || l.includes("liga pro") || l.includes("ecuador")) return 7;
  if (l.includes("serie a") || l.includes("serie-a")) return 3;
  if (l.includes("bundesliga")) return 4;
  if (l.includes("ligue 1") || l.includes("ligue1")) return 5;
  if (l.includes("libertadores") || l.includes("sudamericana") || l.includes("conmebol")) return 6;
  if (l.includes("argentina") || l.includes("liga profesional")) return 8;
  if (l.includes("mls") || l.includes("major league soccer") || l.includes("leagues cup")) return 9;
  if (l.includes("mundial") || l.includes("world cup") || l.includes("eliminatoria") || l.includes("eurocopa") || l.includes("copa america") || l.includes("nations") || l.includes("amistos") || l.includes("finalissima") || l.includes("gold cup")) return 10;
  if (l.includes("brasil") || l.includes("brasileir")) return 9;
  if (l.includes("mexico") || l.includes("méxico") || l.includes("liga mx")) return 10;
  if (l.includes("copa") || l.includes("cup") || l.includes("pokal") || l.includes("coupe")) return 11;
  return 12;
}

/** Canonical chip category: CHAMPIONS, PREMIER, LALIGA, … or OTROS. */
export function leagueCategory(league: string | null | undefined): LeagueCategory {
  if (!league) return "OTROS";
  const l = league.toLowerCase();
  if (l.includes("champions") || l.includes("uefa")) return "CHAMPIONS";
  if (l.includes("premier") || l.includes("epl")) return "PREMIER";
  if (l.includes("laliga") || l.includes("la liga")) return "LALIGA";
  if (l.includes("serie a") || l.includes("serie-a")) return "SERIEA";
  if (l.includes("bundesliga")) return "BUNDESLIGA";
  if (l.includes("ligue 1") || l.includes("ligue1")) return "LIGUE1";
  if (l.includes("libertadores") || l.includes("sudamericana") || l.includes("conmebol")) return "SUDAMERICA";
  return "OTROS";
}

/** Drop non-football events and competitions outside the catalog. */
export function filterFootball(matches: Match[]): Match[] {
  const out: Match[] = [];
  for (const match of matches) {
    if (!isFootballEvent(match)) continue;
    if (!isAllowedCompetition(match.league, null)) continue;
    // Unify "Copa de Alemania" / "DFB Pokal" / "DFB-Pokal" into one name, and
    // recompute prestige/category from the canonical one.
    const league = canonicalLeague(match.league);
    out.push({ ...match, league, rank: leagueRank(league), category: leagueCategory(league) });
  }
  return out;
}

/**
 * Day order used by the UI: LIVE first, then UPCOMING, then FINISHED. Inside a
 * state, league prestige wins and kickoff time breaks the tie.
 */
export function sortMatches(matches: Match[], now = Date.now()): Match[] {
  const rankOf = (m: Match) => {
    const state = classifyMatch(m, now).state;
    return state === "live" ? 0 : state === "upcoming" ? 1 : 2;
  };
  return [...matches].sort((a, b) => {
    const sa = rankOf(a);
    const sb = rankOf(b);
    if (sa !== sb) return sa - sb;
    if (a.rank !== b.rank) return a.rank - b.rank;
    const ta = a.kickoff ? Date.parse(a.kickoff) : Number.MAX_SAFE_INTEGER;
    const tb = b.kickoff ? Date.parse(b.kickoff) : Number.MAX_SAFE_INTEGER;
    if (ta !== tb) return ta - tb;
    const c = a.league.localeCompare(b.league, "es", { sensitivity: "base" });
    if (c !== 0) return c;
    return (a.timeEcu || "").localeCompare(b.timeEcu || "");
  });
}
