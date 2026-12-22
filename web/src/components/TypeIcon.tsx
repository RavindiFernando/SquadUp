import type { SquadType } from "../api";

const paths: Record<SquadType, string> = {
  // a mountain and a sun
  TRIP: "M3 19l6-9 4 5 2.5-3L21 19z M17 7.5a2 2 0 1 0 0-.01",
  // a ticket
  EVENT: "M4 8a2 2 0 0 0 2-2h12a2 2 0 0 0 2 2v2a2 2 0 0 0 0 4v2a2 2 0 0 0-2 2H6a2 2 0 0 0-2-2v-2a2 2 0 0 0 0-4z M10 6v12",
  // a house
  HOUSE: "M4 11l8-6 8 6v8a1 1 0 0 1-1 1h-4v-5h-6v5H5a1 1 0 0 1-1-1z",
  // a gift box
  GIFT: "M4 10h16v3H4z M5 13h14v7H5z M12 10v10 M12 10c-2-4-6-4-6-1.5S10 10 12 10c2 0 6 1 6-1.5S14 6 12 10",
};

export function TypeIcon({ type }: { type: SquadType }) {
  return (
    <span className={`type-icon type-${type.toLowerCase()}`} aria-hidden="true">
      <svg viewBox="0 0 24 24" width="22" height="22">
        <path d={paths[type]} fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinejoin="round" strokeLinecap="round" />
      </svg>
    </span>
  );
}
