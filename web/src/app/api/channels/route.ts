import { NextResponse } from "next/server";
import { CHANNELS } from "@/lib/stream/channels";

export const runtime = "nodejs";
export const revalidate = 3600;

/** Curated 24/7 channel catalog. */
export async function GET() {
  return NextResponse.json(
    { channels: CHANNELS },
    { headers: { "cache-control": "public, s-maxage=3600, stale-while-revalidate=86400" } },
  );
}
