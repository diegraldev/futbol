/** Wire types shared by the API routes and the client. */

export type MatchState = "live" | "upcoming" | "finished";

/** A match as published by `/api/agenda`. */
export interface Match {
  /** Stable id (`diary-*`, `sx-*`, `espn-*`). */
  id: string;
  home: string;
  away: string;
  league: string;
  /** ISO-8601 UTC kickoff, or "" when the source did not publish a date. */
  kickoff: string;
  /** Kickoff clock in Ecuador (UTC-5), e.g. "20:30". */
  timeEcu: string;
  /** End of the event lifecycle published by the source (epoch ms, 0 = unknown). */
  expiresAt: number;
  /** An external source (ESPN) says the match already finished. */
  finished: boolean;
  /** Provider entries, `url|Channel name`. */
  links: string[];
  /** First provider URL (what the player opens). */
  url: string;
  /** Playable sources announced by the source. */
  sources: number;
  /** League prestige for sorting (lower = more important). */
  rank: number;
  /** Canonical category used by the league chips. */
  category: LeagueCategory;
}

export type LeagueCategory =
  | "CHAMPIONS"
  | "PREMIER"
  | "LALIGA"
  | "SERIEA"
  | "BUNDESLIGA"
  | "LIGUE1"
  | "SUDAMERICA"
  | "OTROS";

export interface Channel {
  slug: string;
  name: string;
  category: string;
  /** Provider page for the channel on a specific mirror. */
  providerUrl: string;
  /** Text used by the fallback badge. */
  initials: string;
}

export interface SourceHealth {
  lane: string;
  ok: boolean;
  count: number;
  ms: number;
}

export interface AgendaResponse {
  /** Server build time. */
  updatedAt: number;
  /** Matches for yesterday, today and tomorrow (Ecuador). */
  matches: Match[];
  /** Per-lane diagnostics shown in the status bar. */
  health: SourceHealth[];
  /** Football matches dropped because no provider published them (diagnostic). */
  unplayable: number;
}

export interface StreamSource {
  /** Direct manifest URL (play in the browser when CORS allows it). */
  url: string;
  /** Signed same-origin proxy for the manifest (fallback). */
  proxy: string;
  label: string;
  referer: string;
  /** 2 = live signal, 1 = static playlist, 0 = unverified. */
  quality: number;
}

export interface StreamResponse {
  sources: StreamSource[];
  /** Provider URL that was inspected (useful for diagnostics). */
  looked: string[];
  error?: string;
}
