"use client";

import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import type { AgendaResponse, Channel, LeagueCategory, Match } from "@/lib/types";
import { classifyMatch, clockEcu, dayOffsetEcu, sinceLabel } from "@/lib/time";
import { flat } from "@/lib/normalize";
import { MatchCard, MatchCardSkeleton } from "./MatchCard";
import { ChannelCard } from "./ChannelCard";
import { Player, type PlayTarget } from "./Player";
import { LeagueMark } from "./LeagueMark";
import {
  AlertIcon,
  BallIcon,
  ClockIcon,
  GlobeIcon,
  LoaderIcon,
  RadioIcon,
  RefreshIcon,
  SearchIcon,
  StarIcon,
  TvIcon,
  XIcon,
  FilterIcon,
} from "./icons";

type Tab = "live" | "today" | "tomorrow" | "yesterday" | "channels";
type LeagueFilter = LeagueCategory | "ALL";

const FAVORITES_KEY = "mft.favorites.v1";
const LOCAL_TIME_KEY = "mft.localtime.v1";

const LEAGUES: { value: LeagueFilter; label: string; mark?: string }[] = [
  { value: "ALL", label: "Todas" },
  { value: "CHAMPIONS", label: "Champions", mark: "Champions League" },
  { value: "PREMIER", label: "Premier", mark: "Premier League" },
  { value: "LALIGA", label: "LaLiga", mark: "LaLiga" },
  { value: "SERIEA", label: "Serie A", mark: "Serie A" },
  { value: "BUNDESLIGA", label: "Bundesliga", mark: "Bundesliga" },
  { value: "LIGUE1", label: "Ligue 1", mark: "Ligue 1" },
  { value: "SUDAMERICA", label: "Sudamérica", mark: "Copa Libertadores" },
  { value: "OTROS", label: "Otros" },
];

const HEALTH_LABEL: Record<string, string> = { diario: "Diario", streamx: "Streamx", espn: "ESPN" };

function matchToTarget(match: Match): PlayTarget {
  return {
    id: match.id,
    kind: "match",
    title: `${match.home} vs ${match.away}`,
    subtitle: match.league || "Fútbol",
    time: match.timeEcu ? `${match.timeEcu} ECU` : undefined,
    entries: match.links.length ? match.links : match.url ? [match.url] : [],
  };
}

function channelToTarget(channel: Channel): PlayTarget {
  return {
    id: `channel-${channel.slug}`,
    kind: "channel",
    title: channel.name,
    subtitle: `${channel.category} · Canal 24/7`,
    entries: [],
    channel: { slug: channel.slug, providerUrl: channel.providerUrl },
  };
}

