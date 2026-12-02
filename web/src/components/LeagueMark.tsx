import { BallIcon } from "./icons";
import { leagueLogo } from "@/lib/leagues";

interface LeagueMarkProps {
  league: string;
  size?: number;
  className?: string;
}

/** Real competition emblem, with a neutral ball when the pack has no match. */
export function LeagueMark({ league, size = 18, className = "" }: LeagueMarkProps) {
  const logo = leagueLogo(league);
  if (!logo) {
    return <BallIcon width={size} height={size} className={`text-slate-500 ${className}`} />;
  }
  return (
    // eslint-disable-next-line @next/next/no-img-element
    <img
      src={logo}
      alt=""
      aria-hidden="true"
      width={size}
      height={size}
      loading="lazy"
      decoding="async"
      className={`object-contain ${className}`}
      style={{ width: size, height: size }}
    />
  );
}
