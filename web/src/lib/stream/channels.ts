/** Curated 24/7 channels (verified against the live mirrors in the Android app). */

import { isManifest } from "../http";
import type { Channel } from "../types";
import { probeProvider, probeQuality, type ResolvedSource } from "./resolver";

const STREAMTP = "https://streamtp99a.sbs/global1.php?stream=";
const TVF90 = "https://tvf90.com/1.php?stream=";
const LA18 = "https://la18hd.su/vivo/canales.php?stream=";

function initials(name: string): string {
  const skip = new Set(["de", "del", "la", "el", "los", "las", "y", "tv"]);
  const words = name
    .replace(/[^\p{L}\p{N} ]/gu, " ")
    .split(/\s+/)
    .filter((w) => w && !skip.has(w.toLowerCase()));
  if (!words.length) return name.slice(0, 2).toUpperCase();
  if (words.length === 1) return words[0].slice(0, 2).toUpperCase();
  return (words[0][0] + words[1][0]).toUpperCase();
}

function channel(slug: string, name: string, category: string, providerUrl: string): Channel {
  return { slug, name, category, providerUrl, initials: initials(name) };
}

export const CHANNELS: Channel[] = [
  channel("espn", "ESPN", "ESPN", `${TVF90}espn_usa`),
  channel("espn2", "ESPN 2", "ESPN", `${STREAMTP}espn2`),
  channel("espn3", "ESPN 3", "ESPN", `${STREAMTP}espn3`),
  channel("espn4", "ESPN 4", "ESPN", `${TVF90}espn4mx`),
  channel("tntar", "TNT Sports AR", "Argentina", `${STREAMTP}tntar`),
  channel("tyc", "TyC Sports", "Argentina", `${STREAMTP}tyc`),
  channel("dsports", "DSports", "Latinoamérica", `${STREAMTP}dsports`),
  channel("dsportsplus", "DSports+", "Latinoamérica", `${STREAMTP}dsportsplus`),
  channel("winplus", "Win Sports+", "Colombia", `${STREAMTP}winplus`),
  channel("fox1ar", "Fox Sports 1", "Argentina", `${STREAMTP}fox1ar`),
  channel("fox2ar", "Fox Sports 2", "Argentina", `${TVF90}foxsports2_usa`),
  channel("dazn1", "DAZN 1", "Internacional", `${TVF90}dazn1`),
  channel("movistar", "Movistar LaLiga", "España", `${TVF90}movistar`),
  channel("tntsports", "TNT Sports Chile", "Chile", `${STREAMTP}tntsports`),
  channel("liga1max", "Liga 1 Max", "Perú", `${STREAMTP}liga1max`),
];

const ALIASES_TVF90: Record<string, string> = {
  espn: "espn_usa",
  espn2: "espn2_usa",
  espn3: "espn3mx",
  espn4: "espn4mx",
  m_laliga: "movistar",
  "movistar-laliga": "movistar",
  fox2ar: "foxsports2_usa",
};

const ALIASES_LA18: Record<string, string> = {
  espn: "espn_usa",
  espn4: "espn4mx",
};

/** Resolve a 24/7 channel: explicit provider, then the shared mirrors. */
export async function resolveChannel(slug: string, providerUrl: string): Promise<ResolvedSource[]> {
  const explicit = providerUrl.trim();
  const label = CHANNELS.find((channel) => channel.slug === slug)?.name ?? (slug || "Canal");
  if (explicit && isManifest(explicit)) {
    const quality = await probeQuality(explicit, "https://futbol-libre.app/");
    return [{ url: explicit, referer: "https://futbol-libre.app/", label, quality }];
  }

  const candidates: string[] = [];
  if (explicit) candidates.push(explicit);
  if (slug) candidates.push(`${STREAMTP}${slug}`);
  if (slug) candidates.push(`${TVF90}${ALIASES_TVF90[slug] ?? slug}`);
  if (slug) candidates.push(`${LA18}${ALIASES_LA18[slug] ?? slug}`);

  const results: ResolvedSource[] = [];
  for (const candidate of candidates) {
    const found = await probeProvider(candidate, label);
    results.push(...found);
    if (found.some((source) => source.quality >= 2)) break;
  }
  const unique = new Map<string, ResolvedSource>();
  for (const source of results) {
    const previous = unique.get(source.url);
    if (!previous || source.quality > previous.quality) unique.set(source.url, source);
  }
  return [...unique.values()].sort((a, b) => b.quality - a.quality);
}