function readFavorites(): string[] {
  try {
    const raw = localStorage.getItem(FAVORITES_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.filter((id) => typeof id === "string") : [];
  } catch {
    return [];
  }
}

export function Home() {
  const [agenda, setAgenda] = useState<AgendaResponse | null>(null);
  const [channels, setChannels] = useState<Channel[]>([]);
  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [lastFetch, setLastFetch] = useState(0);
  const [now, setNow] = useState(() => Date.now());

  const [tab, setTab] = useState<Tab>("today");
  const [league, setLeague] = useState<LeagueFilter>("ALL");
  const [query, setQuery] = useState("");
  const [onlyFavorites, setOnlyFavorites] = useState(false);
  const [hideUnplayable, setHideUnplayable] = useState(false);
  const [localTime, setLocalTime] = useState(false);
  const [favorites, setFavorites] = useState<string[]>([]);
  const [target, setTarget] = useState<PlayTarget | null>(null);
  const [toast, setToast] = useState<string | null>(null);

  const initialized = useRef(false);
  const deepLinkDone = useRef(false);
  const toastTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  /* --------------------------------------------------------------- data */

  const load = useCallback(async () => {
    setRefreshing(true);
    try {
      const response = await fetch("/api/agenda", { cache: "no-store" });
      const data = (await response.json()) as AgendaResponse & { error?: string };
      if (!response.ok) throw new Error(data.error ?? `HTTP ${response.status}`);
      setAgenda(data);
      setLastFetch(Date.now());
      setError(null);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "No se pudo cargar la agenda.");
    } finally {
      setLoading(false);
      setRefreshing(false);
    }
  }, []);

  useEffect(() => {
    setFavorites(readFavorites());
    setLocalTime(localStorage.getItem(LOCAL_TIME_KEY) === "1");
  }, []);

  useEffect(() => {
    void load();
    fetch("/api/channels")
      .then((response) => response.json())
      .then((data: { channels?: Channel[] }) => setChannels(data.channels ?? []))
      .catch(() => {});
  }, [load]);

  useEffect(() => {
    const id = window.setInterval(() => setNow(Date.now()), 15_000);
    const tick = () => setNow(Date.now());
    const onVisibility = () => {
      if (document.visibilityState === "visible") {
        tick();
        void load();
      }
    };
    document.addEventListener("visibilitychange", onVisibility);
    const refresh = window.setInterval(() => {
      if (document.visibilityState === "visible") void load();
    }, 150_000);
    return () => {
      window.clearInterval(id);
      window.clearInterval(refresh);
      document.removeEventListener("visibilitychange", onVisibility);
    };
  }, [load]);

  const showToast = useCallback((message: string) => {
    setToast(message);
    if (toastTimer.current) clearTimeout(toastTimer.current);
    toastTimer.current = setTimeout(() => setToast(null), 5200);
  }, []);

  /* ------------------------------------------------------------- derived */

  const matches = agenda?.matches ?? [];

  const liveCount = useMemo(
    () => matches.filter((match) => match.sources > 0 && classifyMatch(match, now).state === "live").length,
    [matches, now],
  );

  const tabCounts = useMemo(() => {
    const counts = { live: liveCount, today: 0, tomorrow: 0, yesterday: 0 };
    for (const match of matches) {
      const offset = dayOffsetEcu(match.kickoff, now);
      if (offset === 0 || offset === 99) counts.today++;
      else if (offset === 1) counts.tomorrow++;
      else if (offset === -1) counts.yesterday++;
    }
    return counts;
  }, [matches, now, liveCount]);

  const filtered = useMemo(() => {
    const needle = flat(query);
    const list = matches.filter((match) => {
      if (tab === "channels") return false;
      if (league !== "ALL" && match.category !== league) return false;
      if (onlyFavorites && !favorites.includes(match.id)) return false;
      if (hideUnplayable && match.sources <= 0) return false;
      if (needle) {
        const haystack = flat(`${match.home} ${match.away} ${match.league}`);
        if (!haystack.includes(needle)) return false;
      }

      const info = classifyMatch(match, now);
      if (tab === "live") return info.state === "live" && match.sources > 0;

      const offset = dayOffsetEcu(match.kickoff, now);
      if (offset === 99) {
        if (tab !== "today") return false;
      } else if (tab === "today" && offset !== 0) return false;
      else if (tab === "tomorrow" && offset !== 1) return false;
      else if (tab === "yesterday" && offset !== -1) return false;

      // Calendar-only matches are announced while they have not started; a
      // finished/live match without a stream adds nothing.
      if (tab !== "yesterday" && match.sources <= 0 && info.state !== "upcoming") return false;
      return true;
    });
    return list;
  }, [matches, tab, league, onlyFavorites, favorites, hideUnplayable, query, now]);

  const groups = useMemo(() => {
    if (tab === "live") return [{ key: "live", label: "En directo", matches: filtered }];
    const live: Match[] = [];
    const upcoming: Match[] = [];
    const finished: Match[] = [];
    for (const match of filtered) {
      const state = classifyMatch(match, now).state;
      if (state === "live") live.push(match);
      else if (state === "upcoming") upcoming.push(match);
      else finished.push(match);
    }
    const out: { key: string; label: string; matches: Match[] }[] = [];
    if (live.length) out.push({ key: "live", label: "En directo", matches: live });
    if (upcoming.length) out.push({ key: "upcoming", label: "Próximos", matches: upcoming });
    if (finished.length) out.push({ key: "finished", label: tab === "yesterday" ? "Resultados" : "Finalizados", matches: finished });
    return out;
  }, [filtered, now, tab]);

  const emptyMessage = useMemo(() => {
    if (tab === "live") return "No hay partidos en vivo ahora mismo. Prueba con «Hoy» o mira los canales 24/7.";
    if (tab === "tomorrow") return "No hay partidos para mañana con este filtro.";
    if (tab === "yesterday") return "No hubo partidos ayer con este filtro.";
    if (query) return `Sin resultados para «${query}».`;
    if (onlyFavorites) return "Todavía no marcaste partidos como favoritos.";
    if (league !== "ALL") return "No hay partidos de esta competición en esta vista.";
    return "No hay partidos para hoy con este filtro.";
  }, [tab, query, onlyFavorites, league]);

  /* ------------------------------------------------------- deep link/open */

  useEffect(() => {
    if (initialized.current || !agenda) return;
    initialized.current = true;
    if (agenda.matches.some((match) => match.sources > 0 && classifyMatch(match, now).state === "live")) {
      setTab("live");
    }
  }, [agenda, now]);

  useEffect(() => {
    if (!agenda || deepLinkDone.current) return;
    deepLinkDone.current = true;
    const id = new URLSearchParams(window.location.search).get("m");
    if (!id) return;
    const match = agenda.matches.find((item) => item.id === id);
    if (match && match.sources > 0) setTarget(matchToTarget(match));
  }, [agenda]);

  const openMatch = useCallback((match: Match) => {
    setTarget(matchToTarget(match));
    const url = new URL(window.location.href);
    url.searchParams.set("m", match.id);
    window.history.replaceState(null, "", url);
  }, []);

  const openChannel = useCallback((channel: Channel) => {
    setTarget(channelToTarget(channel));
  }, []);

  const closePlayer = useCallback(() => {
    setTarget(null);
    const url = new URL(window.location.href);
    url.searchParams.delete("m");
    window.history.replaceState(null, "", url);
  }, []);

  const toggleFavorite = useCallback((id: string) => {
    setFavorites((current) => {
      const next = current.includes(id) ? current.filter((item) => item !== id) : [...current, id];
      try {
        localStorage.setItem(FAVORITES_KEY, JSON.stringify(next));
      } catch {
        // Storage full/blocked: state still works for this session.
      }
      return next;
    });
  }, []);

  const toggleLocalTime = useCallback(() => {
    setLocalTime((current) => {
      const next = !current;
      try {
        localStorage.setItem(LOCAL_TIME_KEY, next ? "1" : "0");
      } catch {
        // ignore
      }
      return next;
    });
  }, []);

  const onUnavailable = useCallback(
    (match: Match) => {
      if (classifyMatch(match, now).state === "upcoming") {
        showToast("Fuentes al iniciar · los espejos publican el enlace 15-30 min antes. Refresca en unos minutos.");
      } else {
        showToast("Este partido no tiene una fuente publicada.");
      }
    },
    [now, showToast],
  );

  /* ---------------------------------------------------------------- render */

  return (
    <div className="min-h-dvh">
      <header className="relative z-40 border-b border-white/[0.06] bg-[#070b14]/85 backdrop-blur-xl md:sticky md:top-0">
        <div className="mx-auto flex max-w-[1460px] flex-col gap-2.5 px-3 py-2.5 sm:gap-3 sm:px-6 sm:py-3">
          <div className="flex items-center gap-2 sm:gap-3">
            <a href="/" className="flex shrink-0 items-center gap-2.5 sm:gap-3" aria-label="Mi Fútbol TV, inicio">
              <span className="relative flex h-10 w-10 items-center justify-center rounded-2xl border border-cyan-300/25 bg-gradient-to-br from-cyan-400/25 via-cyan-500/10 to-emerald-400/10 text-cyan-200 shadow-[0_0_30px_-12px_rgba(0,229,255,0.7)] sm:h-11 sm:w-11">
                <BallIcon width={26} height={26} />
                <span className="absolute -right-0.5 -top-0.5 h-2.5 w-2.5 rounded-full border border-[#070b14] bg-rose-500" />
              </span>
              <span className="leading-none">
                <span className="font-display block whitespace-nowrap text-xl font-bold uppercase tracking-[0.06em] text-white sm:text-[22px] sm:tracking-[0.08em]">
                  Mi Fútbol<span className="text-cyan-300"> TV</span>
                </span>
                <span className="mt-1 hidden text-[9.5px] font-semibold uppercase tracking-[0.28em] text-slate-500 sm:block">
                  Fútbol en vivo · Ecuador
                </span>
              </span>
            </a>

            <div className="ml-auto flex items-center gap-1.5 sm:gap-2">
              <div className="hidden items-center gap-2 rounded-xl border border-white/10 bg-white/[0.03] px-3 py-2 md:flex">
                <SearchIcon width={15} height={15} className="text-slate-500" />
                <input
                  value={query}
                  onChange={(event) => setQuery(event.target.value)}
                  placeholder="Equipo, liga…"
                  aria-label="Buscar partidos"
                  className="w-40 bg-transparent text-xs text-slate-100 placeholder:text-slate-600 focus:outline-none lg:w-52"
                />
                {query && (
                  <button type="button" onClick={() => setQuery("")} aria-label="Limpiar búsqueda" className="text-slate-500 hover:text-slate-200">
                    <XIcon width={13} height={13} />
                  </button>
                )}
              </div>

              <div className="flex flex-col items-end rounded-xl border border-white/10 bg-white/[0.03] px-2.5 py-1.5 sm:px-3">
                <span className="hidden items-center gap-1.5 text-[9px] font-bold uppercase tracking-[0.18em] text-slate-500 sm:flex">
                  <ClockIcon width={11} height={11} />
                  Hora Ecuador
                </span>
                <span className="font-display flex items-baseline gap-1 text-base font-semibold leading-none tabular-nums text-cyan-200 sm:text-lg">
                  <LiveClock />
                  <span className="text-[8.5px] font-bold tracking-[0.14em] text-slate-500 sm:hidden">ECU</span>
                </span>
              </div>

              <button
                type="button"
                onClick={() => void load()}
                disabled={refreshing}
                className="icon-btn"
                aria-label="Actualizar agenda"
                title="Actualizar agenda"
              >
                <RefreshIcon width={17} height={17} className={refreshing ? "spin" : ""} />
              </button>
            </div>
          </div>

          <div className="grid grid-cols-5 gap-1 overflow-hidden rounded-xl border border-white/[0.06] bg-[#0b1120]/70 p-1 sm:flex sm:overflow-visible">
            <TabButton
              active={tab === "live"}
              onClick={() => setTab("live")}
              label="En Vivo"
              short="Vivo"
              count={liveCount}
              icon={<RadioIcon width={14} height={14} />}
            />
            <TabButton active={tab === "today"} onClick={() => setTab("today")} label="Hoy" count={tabCounts.today} />
            <TabButton active={tab === "tomorrow"} onClick={() => setTab("tomorrow")} label="Mañana" count={tabCounts.tomorrow} />
            <TabButton active={tab === "yesterday"} onClick={() => setTab("yesterday")} label="Ayer" count={tabCounts.yesterday} />
            <TabButton
              active={tab === "channels"}
              onClick={() => setTab("channels")}
              label="Canales 24/7"
              short="TV"
              icon={<TvIcon width={14} height={14} />}
            />
          </div>

          <div className="flex items-center gap-1.5 md:hidden">
            <div className="flex min-w-0 flex-1 items-center gap-2 rounded-xl border border-white/10 bg-white/[0.03] px-2.5 py-2">
              <SearchIcon width={14} height={14} className="shrink-0 text-slate-500" />
              <input
                value={query}
                onChange={(event) => setQuery(event.target.value)}
                placeholder="Buscar equipo o liga…"
                aria-label="Buscar partidos"
                className="w-full bg-transparent text-xs text-slate-100 placeholder:text-slate-600 focus:outline-none"
              />
              {query && (
                <button type="button" onClick={() => setQuery("")} aria-label="Limpiar búsqueda" className="shrink-0 text-slate-500">
                  <XIcon width={13} height={13} />
                </button>
              )}
            </div>
            <button
              type="button"
              className="chip shrink-0"
              data-active={onlyFavorites}
              onClick={() => setOnlyFavorites((value) => !value)}
              aria-label="Solo favoritos"
              title="Solo favoritos"
            >
              <StarIcon width={13} height={13} filled={onlyFavorites} />
              {favorites.length || ""}
            </button>
            <button
              type="button"
              className="chip shrink-0"
              data-active={hideUnplayable}
              onClick={() => setHideUnplayable((value) => !value)}
              aria-label="Solo partidos con fuentes"
              title="Solo partidos con fuentes"
            >
              <FilterIcon width={13} height={13} />
            </button>
            <button type="button" className="chip shrink-0" data-active={localTime} onClick={toggleLocalTime} title="Hora de Ecuador o tu hora local">
              <GlobeIcon width={12} height={12} />
              {localTime ? "Local" : "ECU"}
            </button>
          </div>

          <div className="flex items-center gap-2">
            <div className={`fade-rail scrollbar-none flex min-w-0 flex-1 items-center gap-2 overflow-x-auto ${tab === "channels" ? "pointer-events-none opacity-30" : ""}`}>
              {LEAGUES.map((item) => (
                <button
                  key={item.value}
                  type="button"
                  className="chip"
                  data-active={league === item.value}
                  onClick={() => setLeague(item.value)}
                >
                  {item.mark ? (
                    <LeagueMark league={item.mark} size={16} />
                  ) : item.value === "ALL" ? (
                    <BallIcon width={14} height={14} className="text-cyan-300" />
                  ) : null}
                  {item.label}
                </button>
              ))}
            </div>
            <div className="hidden items-center gap-2 lg:flex">
              <button
                type="button"
                className="chip"
                data-active={onlyFavorites}
                onClick={() => setOnlyFavorites((value) => !value)}
              >
                <StarIcon width={12} height={12} filled={onlyFavorites} />
                Favoritos{favorites.length ? ` (${favorites.length})` : ""}
              </button>
              <button
                type="button"
                className="chip"
                data-active={hideUnplayable}
                onClick={() => setHideUnplayable((value) => !value)}
              >
                Solo con fuentes
              </button>
              <button type="button" className="chip" data-active={localTime} onClick={toggleLocalTime} title="Cambiar entre hora de Ecuador y tu hora local">
                <GlobeIcon width={12} height={12} />
                {localTime ? "Mi hora" : "ECU"}
              </button>
            </div>
          </div>
        </div>
      </header>

      <main className="mx-auto max-w-[1460px] px-3 pb-20 pt-4 sm:px-6 sm:pt-6">
        <div className="mb-4 flex flex-wrap items-center gap-x-4 gap-y-2 text-[11.5px] text-slate-500">
          <span className="flex items-center gap-1.5 font-semibold text-slate-300">
            <span className="font-display text-base leading-none text-white">
              {tab === "channels" ? channels.length : filtered.length}
            </span>
            {tab === "channels" ? "canales" : "partidos"}
          </span>
          {tab !== "channels" && liveCount > 0 && (
            <span className="flex items-center gap-1.5 text-rose-300">
              <span className="live-dot" />
              {liveCount} en vivo
            </span>
          )}
          {tab !== "channels" && agenda && agenda.unplayable > 0 && (
            <span className="hidden sm:inline">{agenda.unplayable} sin fuentes en la agenda</span>
          )}
          {tab === "channels" ? (
            <span className="text-slate-500">Señales abiertas que emiten las 24 horas</span>
          ) : (
            <span className="flex items-center gap-2">
              <span className="hidden text-slate-600 sm:inline">fuentes</span>
              {(agenda?.health ?? []).map((health) => (
                <span
                  key={health.lane}
                  title={`${HEALTH_LABEL[health.lane] ?? health.lane}: ${health.count} partidos · ${health.ms} ms`}
                  className="flex items-center gap-1"
                >
                  <span className={`h-1.5 w-1.5 rounded-full ${health.ok ? "bg-emerald-400" : "bg-rose-500"}`} />
                  {HEALTH_LABEL[health.lane] ?? health.lane}
                </span>
              ))}
            </span>
          )}
          <span className="ml-auto flex items-center gap-1.5">
            {refreshing ? (
              <>
                <LoaderIcon width={12} height={12} className="spin" /> Actualizando…
              </>
            ) : lastFetch ? (
              <>Actualizado {sinceLabel(lastFetch)}</>
            ) : null}
          </span>
        </div>

        {error && (
          <div className="mb-4 flex flex-wrap items-center gap-3 rounded-xl border border-rose-400/25 bg-rose-500/[0.07] px-4 py-3 text-xs text-rose-100">
            <AlertIcon width={16} height={16} className="text-rose-300" />
            <span className="min-w-0 flex-1">
              {agenda ? "No se pudo actualizar la agenda; se muestra la última copia. " : "No se pudo cargar la agenda. "}
              {error}
            </span>
            <button type="button" className="btn-ghost" onClick={() => void load()}>
              Reintentar
            </button>
          </div>
        )}

        {tab === "channels" ? (
          <section>
            <div className="mb-3 flex items-end justify-between gap-3">
              <div>
                <h2 className="font-display text-xl font-bold uppercase tracking-wide text-white">Canales 24/7</h2>
                <p className="text-[11.5px] text-slate-500">Señales abiertas de los proveedores, sin horario.</p>
              </div>
            </div>
            {channels.length === 0 ? (
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
                {Array.from({ length: 8 }).map((_, i) => (
                  <div key={i} className="skeleton h-[132px] rounded-2xl" />
                ))}
              </div>
            ) : (
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
                {channels.map((channel) => (
                  <ChannelCard key={channel.slug} channel={channel} onPlay={openChannel} />
                ))}
              </div>
            )}
          </section>
        ) : loading && !agenda ? (
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
            {Array.from({ length: 12 }).map((_, i) => (
              <MatchCardSkeleton key={i} />
            ))}
          </div>
        ) : groups.length === 0 ? (
          <EmptyState
            title="Nada por aquí"
            message={emptyMessage}
            action={
              <button
                type="button"
                className="btn-ghost"
                onClick={() => {
                  setLeague("ALL");
                  setQuery("");
                  setOnlyFavorites(false);
                  setHideUnplayable(false);
                  void load();
                }}
              >
                Limpiar filtros y recargar
              </button>
            }
          />
        ) : (
          <div className="flex flex-col gap-7">
            {groups.map((group) => (
              <section key={group.key} aria-label={group.label}>
                <div className="mb-2.5 flex items-center gap-2">
                  <h2 className="font-display text-lg font-bold uppercase tracking-[0.08em] text-slate-200 sm:text-xl">
                    {group.label}
                  </h2>
                  <span className="rounded-full border border-white/10 bg-white/[0.04] px-2 py-0.5 text-[10px] font-bold text-slate-400">
                    {group.matches.length}
                  </span>
                  <span className="h-px flex-1 bg-gradient-to-r from-white/10 to-transparent" />
                  {group.key === "live" && (
                    <span className="flex items-center gap-1.5 text-[10px] font-bold uppercase tracking-[0.16em] text-rose-300">
                      <span className="live-dot" /> ahora
                    </span>
                  )}
                </div>
                <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
                  {group.matches.map((match) => (
                    <MatchCard
                      key={match.id}
                      match={match}
                      now={now}
                      favorite={favorites.includes(match.id)}
                      localTime={localTime}
                      onPlay={openMatch}
                      onToggleFavorite={toggleFavorite}
                      onUnavailable={onUnavailable}
                    />
                  ))}
                </div>
              </section>
            ))}
          </div>
        )}

        <div className="mt-10 flex flex-col items-center gap-2 border-t border-white/[0.06] pt-6 text-center text-[11px] text-slate-600">
          <p className="flex items-center gap-2">
            <BallIcon width={13} height={13} /> Mi Fútbol TV · agenda en hora de Ecuador · escudos offline · Fire TV + web
          </p>
          <p className="max-w-2xl leading-relaxed">
            Datos de agenda públicos (diario JSON, Streamx y ESPN). Los directos pertenecen a sus proveedores. Uso personal.
          </p>
        </div>
      </main>

      {target && <Player target={target} onClose={closePlayer} />}

      {toast && (
        <div
          role="status"
          aria-live="polite"
          className="fixed inset-x-3 bottom-4 z-[60] mx-auto flex max-w-md animate-rise items-start gap-2.5 rounded-xl border border-cyan-300/25 bg-[#0d1727]/95 px-3.5 py-3 text-[11.5px] leading-relaxed text-slate-200 shadow-2xl backdrop-blur"
        >
          <RadioIcon width={16} height={16} className="mt-0.5 shrink-0 text-cyan-300" />
          <span className="flex-1">{toast}</span>
          <button type="button" onClick={() => setToast(null)} aria-label="Cerrar aviso" className="text-slate-500 hover:text-slate-200">
            <XIcon width={13} height={13} />
          </button>
        </div>
      )}
    </div>
  );
}

