import type { Match } from "./types";

/**
 * Ecuador time helpers. The whole app speaks `America/Guayaquil` (UTC-5, no
 * DST), exactly like the Android client: feeds publish UTC or their own local
 * time and everything is normalised to Ecuador before it reaches the UI.
 */

export const ECU_TZ = "America/Guayaquil";
const ECU_OFFSET_MS = -5 * 60 * 60 * 1000;
const DAY_MS = 24 * 60 * 60 * 1000;
const EARLY_MS = 5 * 60 * 1000;
const DURATION_MS = 115 * 60 * 1000;

const timeFmt = new Intl.DateTimeFormat("es-EC", {
  timeZone: ECU_TZ,
  hour: "2-digit",
  minute: "2-digit",
  hourCycle: "h23",
});
const dateFmt = new Intl.DateTimeFormat("en-CA", {
  timeZone: ECU_TZ,
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
});
const weekdayFmt = new Intl.DateTimeFormat("es-EC", {
  timeZone: ECU_TZ,
  weekday: "short",
});
const dateLongFmt = new Intl.DateTimeFormat("es-EC", {
  timeZone: ECU_TZ,
  day: "numeric",
  month: "short",
});

/** Instagram-style day number for a UTC instant in Ecuador (UTC-5). */
function ecuDayNumber(ms: number): number {
  return Math.floor((ms + ECU_OFFSET_MS) / DAY_MS);
}

/** ISO-8601 text -> epoch ms. Returns -1 when unparseable. */
export function parseIso(value: string | null | undefined): number {
  if (!value) return -1;
  const clean = value.trim().replace(/\.\d{1,6}/, "");
  if (!clean) return -1;
  const direct = Date.parse(clean);
  if (!Number.isNaN(direct)) return direct;
  // Some feeds publish a wall clock with no zone ("2026-12-01 15:00").
  const wall = Date.parse(clean.replace(" ", "T") + "Z");
  return Number.isNaN(wall) ? -1 : wall;
}

/** Date (yyyy-mm-dd) + wall time in Ecuador -> epoch ms. */
export function parseEcuDateTime(date: string, hour: string): number {
  const f = (date ?? "").trim();
  let h = (hour ?? "").trim();
  if (!f || !h) return -1;
  if (/^\d{1,2}:\d{2}$/.test(h)) h = `${h.padStart(5, "0")}:00`;
  const m = /^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})(?::(\d{2}))?$/.exec(`${f} ${h}`);
  if (!m) return -1;
  const [, y, mo, d, hh, mm, ss] = m;
  return Date.UTC(+y, +mo - 1, +d, +hh, +mm, +(ss ?? 0)) - ECU_OFFSET_MS;
}

export function isoUtc(ms: number): string {
  return ms < 0 ? "" : new Date(ms).toISOString().replace(/\.\d{3}Z$/, "Z");
}

/** "20:30" in Ecuador, or "--:--" for an invalid instant. */
export function horaEcu(ms: number): string {
  return ms < 0 ? "--:--" : timeFmt.format(ms);
}

/** "2026-12-02" (Ecuador calendar). */
export function fechaEcu(ms: number): string {
  if (ms < 0) return "";
  const parts = dateFmt.formatToParts(ms);
  const get = (type: string) => parts.find((p) => p.type === type)?.value ?? "";
  return `${get("year")}-${get("month")}-${get("day")}`;
}

/** Day offset in Ecuador between an ISO instant and now: -1, 0, 1 or 99. */
export function dayOffsetEcu(iso: string, now = Date.now()): number {
  const start = parseIso(iso);
  if (start < 0) return 99;
  const diff = ecuDayNumber(now) - ecuDayNumber(start);
  if (diff === 1) return -1;
  if (diff === 0) return 0;
  if (diff === -1) return 1;
  return 99;
}

/** "20:48:12" in Ecuador (status bar). */
export function clockEcu(now = Date.now()): string {
  return new Intl.DateTimeFormat("es-EC", {
    timeZone: ECU_TZ,
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).format(now);
}

/** Short weekday label ("mié") for a kickoff. */
export function weekdayEcu(ms: number): string {
  return ms < 0 ? "" : weekdayFmt.format(ms).replace(".", "");
}

/** "2 dic" label for a kickoff. */
export function dateShortEcu(ms: number): string {
  return ms < 0 ? "" : dateLongFmt.format(ms).replace(".", "");
}

export interface Classification {
  state: "live" | "upcoming" | "finished";
  startMs: number;
  /** Minutes since kickoff, for the LIVE badge. */
  minute: number;
  /** "Empieza en 2 h 15 min" for upcoming matches. */
  countdown: string | null;
}

export function classify(
  kickoff: string,
  expiresAt = 0,
  finished = false,
  now = Date.now(),
): Classification {
  const start = parseIso(kickoff);
  if (start < 0) return { state: "upcoming", startMs: -1, minute: 0, countdown: null };
  if (finished) return { state: "finished", startMs: start, minute: 0, countdown: null };

  let end = start + DURATION_MS;
  if (expiresAt > 0) {
    if (now >= expiresAt) return { state: "finished", startMs: start, minute: 0, countdown: null };
    if (expiresAt < start) return { state: "finished", startMs: start, minute: 0, countdown: null };
    end = Math.min(end, expiresAt);
  }
  if (now >= start - EARLY_MS && now <= end) {
    // Elapsed time includes the 15-minute half-time; show the match clock
    // (45' during the break, 90+' deep into stoppage time).
    const elapsed = Math.max(0, Math.floor((now - start) / 60000));
    const minute = elapsed <= 45 ? elapsed : elapsed <= 60 ? 45 : Math.min(100, elapsed - 15);
    return {
      state: "live",
      startMs: start,
      minute,
      countdown: null,
    };
  }
  if (now > end) return { state: "finished", startMs: start, minute: 0, countdown: null };

  const mins = Math.floor((start - now) / 60000);
  const h = Math.floor(mins / 60);
  const countdown =
    h >= 24
      ? `Empieza en ${Math.floor(h / 24)} d ${h % 24} h`
      : h > 0
        ? `Empieza en ${h} h ${mins % 60} min`
        : `Empieza en ${Math.max(1, mins)} min`;
  return { state: "upcoming", startMs: start, minute: 0, countdown };
}

export function classifyMatch(match: Match, now = Date.now()): Classification {
  return classify(match.kickoff, match.expiresAt, match.finished, now);
}

/** Human "hace 12 s" for the freshness line. */
export function sinceLabel(ms: number): string {
  const secs = Math.max(0, Math.round((Date.now() - ms) / 1000));
  if (secs < 15) return "ahora";
  if (secs < 60) return `hace ${secs} s`;
  const mins = Math.floor(secs / 60);
  if (mins < 60) return `hace ${mins} min`;
  return `hace ${Math.floor(mins / 60)} h`;
}
