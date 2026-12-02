"use client";

import type { Channel } from "@/lib/types";
import { PlayIcon } from "./icons";

interface ChannelCardProps {
  channel: Channel;
  onPlay: (channel: Channel) => void;
}

function hue(name: string): number {
  let hash = 0;
  for (let i = 0; i < name.length; i++) hash = (Math.imul(31, hash) + name.charCodeAt(i)) | 0;
  return Math.abs(hash) % 360;
}

export function ChannelCard({ channel, onPlay }: ChannelCardProps) {
  const h = hue(channel.slug);
  return (
    <button
      type="button"
      onClick={() => onPlay(channel)}
      className="card group min-h-[118px] animate-rise items-start gap-2 p-4"
    >
      <div className="flex w-full items-start gap-3">
        <span
          aria-hidden="true"
          className="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl border border-white/10 font-display text-lg font-bold tracking-wide text-white/90 shadow-lg"
          style={{ background: `linear-gradient(150deg, hsl(${h} 58% 30%), hsl(${(h + 45) % 360} 55% 16%))` }}
        >
          {channel.initials}
        </span>
        <div className="min-w-0 flex-1 text-left">
          <p className="truncate text-sm font-semibold text-slate-100">{channel.name}</p>
          <p className="truncate text-[11px] text-slate-500">{channel.category}</p>
        </div>
        <span className="flex h-8 w-8 items-center justify-center rounded-full border border-cyan-400/25 bg-cyan-400/10 text-cyan-300 transition-colors group-hover:bg-cyan-400/20">
          <PlayIcon width={12} height={12} />
        </span>
      </div>
      <div className="mt-auto flex w-full items-center justify-between border-t border-white/[0.07] pt-2.5">
        <span className="pill pill-live">
          <span className="live-dot" />
          EN VIVO 24/7
        </span>
        <span className="text-[10.5px] font-bold tracking-wide text-cyan-300">ABRIR</span>
      </div>
    </button>
  );
}