/* -------------------------------------------------------------- small bits */

function LiveClock() {
  const [time, setTime] = useState("");
  useEffect(() => {
    const update = () => setTime(clockEcu());
    update();
    const id = window.setInterval(update, 1000);
    return () => window.clearInterval(id);
  }, []);
  return <span suppressHydrationWarning>{time || "--:--:--"}</span>;
}

function TabButton({
  active,
  onClick,
  label,
  short,
  count,
  icon,
}: {
  active: boolean;
  onClick: () => void;
  label: string;
  short?: string;
  count?: number;
  icon?: ReactNode;
}) {
  return (
    <button type="button" className="tab flex-1 justify-center sm:flex-none" data-active={active} onClick={onClick} aria-pressed={active}>
      {icon}
      <span className="sm:hidden">{short ?? label}</span>
      <span className="hidden sm:inline">{label}</span>
      {count ? <span className="tab-count">{count}</span> : null}
    </button>
  );
}

function EmptyState({ title, message, action }: { title: string; message: string; action?: ReactNode }) {
  return (
    <div className="flex flex-col items-center justify-center gap-3 rounded-2xl border border-dashed border-white/10 bg-white/[0.015] px-6 py-16 text-center">
      <span className="flex h-14 w-14 items-center justify-center rounded-full border border-white/10 bg-white/[0.03] text-slate-500">
        <BallIcon width={26} height={26} />
      </span>
      <h3 className="font-display text-lg font-bold uppercase tracking-wide text-slate-200">{title}</h3>
      <p className="max-w-sm text-xs leading-relaxed text-slate-500">{message}</p>
      {action}
    </div>
  );
}
