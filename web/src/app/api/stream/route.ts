import { NextRequest, NextResponse } from "next/server";
import { isKnownProviderHost, isPublicHttpUrl } from "@/lib/http";
import { resolveChannel } from "@/lib/stream/channels";
import { resolveProviderAll, toStreamSources, type ResolvedSource } from "@/lib/stream/resolver";
import type { StreamResponse } from "@/lib/types";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";
export const maxDuration = 60;

/** Resolutions are short-lived: tokens inside provider manifests expire. */
const TTL_MS = 12_000;
const cache = new Map<string, { at: number; data: StreamResponse }>();

const NO_STORE = { "cache-control": "no-store" } as const;

function bestQuality(sources: ResolvedSource[]): number {
  return sources.reduce((best, source) => Math.max(best, source.quality), 0);
}

/** Dedupe manifests while keeping the best quality seen for each URL. */
function dedupe(sources: ResolvedSource[]): ResolvedSource[] {
  const unique = new Map<string, ResolvedSource>();
  for (const source of sources) {
    const previous = unique.get(source.url);
    if (!previous || source.quality > previous.quality) unique.set(source.url, source);
  }
  return [...unique.values()].sort((a, b) => b.quality - a.quality);
}

async function resolveEntries(entries: string[]): Promise<StreamResponse> {
  const started = Date.now();
  const looked: string[] = [];
  let results: ResolvedSource[] = [];

  // One agenda link is usually enough; each extra link is another chance when
  // the first provider is down. Max 3 keeps the function inside its budget.
  for (const entry of entries.slice(0, 3)) {
    if (Date.now() - started > 35_000) break;
    looked.push(entry);
    results = dedupe([...results, ...(await resolveProviderAll(entry))]);
    if (bestQuality(results) >= 2 && results.length >= 1) break;
  }

  const response: StreamResponse = { sources: toStreamSources(dedupe(results).slice(0, 6)), looked };
  if (!response.sources.length) response.error = "No se encontró una señal reproducible.";
  return response;
}

function parseEntries(value: unknown): string[] {
  if (!Array.isArray(value)) return [];
  return value
    .filter((entry): entry is string => typeof entry === "string")
    .map((entry) => entry.trim())
    .filter((entry) => {
      const url = entry.split("|")[0];
      return Boolean(url) && isPublicHttpUrl(url) && isKnownProviderHost(url);
    })
    .slice(0, 6);
}

/** GET /api/stream?src=<provider url>   or   ?channel=slug&provider=url */
export async function GET(request: NextRequest) {
  const params = request.nextUrl.searchParams;
  const src = params.get("src");
  const channelSlug = params.get("channel");
  const provider = params.get("provider") ?? "";

  if (channelSlug) {
    const key = `ch:${channelSlug}:${provider}`;
    const hit = cache.get(key);
    if (hit && Date.now() - hit.at < TTL_MS) return NextResponse.json(hit.data, { headers: NO_STORE });
    try {
      const sources = await resolveChannel(channelSlug, provider);
      const data: StreamResponse = { sources: toStreamSources(sources.slice(0, 6)), looked: [provider || channelSlug] };
      if (!data.sources.length) data.error = "El canal no respondió en este momento.";
      cache.set(key, { at: Date.now(), data });
      return NextResponse.json(data, { headers: NO_STORE });
    } catch (error) {
      return NextResponse.json(
        { sources: [], looked: [], error: error instanceof Error ? error.message : "Error inesperado" },
        { status: 502, headers: NO_STORE },
      );
    }
  }

  if (!src || !isPublicHttpUrl(src.split("|")[0]) || !isKnownProviderHost(src)) {
    return NextResponse.json({ sources: [], looked: [], error: "Parámetro src inválido" }, { status: 400 });
  }
  const data = await resolveEntries([src]);
  return NextResponse.json(data, { headers: NO_STORE });
}

/** POST /api/stream {entries: ["url|label", …]} — tries the links in order. */
export async function POST(request: NextRequest) {
  let body: unknown;
  try {
    body = await request.json();
  } catch {
    return NextResponse.json({ sources: [], looked: [], error: "JSON inválido" }, { status: 400 });
  }

  const payload = body as { entries?: unknown; channel?: { slug?: unknown; provider?: unknown } };
  if (payload.channel && typeof payload.channel.slug === "string") {
    const slug = payload.channel.slug;
    const provider = typeof payload.channel.provider === "string" ? payload.channel.provider : "";
    if (provider && (!isPublicHttpUrl(provider) || !isKnownProviderHost(provider))) {
      return NextResponse.json({ sources: [], looked: [], error: "Proveedor inválido" }, { status: 400 });
    }
    const key = `ch:${slug}:${provider}`;
    const hit = cache.get(key);
    if (hit && Date.now() - hit.at < TTL_MS) return NextResponse.json(hit.data, { headers: NO_STORE });
    try {
      const sources = await resolveChannel(slug, provider);
      const data: StreamResponse = { sources: toStreamSources(sources.slice(0, 6)), looked: [provider || slug] };
      if (!data.sources.length) data.error = "El canal no respondió en este momento.";
      cache.set(key, { at: Date.now(), data });
      return NextResponse.json(data, { headers: NO_STORE });
    } catch (error) {
      return NextResponse.json(
        { sources: [], looked: [], error: error instanceof Error ? error.message : "Error inesperado" },
        { status: 502, headers: NO_STORE },
      );
    }
  }

  const entries = parseEntries(payload.entries);
  if (!entries.length) {
    return NextResponse.json({ sources: [], looked: [], error: "No hay fuentes para resolver" }, { status: 400 });
  }
  const key = entries.join("|");
  const hit = cache.get(key);
  if (hit && Date.now() - hit.at < TTL_MS) return NextResponse.json(hit.data, { headers: NO_STORE });

  try {
    const data = await resolveEntries(entries);
    cache.set(key, { at: Date.now(), data });
    if (cache.size > 300) {
      // Cheap eviction: drop the oldest half when the map grows.
      const keys = [...cache.keys()].slice(0, 150);
      for (const old of keys) cache.delete(old);
    }
    return NextResponse.json(data, { headers: NO_STORE });
  } catch (error) {
    return NextResponse.json(
      { sources: [], looked: entries, error: error instanceof Error ? error.message : "Error inesperado" },
      { status: 502, headers: NO_STORE },
    );
  }
}
