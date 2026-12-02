/** Competition emblem mapping (ported from LeagueLogos.java). */

const LOGOS: Record<string, string> = {
  libertadores: "league_libertadores",
  sudamericana: "league_sudamericana",
  championship: "league_championship",
  champions: "league_champions",
  brasileirao: "league_brasileirao",
  ecuador: "league_ecuador",
  colombia: "league_colombia",
  peru: "league_peru",
  ligamx: "league_ligamx",
  argentina: "league_argentina",
  mls: "league_mls",
  laliga2: "league_laliga2",
  laliga: "league_laliga",
  premier: "league_premier",
  ligue1: "league_ligue1",
  bundesliga: "league_bundesliga",
  seriea: "league_seriea",
  portugal: "league_portugal",
  eredivisie: "league_eredivisie",
  superlig: "league_superlig",
  chile: "league_chile",
};

function normalize(value: string): string {
  return value
    .normalize("NFD")
    .replace(/\p{M}+/gu, "")
    .toLowerCase()
    .replace(/\s+/g, " ")
    .trim();
}

/** League name -> file under /public/leagues, or null for the generic mark. */
export function leagueLogo(league: string): string | null {
  const l = normalize(league ?? "");
  if (!l) return null;

  if (l.includes("libertadores")) return `/leagues/${LOGOS.libertadores}.png`;
  if (l.includes("sudamericana")) return `/leagues/${LOGOS.sudamericana}.png`;
  // "Championship" (English 2nd tier) is not the Champions League.
  if (l.includes("championship")) return `/leagues/${LOGOS.championship}.png`;
  if (l.includes("champions") || l.includes("uefa")) return `/leagues/${LOGOS.champions}.png`;
  if (l.includes("brasileir") || l.includes("brasil")) return `/leagues/${LOGOS.brasileirao}.png`;
  if (l.includes("ligapro") || l.includes("ecuador")) return `/leagues/${LOGOS.ecuador}.png`;
  if (l.includes("betplay") || l.includes("colombia") || l.includes("primera a")) return `/leagues/${LOGOS.colombia}.png`;
  if (l.includes("liga 1") || l.includes("peru")) return `/leagues/${LOGOS.peru}.png`;
  if (l.includes("liga mx") || l.includes("mexico")) return `/leagues/${LOGOS.ligamx}.png`;
  if (l.includes("liga profesional") || l.includes("argentina")) return `/leagues/${LOGOS.argentina}.png`;
  if (l.includes("mls")) return `/leagues/${LOGOS.mls}.png`;
  if (l.includes("laliga 2") || l.includes("la liga 2") || l.includes("smartbank") || l.includes("segunda division")) {
    return `/leagues/${LOGOS.laliga2}.png`;
  }
  if (l.includes("laliga") || l.includes("la liga")) return `/leagues/${LOGOS.laliga}.png`;
  if (l.includes("premier") || l.includes("epl")) return `/leagues/${LOGOS.premier}.png`;
  if (l.includes("ligue 1") || l.includes("ligue1")) return `/leagues/${LOGOS.ligue1}.png`;
  if (l.includes("bundesliga")) return `/leagues/${LOGOS.bundesliga}.png`;
  if (l.includes("serie a") || l.includes("serie-a")) return `/leagues/${LOGOS.seriea}.png`;
  if (l.includes("primeira liga") || l.includes("portugal")) return `/leagues/${LOGOS.portugal}.png`;
  if (l.includes("eredivisie")) return `/leagues/${LOGOS.eredivisie}.png`;
  if (l.includes("super lig") || l.includes("superlig")) return `/leagues/${LOGOS.superlig}.png`;
  if (l.includes("primera division") || l.includes("chile")) return `/leagues/${LOGOS.chile}.png`;
  return null;
}
