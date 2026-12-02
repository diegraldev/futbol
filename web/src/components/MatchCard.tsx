"use client";

import { channelSummary } from "@/lib/format";
import { classifyMatch } from "@/lib/time";
import type { Match } from "@/lib/types";
import { Crest } from "./Crest";
import { LeagueMark } from "./LeagueMark";
import { PlayIcon, StarIcon } from "./icons";

interface MatchCardProps {
  match: Match;
  now: number;
  favorite: boolean;
  localTime: boolean;
  onPlay: (match: Match) => void;
  onToggleFavorite: (id: string) => void;
  onUnavailable: (match: Match) => void;
}

function timeLabel(match: Match, localTime: boolean): string {
  if (!match.kickoff) return match.timeEcu || "--:--";
  if (!localTime) return match.timeEcu || "--:--";
  try {
    return new Intl.DateTimeFormat(undefined, { hour: "2-digit", minute: "2-digit", hourCycle: "h23" }).format(
      new Date(match.kickoff),
    );
  } catch {
    return match.timeEcu;
  }
}

export function MatchCard({ match, now, favorite, localTime, onPlay, onToggleFavorite, onUnavailable }: MatchCardProps) {
  const info = classifyMatch(match, now);
  const playable = match.sources > 0;
  const channels = channelSummary(match.links);
  const live = info.state === "live";

  const status = live ? (
    <span className="pill pill-live">
      <span className="live-dot" />
      {info.minute > 90 ? "90+'" : info.minute > 0 ? `${info.minute}'` : "EN VIVO"}
    </span>
  ) : info.state === "finished" ? (
    <span className="pill pill-final">FINAL</span>
  ) : (
    <span className="pill pill-time" title={localTime ? "Tu hora local" : "Hora de Ecuador (UTC-5)"}>
      {timeLabel(match, localTime)} {localTime ? "LOCAL" : "ECU"}
    </span>
  );

  return (
    <article className="card min-h-[178px] animate-rise" data-live={live} data-playable={playable}>
      <button
        type="button"
        aria-label={`${playable ? "Ver" : "Sin fuentes:"} ${match.home} vs ${match.away}, ${match.league}`}
        className="absolute inset-0 z-0 rounded-2xl focus-visible:outline focus-visible:outline-2 focus-visible:outline-cyan-300/70"
        onClick={() => (playable ? onPlay(match) : onUnavailable(match))}
      />

      <div className="pointer-events-none relative z-10 flex flex-col gap-3">
        <header className="flex items-center gap-2">
          <LeagueMark league={match.league} size={19} className="shrink-0 brightness-125" />
          <span className="min-w-0 flex-1 truncate text-[10.5px] font-bold uppercase tracking-[0.09em] text-slate-400">
            {match.league || "Fútbol"}
          </span>
          <span className="mr-6 flex shrink-0">{status}</span>
        </header>

        <div className="flex items-center gap-1.5">
          <div className="flex min-w-0 flex-1 flex-col items-center gap-1.5">
            <Crest team={match.home} size={50} />
            <span className="line-clamp-2 w-full text-center text-[13px] font-semibold leading-tight text-slate-100">
              {match.home}
            </span>
          </div>
          <span className="font-display shrink-0 px-0.5 text-[11px] font-semibold tracking-[0.16em] text-slate-600">
            VS
          </span>
          <div className="flex min-w-0 flex-1 flex-col items-center gap-1.5">
            <Crest team={match.away} size={50} />
            <span className="line-clamp-2 w-full text-center text-[13px] font-semibold leading-tight text-slate-100">
              {match.away}
            </span>
          </div>
        </div>

        <div className="mt-auto flex items-center justify-between gap-2 border-t border-white/[0.07] pt-2.5">
          <span className={`min-w-0 truncate text-[11px] ${playable ? "text-slate-400" : "text-slate-500"}`}>
            {playable ? (
              <>
                <span className="mr-1 inline-block h-1.5 w-1.5 rounded-full bg-emerald-400 align-middle" />
                {channels || `${match.sources} ${match.sources === 1 ? "fuente" : "fuentes"}`}
              </>
            ) : (
              <>
                <span className="mr-1 inline-block h-1.5 w-1.5 rounded-full bg-slate-600 align-middle" />
                Sin fuentes
              </>
            )}
          </span>
          {playable ? (
            <span className="flex shrink-0 items-center gap-1 text-[11px] font-bold tracking-wide text-cyan-300">
              VER
              <PlayIcon width={11} height={11} />
            </span>
          ) : (
            <span className="shrink-0 text-[10.5px] text-slate-600">al iniciar</span>
          )}
        </div>
      </div>

      <button
        type="button"
        aria-label={favorite ? "Quitar de favoritos" : "Añadir a favoritos"}
        aria-pressed={favorite}
        className={`absolute right-2.5 top-2 z-20 rounded-md p-1 transition-colors ${
          favorite ? "text-amber-300" : "text-slate-600 hover:text-amber-300"
        }`}
        onClick={(event) => {
          event.stopPropagation();
          onToggleFavorite(match.id);
        }}
      >
        <StarIcon width={13} height={13} filled={favorite} />
      </button>
    </article>
  );
}

export function MatchCardSkeleton() {
  return (
    <div className="card min-h-[178px] cursor-default">
      <div className="flex items-center gap-2">
        <div className="skeleton h-4 w-4 rounded-full" />
        <div className="skeleton h-3 w-2/5 rounded" />
        <div className="skeleton ml-auto h-4 w-12 rounded-full" />
      </div>
      <div className="flex items-center justify-between gap-4 py-2">
        <div className="flex flex-1 flex-col items-center gap-2">
          <div className="skeleton h-11 w-11 rounded-full" />
          <div className="skeleton h-3 w-3/4 rounded" />
        </div>
        <div className="skeleton h-2 w-4 rounded" />
        <div className="flex flex-1 flex-col items-center gap-2">
          <div className="skeleton h-11 w-11 rounded-full" />
          <div className="skeleton h-3 w-3/4 rounded" />
        </div>
      </div>
      <div className="skeleton mt-auto h-2.5 w-2/5 rounded" />
    </div>
  );
}
