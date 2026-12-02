/** Text normalisation and fuzzy team-name matching (ported from the Android app). */

const WS = /\s+/g;

/** Lowercase, no accents, `&` as a space, single spaces. */
export function flat(value: string | null | undefined): string {
  if (!value) return "";
  return value
    .normalize("NFD")
    .replace(/\p{M}+/gu, "")
    .toLowerCase()
    .replace(/&/g, " ")
    .replace(WS, " ")
    .trim();
}

/** Characters NFD does not decompose (Turkish, Nordic, German…). */
function asciiFold(value: string): string {
  return value
    .replace(/ı/g, "i")
    .replace(/İ/g, "I")
    .replace(/[øØ]/g, "o")
    .replace(/[łŁ]/g, "l")
    .replace(/[đĐ]/g, "d")
    .replace(/[æÆ]/g, "a")
    .replace(/[œŒ]/g, "o")
    .replace(/ß/g, "ss")
    .replace(/þ/g, "th");
}

const TEAM_ALIASES: Record<string, string> = {
  munchen: "munich",
  monchengladbach: "gladbach",
  milano: "milan",
  internazionale: "inter",
  torino: "turin",
  koln: "cologne",
  genova: "genoa",
  lisboa: "lisbon",
  wien: "vienna",
  wolves: "wolverhampton",
  spurs: "tottenham",
  marseille: "marsella",
};

const NON_SIGNIFICANT = new Set([
  "fc", "cf", "sc", "ca", "cd", "ac", "as", "ss", "us", "fk", "acf", "afc",
  "club", "de", "del", "do", "da", "das", "dos", "the",
]);

/** Team name -> comparison key: no accents, no filler words, alias-folded. */
export function normTeam(name: string | null | undefined): string {
  if (!name) return "";
  const folded = asciiFold(name.trim()).normalize("NFD").replace(/\p{M}+/gu, "");
  const cleaned = folded
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, " ")
    .trim();
  if (!cleaned) return "";
  const out: string[] = [];
  for (const token of cleaned.split(" ")) {
    if (NON_SIGNIFICANT.has(token)) continue;
    if (token.length <= 1) continue;
    const alias = TEAM_ALIASES[token] ?? token;
    if (alias) out.push(alias);
  }
  return out.length ? out.join(" ") : cleaned;
}

const CATEGORY = /(u\d{2}|sub\d{2}|women|femenino|femenina|femeni|reserves?|juvenil)/g;

/** Squad qualifiers (u17, women, reserves) that must match exactly. */
function qualifiers(value: string): string {
  return (value.match(CATEGORY) ?? []).join(",");
}

function coreTokens(value: string): string[] {
  return value.split(" ").filter((t) => t.length >= 5);
}

function anyTokens(value: string, minLength: number): string[] {
  return value.split(" ").filter((t) => t.length >= minLength);
}

function prefixMatch(xs: string[], ys: string[]): boolean {
  for (const x of xs) {
    for (const y of ys) {
      if (x === y) continue;
      if (x.length >= 4 && y.length >= 4 && (x.startsWith(y) || y.startsWith(x) || x.endsWith(y) || y.endsWith(x))) {
        return true;
      }
    }
  }
  return false;
}

/** Sørensen–Dice coefficient over bigrams. */
export function dice(a: string, b: string): number {
  if (a.length < 2 || b.length < 2) return 0;
  const counts = new Map<string, number>();
  for (let i = 0; i < a.length - 1; i++) {
    const bigram = a.slice(i, i + 2);
    counts.set(bigram, (counts.get(bigram) ?? 0) + 1);
  }
  let shared = 0;
  for (let i = 0; i < b.length - 1; i++) {
    const bigram = b.slice(i, i + 2);
    const current = counts.get(bigram) ?? 0;
    if (current > 0) {
      shared++;
      counts.set(bigram, current - 1);
    }
  }
  return (2 * shared) / (a.length - 1 + (b.length - 1));
}

/**
 * 0..1 similarity between two NORMALISED team keys. Only strong evidence
 * reaches 0.8, because a false positive merges two different matches.
 */
export function teamSim(a: string, b: string): number {
  if (!a || !b) return 0;
  if (a === b) return 1;
  if (qualifiers(a) !== qualifiers(b)) return 0;
  const ta = coreTokens(a);
  const tb = coreTokens(b);
  if (ta.length && tb.length) {
    if (ta.join(" ") === tb.join(" ")) return 0.95;
    const setA = new Set(ta);
    const setB = new Set(tb);
    const aInB = ta.every((t) => setB.has(t));
    const bInA = tb.every((t) => setA.has(t));
    if (aInB || bInA) return 0.9;
    if (prefixMatch(ta, tb)) return 0.85;
    if (dice(a, b) >= 0.82) return 0.8;
    return 0;
  }
  return prefixMatch(anyTokens(a, 4), anyTokens(b, 4)) ? 0.8 : 0;
}

/** Similarity of two raw team names, order-insensitive handled by the caller. */
export function sameTeams(aHome: string, aAway: string, bHome: string, bAway: string): number {
  const straight = Math.min(teamSim(normTeam(aHome), normTeam(bHome)), teamSim(normTeam(aAway), normTeam(bAway)));
  const crossed = Math.min(teamSim(normTeam(aHome), normTeam(bAway)), teamSim(normTeam(aAway), normTeam(bHome)));
  return Math.max(straight, crossed);
}
