import type { Match } from "./types";

/** `["url|ESPN", "url2|TNT"]` -> `"ESPN · TNT"` (max 3). */
export function channelSummary(links: string[]): string {
  const names = new Set<string>();
  for (const link of links ?? []) {
    const bar = link.indexOf("|");
    if (bar < 0) continue;
    const name = link.slice(bar + 1).trim();
    if (name) names.add(name);
    if (names.size >= 3) break;
  }
  return [...names].join(" · ");
}

/** `"url|ESPN"` -> `"ESPN"`. */
export function labelOf(entry: string): string {
  const bar = entry.indexOf("|");
  return bar < 0 ? "" : entry.slice(bar + 1).trim();
}

export function providerOf(entry: string): string {
  const bar = entry.indexOf("|");
  return (bar < 0 ? entry : entry.slice(0, bar)).trim();
}

/** Stable key used by favorites and deep links. */
export function matchKey(match: Pick<Match, "id">): string {
  return match.id;
}
