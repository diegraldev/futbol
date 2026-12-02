"use client";

import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import type HlsInstance from "hls.js";
import type { ErrorData } from "hls.js";
import type { Channel, StreamSource } from "@/lib/types";
import {
  AlertIcon,
  ArrowLeftIcon,
  CheckIcon,
  CopyIcon,
  LoaderIcon,
  MaximizeIcon,
  MinimizeIcon,
  PauseIcon,
  PipIcon,
  PlayIcon,
  RadioIcon,
  RefreshIcon,
  SignalIcon,
  VolumeIcon,
  XIcon,
} from "./icons";

export interface PlayTarget {
  id: string;
  kind: "match" | "channel";
  title: string;
  subtitle: string;
  time?: string;
  entries: string[];
  channel?: Pick<Channel, "slug" | "providerUrl">;
}

interface PlayerProps {
  target: PlayTarget;
  onClose: () => void;
}

type Status = "resolving" | "loading" | "playing" | "error";

function qualityDot(quality: number) {
  if (quality >= 2) return "bg-emerald-400";
  if (quality === 1) return "bg-amber-400";
  return "bg-slate-500";
}

export function Player({ target, onClose }: PlayerProps) {
  const videoRef = useRef<HTMLVideoElement>(null);
  const shellRef = useRef<HTMLDivElement>(null);
  const hlsRef = useRef<HlsInstance | null>(null);
  const nativeRef = useRef(false);

  const [status, setStatus] = useState<Status>("resolving");
  const [sources, setSources] = useState<StreamSource[]>([]);
  const [index, setIndex] = useState(0);
  const [useProxy, setUseProxy] = useState(false);
  const [resolveKey, setResolveKey] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [note, setNote] = useState<string | null>(null);
  const [stats, setStats] = useState<{ height?: number; bitrate?: number }>({});
  const [muted, setMuted] = useState(false);
  const [volume, setVolume] = useState(1);
  const [playing, setPlaying] = useState(false);
  const [fullscreen, setFullscreen] = useState(false);
  const [osd, setOsd] = useState(true);
  const [copied, setCopied] = useState(false);

  const source = sources[index];
  const sourcesRef = useRef<StreamSource[]>([]);
  const indexRef = useRef(0);
  const proxyRef = useRef(false);
  const hideTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const stallRef = useRef(0);
  const lastTimeRef = useRef(0);

  useEffect(() => {
    sourcesRef.current = sources;
  }, [sources]);
  useEffect(() => {
    indexRef.current = index;
  }, [index]);
  useEffect(() => {
    proxyRef.current = useProxy;
  }, [useProxy]);

  /* ------------------------------------------------------------- resolve */

  useEffect(() => {
    let cancelled = false;
    setStatus("resolving");
    setSources([]);
    setIndex(0);
    setUseProxy(false);
    setError(null);
    setNote(null);
    setStats({});

    const body =
      target.kind === "channel" && target.channel
        ? { channel: { slug: target.channel.slug, provider: target.channel.providerUrl } }
        : { entries: target.entries };

    fetch("/api/stream", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(body),
    })
      .then(async (response) => {
        const data = (await response.json()) as { sources?: StreamSource[]; error?: string };
        if (cancelled) return;
        if (!data.sources || data.sources.length === 0) {
          setStatus("error");
          setError(data.error ?? "No se encontró una señal para este partido.");
          return;
        }
        setSources(data.sources);
        setStatus("loading");
      })
      .catch(() => {
        if (cancelled) return;
        setStatus("error");
        setError("No se pudo contactar con el resolvedor de señales.");
      });

    return () => {
      cancelled = true;
    };
  }, [target, resolveKey]);

  /* ------------------------------------------------------------ failover */

  const failover = useCallback((reason: string) => {
    stallRef.current = 0;
    // First try the same manifest through our proxy (CORS/Referer issues).
    if (!proxyRef.current) {
      proxyRef.current = true;
      setUseProxy(true);
      setNote("Reintentando con proxy…");
      return;
    }
    // Then move to the next provider.
    const next = indexRef.current + 1;
    if (next < sourcesRef.current.length) {
      proxyRef.current = false;
      indexRef.current = next;
      setIndex(next);
      setUseProxy(false);
      setNote(`Cambiando a ${sourcesRef.current[next].label}…`);
      return;
    }
    setStatus("error");
    setError(reason);
  }, []);

  /* ------------------------------------------------------------ playback */

  useEffect(() => {
    const video = videoRef.current;
    if (!video || !source) return;

    let cancelled = false;
    let hls: HlsInstance | null = null;
    let mediaRecovered = false;
    nativeRef.current = false;
    const mixedContent =
      typeof window !== "undefined" && window.location.protocol === "https:" && source.url.startsWith("http://");
    const url = useProxy || mixedContent ? source.proxy : source.url;

    setStatus("loading");
    setNote(useProxy ? "Reproduciendo a través del proxy…" : null);
    stallRef.current = 0;
    lastTimeRef.current = 0;

    (async () => {
      const mod = await import("hls.js");
      if (cancelled) return;
      const Hls = mod.default;

      if (Hls.isSupported()) {
        hls = new Hls({
          enableWorker: true,
          lowLatencyMode: false,
          backBufferLength: 30,
          maxBufferLength: 36,
          manifestLoadingTimeOut: 16_000,
          manifestLoadingMaxRetry: 1,
          fragLoadingTimeOut: 22_000,
          fragLoadingMaxRetry: 2,
        });
        hlsRef.current = hls;
        hls.attachMedia(video);
        hls.on(Hls.Events.MEDIA_ATTACHED, () => hls?.loadSource(url));
        hls.on(Hls.Events.MANIFEST_PARSED, () => {
          setStatus("playing");
          setNote(null);
          video.play().catch(() => setPlaying(false));
        });
        hls.on(Hls.Events.LEVEL_SWITCHED, (_event, data) => {
          const level = hls?.levels[data.level];
          setStats({ height: level?.height, bitrate: level?.bitrate });
        });
        hls.on(Hls.Events.ERROR, (_event, data: ErrorData) => {
          if (!data.fatal) return;
          if (data.type === "mediaError" && !mediaRecovered) {
            mediaRecovered = true;
            hls?.recoverMediaError();
            return;
          }
          failover(
            data.type === "networkError"
              ? "La señal dejó de responder (posible restricción de red o CORS)."
              : "El navegador no pudo decodificar esta señal.",
          );
        });
      } else if (video.canPlayType("application/vnd.apple.mpegurl")) {
        nativeRef.current = true;
        video.src = url;
        video.play().catch(() => setPlaying(false));
        setStatus("playing");
      } else {
        setStatus("error");
        setError("Tu navegador no soporta HLS. Prueba Chrome, Edge, Firefox o Safari actualizado.");
      }
    })();

    return () => {
      cancelled = true;
      if (hls) {
        hls.destroy();
        hls = null;
      }
      if (hlsRef.current) hlsRef.current = null;
      video.removeAttribute("src");
      video.load();
    };
  }, [source, useProxy, failover]);

  /* ------------------------------------------------------------- watchdog */

  useEffect(() => {
    const id = window.setInterval(() => {
      const video = videoRef.current;
      if (!video || status === "error" || video.paused) return;
      if (video.currentTime === lastTimeRef.current && video.readyState < 3) {
        stallRef.current += 1;
        if (stallRef.current >= 2) {
          stallRef.current = 0;
          failover("La señal se quedó sin datos.");
        }
      } else {
        stallRef.current = 0;
      }
      lastTimeRef.current = video.currentTime;
    }, 8000);
    return () => window.clearInterval(id);
  }, [status, failover]);

  /* ----------------------------------------------------------------- OSD */

  const poke = useCallback(() => {
    setOsd(true);
    if (hideTimer.current) clearTimeout(hideTimer.current);
    hideTimer.current = setTimeout(() => setOsd(false), 4200);
  }, []);

  useEffect(() => {
    poke();
    return () => {
      if (hideTimer.current) clearTimeout(hideTimer.current);
    };
  }, [poke, index, useProxy]);

  /* ------------------------------------------------------------- effects */

  useEffect(() => {
    const previous = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    return () => {
      document.body.style.overflow = previous;
    };
  }, []);

  useEffect(() => {
    if (!("wakeLock" in navigator)) return;
    let lock: { release: () => Promise<void> } | null = null;
    const nav = navigator as Navigator & {
      wakeLock?: { request: (type: "screen") => Promise<{ release: () => Promise<void> }> };
    };
    nav.wakeLock
      ?.request("screen")
      .then((sentinel) => {
        lock = sentinel;
      })
      .catch(() => {});
    return () => {
      lock?.release().catch(() => {});
    };
  }, []);

  useEffect(() => {
    const onChange = () =>
      setFullscreen(
        Boolean(
          document.fullscreenElement ||
            (document as Document & { webkitFullscreenElement?: Element }).webkitFullscreenElement,
        ),
      );
    const video = videoRef.current;
    const onBegin = () => setFullscreen(true);
    const onEnd = () => setFullscreen(false);
    document.addEventListener("fullscreenchange", onChange);
    document.addEventListener("webkitfullscreenchange", onChange);
    video?.addEventListener("webkitbeginfullscreen", onBegin);
    video?.addEventListener("webkitendfullscreen", onEnd);
    return () => {
      document.removeEventListener("fullscreenchange", onChange);
      document.removeEventListener("webkitfullscreenchange", onChange);
      video?.removeEventListener("webkitbeginfullscreen", onBegin);
      video?.removeEventListener("webkitendfullscreen", onEnd);
    };
  }, []);

  const toggleFullscreen = useCallback(async () => {
    const shell = shellRef.current;
    const video = videoRef.current;
    const doc = document as Document & {
      webkitFullscreenElement?: Element;
      webkitExitFullscreen?: () => void;
    };

    if (document.fullscreenElement || doc.webkitFullscreenElement) {
      try {
        await document.exitFullscreen?.();
      } catch {
        // Ignore: Safari may use the webkit-prefixed API.
      }
      doc.webkitExitFullscreen?.();
      return;
    }

    const ios = video as HTMLVideoElement & {
      webkitEnterFullscreen?: () => void;
      webkitSupportsFullscreen?: boolean;
    };
    const isIOS =
      /iPad|iPhone|iPod/.test(navigator.userAgent) ||
      (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);

    // iPhone/iPad: native video fullscreen is the only reliable API. It must be
    // called synchronously inside the user gesture, before any await.
    if (isIOS && ios?.webkitEnterFullscreen) {
      try {
        ios.webkitEnterFullscreen();
        return;
      } catch {
        // Fall through to the standard API.
      }
    }

    // Standard element fullscreen: Chrome, Edge, Firefox, Safari desktop.
    if (shell?.requestFullscreen) {
      try {
        await shell.requestFullscreen();
        return;
      } catch {
        // Policy may deny it; fall through to the video.
      }
    }

    if (ios?.webkitEnterFullscreen) {
      try {
        ios.webkitEnterFullscreen();
        return;
      } catch {
        // Fall through to the last attempt.
      }
    }

    if (video?.requestFullscreen) {
      try {
        await video.requestFullscreen();
        return;
      } catch {
        // Nothing else to try.
      }
    }

    setNote("Tu navegador no permite pantalla completa en este reproductor.");
  }, []);

  const togglePlay = useCallback(() => {
    const video = videoRef.current;
    if (!video) return;
    if (video.paused) video.play().catch(() => {});
    else video.pause();
  }, []);

  /** Desktop: click plays/pauses. Touch: the first tap only reveals the OSD. */
  const onVideoClick = useCallback(() => {
    poke();
    if (typeof window !== "undefined" && window.matchMedia("(pointer: coarse)").matches) return;
    togglePlay();
  }, [poke, togglePlay]);

  const toggleMute = useCallback(() => {
    const video = videoRef.current;
    if (!video) return;
    video.muted = !video.muted;
    setMuted(video.muted);
  }, []);

  const changeVolume = useCallback((value: number) => {
    const video = videoRef.current;
    if (!video) return;
    video.volume = value;
    video.muted = value === 0;
    setVolume(value);
    setMuted(video.muted);
  }, []);

  const reload = useCallback(() => {
    setStatus("loading");
    setError(null);
    setNote(null);
    // Re-resolve: manifest tokens expire, so retrying the same URLs is useless.
    setResolveKey((key) => key + 1);
  }, []);

  const selectSource = useCallback((i: number) => {
    if (i === indexRef.current) return;
    proxyRef.current = false;
    indexRef.current = i;
    setIndex(i);
    setUseProxy(false);
    setError(null);
    setStatus("loading");
  }, []);

  const goToLive = useCallback(() => {
    const video = videoRef.current;
    const hls = hlsRef.current;
    if (!video) return;
    const position = hls?.liveSyncPosition;
    if (position != null && Number.isFinite(position)) video.currentTime = position;
    video.play().catch(() => {});
  }, []);

  const requestPip = useCallback(async () => {
    const video = videoRef.current;
    if (!video || !document.pictureInPictureEnabled) return;
    try {
      if (document.pictureInPictureElement) await document.exitPictureInPicture();
      else await video.requestPictureInPicture();
    } catch {
      // Safari/Firefox may reject PiP without a user gesture.
    }
  }, []);

  const share = useCallback(async () => {
    try {
      await navigator.clipboard.writeText(window.location.href);
      setCopied(true);
      setTimeout(() => setCopied(false), 1800);
    } catch {
      // Clipboard blocked.
    }
  }, []);

  /* ----------------------------------------------------------- shortcuts */

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      const tag = (event.target as HTMLElement | null)?.tagName;
      if (tag === "INPUT" || tag === "TEXTAREA") return;
      switch (event.key) {
        case "Escape":
          if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
          else onClose();
          break;
        case "f":
        case "F":
          toggleFullscreen();
          break;
        case "m":
        case "M":
          toggleMute();
          break;
        case "r":
        case "R":
          reload();
          break;
        case " ":
          if (tag === "BUTTON" || tag === "A") return;
          event.preventDefault();
          togglePlay();
          break;
        case "ArrowRight":
          if (indexRef.current + 1 < sourcesRef.current.length) selectSource(indexRef.current + 1);
          break;
        case "ArrowLeft":
          if (indexRef.current > 0) selectSource(indexRef.current - 1);
          break;
        default:
          break;
      }
      poke();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose, toggleFullscreen, toggleMute, reload, togglePlay, selectSource, poke]);

  const liveLabel = useMemo(() => {
    if (status === "resolving") return "Buscando señal";
    if (status === "error") return "Sin señal";
    return target.kind === "channel" ? "EN VIVO 24/7" : "EN DIRECTO";
  }, [status, target.kind]);

  const showOsd = osd || status !== "playing" || !playing;

  return (
    <div
      className="fixed inset-0 z-50 flex animate-fade items-center justify-center bg-black/80 p-0 backdrop-blur-md sm:p-5"
      role="dialog"
      aria-modal="true"
      aria-label={`Reproductor: ${target.title}`}
      onMouseDown={(event) => {
        if (event.target === event.currentTarget) onClose();
      }}
    >
      <div
        ref={shellRef}
        className="player-shell relative flex h-full w-full max-w-[1180px] flex-col overflow-hidden border border-white/10 sm:h-auto sm:max-h-[94dvh] sm:rounded-3xl sm:shadow-[0_40px_120px_-40px_rgba(0,0,0,1)]"
        onMouseMove={poke}
        onTouchStart={poke}
      >
        {/* ---------------------------------------------------------- video */}
        <div className="video-frame player-video-frame relative w-full shrink-0 overflow-hidden bg-black">
          <div className="player-video-box relative aspect-video max-h-[74dvh] w-full">
            <video
              ref={videoRef}
              className="h-full w-full bg-black object-contain"
              playsInline
              controls={false}
              onClick={onVideoClick}
              onDoubleClick={toggleFullscreen}
              onPlay={() => {
                setPlaying(true);
                setStatus((current) => (current === "error" ? current : "playing"));
              }}
              onPause={() => setPlaying(false)}
              onWaiting={() => setStatus((current) => (current === "error" ? current : "loading"))}
              onPlaying={() => {
                setStatus("playing");
                setNote(null);
              }}
              onError={() => {
                // Native HLS path (Safari): hls.js reports its own errors.
                if (nativeRef.current) failover("El navegador no pudo reproducir esta señal.");
              }}
              onVolumeChange={(event) => {
                const video = event.currentTarget;
                setMuted(video.muted);
                setVolume(video.volume);
              }}
            />

            {/* paused: big play affordance */}
            {status === "playing" && !playing && (
              <button
                type="button"
                onClick={togglePlay}
                aria-label="Reproducir"
                className="absolute inset-0 z-[5] flex items-center justify-center bg-black/25 transition-colors hover:bg-black/15"
              >
                <span className="flex h-16 w-16 items-center justify-center rounded-full border border-white/25 bg-black/55 text-white shadow-2xl backdrop-blur transition-transform hover:scale-105">
                  <PlayIcon width={26} height={26} />
                </span>
              </button>
            )}

            {/* top OSD */}
            <div
              className={`osd-top pointer-events-none absolute inset-x-0 top-0 z-10 p-3 transition-opacity duration-300 sm:p-4 ${
                showOsd ? "opacity-100" : "opacity-0"
              }`}
            >
              <div className={`flex items-start gap-3 ${showOsd ? "pointer-events-auto" : "pointer-events-none"}`}>
                <button type="button" className="icon-btn shrink-0 bg-black/40" onClick={onClose} aria-label="Volver a la agenda">
                  <ArrowLeftIcon width={18} height={18} />
                </button>
                <div className="min-w-0 flex-1 pt-0.5">
                  <h2 className="font-display truncate text-lg font-bold uppercase leading-tight tracking-wide text-white sm:text-2xl">
                    {target.title}
                  </h2>
                  <p className="mt-0.5 truncate text-[11.5px] text-slate-300 sm:text-xs">
                    {target.subtitle}
                    {target.time ? ` · ${target.time}` : ""}
                  </p>
                </div>
                <span className={`pill ${status === "error" ? "pill-final" : "pill-live"} hidden sm:inline-flex`}>
                  {status !== "error" && <span className="live-dot" />}
                  {liveLabel}
                </span>
                <button type="button" className="icon-btn shrink-0 bg-black/40" onClick={share} aria-label="Copiar enlace">
                  {copied ? <CheckIcon width={17} height={17} /> : <CopyIcon width={17} height={17} />}
                </button>
                <button type="button" className="icon-btn shrink-0 bg-black/40" onClick={onClose} aria-label="Cerrar reproductor">
                  <XIcon width={18} height={18} />
                </button>
              </div>
            </div>

            {/* loading / resolving */}
            {(status === "resolving" || status === "loading") && (
              <div className="pointer-events-none absolute inset-0 z-20 flex flex-col items-center justify-center gap-3 bg-black/55 text-center">
                <span className="flex h-14 w-14 items-center justify-center rounded-full border border-cyan-400/30 bg-cyan-400/10 text-cyan-300">
                  <LoaderIcon width={26} height={26} className="spin" />
                </span>
                <p className="text-sm font-semibold text-slate-100">
                  {status === "resolving" ? "Buscando la señal…" : "Conectando con el proveedor…"}
                </p>
                <p className="max-w-xs text-[11.5px] text-slate-400">
                  {status === "resolving"
                    ? "Resolviendo los espejos del proveedor para este partido."
                    : note ?? "Puede tardar unos segundos."}
                </p>
              </div>
            )}

            {/* error */}
            {status === "error" && (
              <div className="absolute inset-0 z-20 flex flex-col items-center justify-center gap-3 bg-black/80 px-6 text-center">
                <span className="flex h-14 w-14 items-center justify-center rounded-full border border-rose-400/30 bg-rose-500/10 text-rose-300">
                  <AlertIcon width={26} height={26} />
                </span>
                <p className="text-sm font-semibold text-slate-100">No se pudo abrir el directo</p>
                <p className="max-w-md text-[11.5px] leading-relaxed text-slate-400">
                  {error ?? "El proveedor no respondió."}
                </p>
                <div className="mt-1 flex flex-wrap items-center justify-center gap-2">
                  <button type="button" className="btn-primary" onClick={reload}>
                    <RefreshIcon width={15} height={15} />
                    Reintentar
                  </button>
                  {sources.length > 1 && (
                    <button type="button" className="btn-ghost" onClick={() => selectSource(0)}>
                      <SignalIcon width={15} height={15} />
                      Otra fuente
                    </button>
                  )}
                  <a
                    className="btn-ghost"
                    href={source?.url ?? "#"}
                    target="_blank"
                    rel="noreferrer noopener"
                  >
                    Abrir señal
                  </a>
                </div>
              </div>
            )}

            {/* bottom OSD */}
            <div
              className={`osd-bottom absolute inset-x-0 bottom-0 z-10 px-3 pb-3 pt-10 transition-opacity duration-300 sm:px-4 sm:pb-4 ${
                showOsd ? "opacity-100" : "opacity-0"
              }`}
            >
              <div className={`flex items-center gap-1.5 sm:gap-2 ${showOsd ? "pointer-events-auto" : "pointer-events-none"}`}>
                <button type="button" className="icon-btn bg-black/40" onClick={togglePlay} aria-label={playing ? "Pausar" : "Reproducir"}>
                  {playing ? <PauseIcon width={17} height={17} /> : <PlayIcon width={17} height={17} />}
                </button>
                <button type="button" className="icon-btn hidden bg-black/40 sm:inline-flex" onClick={toggleMute} aria-label={muted ? "Activar sonido" : "Silenciar"}>
                  <VolumeIcon width={18} height={18} muted={muted} />
                </button>
                <input
                  type="range"
                  min={0}
                  max={1}
                  step={0.05}
                  value={muted ? 0 : volume}
                  onChange={(event) => changeVolume(Number(event.target.value))}
                  aria-label="Volumen"
                  className="range hidden h-1 w-20 cursor-pointer sm:block"
                />

                <span className="pill pill-live ml-1">
                  <span className="live-dot" />
                  {liveLabel}
                </span>

                <span className="ml-auto hidden items-center gap-2 text-[11px] text-slate-300 sm:flex">
                  {stats.height ? <span className="font-semibold text-cyan-200">{stats.height}p</span> : null}
                  {stats.bitrate ? <span className="text-slate-500">{Math.round(stats.bitrate / 1000)} kbps</span> : null}
                  {sources.length > 0 ? (
                    <span className="text-slate-500">
                      fuente {index + 1}/{sources.length}
                    </span>
                  ) : null}
                </span>

                <button
                  type="button"
                  className={`icon-btn bg-black/40 ${useProxy ? "border-cyan-400/60 text-cyan-300" : ""}`}
                  onClick={() => setUseProxy((value) => !value)}
                  title={useProxy ? "Proxy activo: pulsa para usar la señal directa" : "Reproducir a través del proxy"}
                  aria-label="Alternar proxy"
                >
                  <SignalIcon width={17} height={17} />
                </button>
                <button type="button" className="icon-btn bg-black/40" onClick={goToLive} aria-label="Ir al directo" title="Volver al directo">
                  <RadioIcon width={17} height={17} />
                </button>
                <button type="button" className="icon-btn hidden bg-black/40 sm:inline-flex" onClick={requestPip} aria-label="Picture in picture">
                  <PipIcon width={17} height={17} />
                </button>
                <button type="button" className="icon-btn bg-black/40" onClick={toggleFullscreen} aria-label="Pantalla completa">
                  {fullscreen ? <MinimizeIcon width={17} height={17} /> : <MaximizeIcon width={17} height={17} />}
                </button>
                <button type="button" className="icon-btn bg-black/40" onClick={reload} aria-label="Recargar señal">
                  <RefreshIcon width={17} height={17} className={status === "loading" ? "spin" : ""} />
                </button>
              </div>
            </div>
          </div>
        </div>

        {/* -------------------------------------------------- under the video */}
        <div className="player-under flex min-h-0 flex-1 flex-col gap-3 overflow-y-auto border-t border-white/[0.07] bg-[#080d17]/90 p-3 sm:p-4">
          <div className="flex flex-wrap items-center gap-2">
            <span className="text-[10px] font-bold uppercase tracking-[0.16em] text-slate-500">Fuentes</span>
            <div className="scrollbar-none flex min-w-0 flex-1 items-center gap-2 overflow-x-auto">
              {sources.length === 0 && status !== "resolving" && (
                <span className="text-[11.5px] text-slate-500">Sin fuentes disponibles.</span>
              )}
              {sources.map((item, i) => (
                <button
                  key={`${item.url}-${i}`}
                  type="button"
                  onClick={() => selectSource(i)}
                  className="chip"
                  data-active={i === index}
                >
                  <span className={`h-1.5 w-1.5 rounded-full ${qualityDot(item.quality)}`} />
                  {item.label || `Fuente ${i + 1}`}
                  {item.quality >= 2 && <span className="text-[9px] font-bold text-emerald-300">HD</span>}
                </button>
              ))}
            </div>
            <button
              type="button"
              className={`chip ${useProxy ? "" : "opacity-80"}`}
              data-active={useProxy}
              onClick={() => setUseProxy((value) => !value)}
            >
              <SignalIcon width={13} height={13} />
              Proxy
            </button>
          </div>

          <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] text-slate-500">
            <span>
              {note ? note : useProxy ? "La señal pasa por el proxy del servidor." : "Señal directa del proveedor."}
            </span>
            <span className="hidden items-center gap-3 sm:flex">
              <kbd className="rounded border border-white/10 bg-white/5 px-1.5 py-0.5 text-[10px]">Esc</kbd> cerrar
              <kbd className="rounded border border-white/10 bg-white/5 px-1.5 py-0.5 text-[10px]">F</kbd> pantalla
              <kbd className="rounded border border-white/10 bg-white/5 px-1.5 py-0.5 text-[10px]">R</kbd> recargar
            </span>
          </div>

          <div className="rounded-xl border border-white/[0.07] bg-white/[0.02] p-3 text-[11px] leading-relaxed text-slate-500">
            <p>
              Los directos son enlaces públicos de terceros. Si una fuente no abre, utiliza{" "}
              <span className="text-slate-300">Proxy</span> o cambia de fuente; los espejos rotan durante el partido.
            </p>
          </div>
        </div>
      </div>
    </div>
  );
}
