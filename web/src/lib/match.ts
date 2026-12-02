import { leagueCategory, leagueRank } from "./catalog";
import type { Match } from "./types";

export interface MatchInput {
  id: string;
  home: string;
  away: string;
  league: string;
  kickoff?: string;
  timeEcu?: string;
  expiresAt?: number;
  finished?: boolean;
  links?: string[];
  url?: string;
  sources?: number;
}

/** Build a wire match with the derived fields the UI expects. */
export function makeMatch(input: MatchInput): Match {
  const links = input.links ?? [];
  const sources = input.sources ?? links.length;
  return {
    id: input.id,
    home: input.home,
    away: input.away,
    league: input.league,
    kickoff: input.kickoff ?? "",
    timeEcu: input.timeEcu ?? "",
    expiresAt: Math.max(0, input.expiresAt ?? 0),
    finished: input.finished ?? false,
    links,
    url: input.url ?? (links.length ? links[0].split("|")[0] : ""),
    sources: Math.max(0, sources),
    rank: leagueRank(input.league),
    category: leagueCategory(input.league),
  };
}
