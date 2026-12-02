"use client";

import { useEffect, useState } from "react";
import { crestUrl, initials, teamHue } from "@/lib/crests";

interface CrestProps {
  team: string;
  size?: number;
  className?: string;
}

/** Offline crest with a procedural initials fallback. */
export function Crest({ team, size = 54, className = "" }: CrestProps) {
  const url = crestUrl(team);
  const [failed, setFailed] = useState(false);

  useEffect(() => setFailed(false), [team]);

  if (!url || failed) {
    const hue = teamHue(team);
    return (
      <span
        aria-hidden="true"
        className={`crest-fallback ${className}`}
        style={{
          width: size,
          height: size,
          fontSize: Math.max(12, size * 0.34),
          background: `linear-gradient(150deg, hsl(${hue} 62% 34%), hsl(${(hue + 40) % 360} 58% 20%))`,
        }}
      >
        {initials(team)}
      </span>
    );
  }

  return (
    // eslint-disable-next-line @next/next/no-img-element
    <img
      src={url}
      alt=""
      aria-hidden="true"
      width={size}
      height={size}
      loading="lazy"
      decoding="async"
      onError={() => setFailed(true)}
      className={`object-contain drop-shadow-[0_8px_14px_rgba(0,0,0,0.55)] ${className}`}
      style={{ width: size, height: size }}
    />
  );
}
