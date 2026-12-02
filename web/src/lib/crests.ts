/** Team crest resolution against the offline pack in /public/crests. */

import { CREST_ALIASES, CREST_FILES } from "./crests.generated";

/** Lowercase, no accents, no punctuation (same rule as the Android client). */
export function normalizeName(value: string): string {
  const pre = value
    .replace(/ı/g, "i")
    .replace(/İ/g, "I")
    .replace(/[øØ]/g, "o")
    .replace(/[łŁ]/g, "l")
    .replace(/[đĐ]/g, "d")
    .replace(/[æÆ]/g, "a")
    .replace(/[œŒ]/g, "o")
    .replace(/ß/g, "ss")
    .replace(/þ/g, "th");
  return pre
    .normalize("NFD")
    .replace(/\p{M}+/gu, "")
    .toLowerCase()
    .replace(/&/g, " ")
    .replace(/[^a-z0-9]+/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

/** Team name -> slug of the crest file (no extension). */
export function crestSlug(team: string): string {
  const normalized = normalizeName(team);
  if (!normalized) return "";
  const direct = CREST_ALIASES[normalized];
  if (direct) return direct;

  const stripped = normalized
    .replace(/\b(fc|afc|cf|rcd|sc|ac|as|ss|ssc|ca|club|cd|ud|de|the)\b/g, " ")
    .replace(/\s+/g, " ")
    .trim();

  const alias = CREST_ALIASES[stripped];
  if (alias) return alias;

  const slug = (stripped || normalized).replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "");
  return CREST_ALIASES[slug] ?? slug;
}

/** Slug -> actual file, trying unique prefix/suffix matches like Android. */
export function resolveCrest(team: string): string | null {
  const slug = crestSlug(team);
  if (!slug) return null;
  if (CREST_FILES.has(slug)) return slug;

  let prefix: string | null = null;
  let prefixCount = 0;
  let suffix: string | null = null;
  let suffixCount = 0;
  for (const name of CREST_FILES) {
    if (name.startsWith(`${slug}-`)) {
      prefix = name;
      prefixCount++;
    } else if (name.endsWith(`-${slug}`)) {
      suffix = name;
      suffixCount++;
    }
  }
  if (prefixCount === 1) return prefix;
  if (suffixCount === 1) return suffix;
  return null;
}

export function crestUrl(team: string): string | null {
  const slug = resolveCrest(team);
  return slug ? `/crests/${slug}.png` : null;
}

/** Two-letter badge used when the pack has no crest for a team. */
export function initials(team: string): string {
  const cleaned = team
    .replace(/[^\p{L}\p{N} ]/gu, " ")
    .split(/\s+/)
    .filter((word) => word && !/^(fc|cf|sc|ac|as|club|de|del|the)$/i.test(word));
  const words = cleaned.length ? cleaned : [team];
  if (words.length === 1) return words[0].slice(0, 2).toUpperCase();
  return (words[0][0] + words[1][0]).toUpperCase();
}

/** Stable hue for the procedural fallback badge. */
export function teamHue(team: string): number {
  let hash = 0;
  for (let i = 0; i < team.length; i++) hash = (Math.imul(31, hash) + team.charCodeAt(i)) | 0;
  return Math.abs(hash) % 360;
}
