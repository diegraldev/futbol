import { NextResponse } from "next/server";
import { getAgenda } from "@/lib/agenda";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";
export const maxDuration = 60;

/** Agenda for yesterday/today/tomorrow, merged from all live sources. */
export async function GET() {
  try {
    const data = await getAgenda();
    if (!data.matches.length) {
      return NextResponse.json(
        { ...data, error: "Las fuentes no respondieron. Intenta de nuevo en unos segundos." },
        { status: 503, headers: { "cache-control": "no-store" } },
      );
    }
    return NextResponse.json(data, {
      headers: {
        // Edge cache: one agenda refresh can serve many viewers.
        "cache-control": "public, s-maxage=45, stale-while-revalidate=240",
      },
    });
  } catch (error) {
    return NextResponse.json(
      { error: error instanceof Error ? error.message : "Error inesperado" },
      { status: 500, headers: { "cache-control": "no-store" } },
    );
  }
}
