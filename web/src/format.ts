// Money and time formatting. Money is whole cents everywhere; rupees exist only on screen.

import type { RefundState, SquadType, TopupMethod } from "./api";

const rupees = new Intl.NumberFormat("en-LK", { minimumFractionDigits: 0, maximumFractionDigits: 2 });

/** 1234550 -> "Rs 12,345.50"; whole rupees drop the cents: 100000 -> "Rs 1,000". */
export function money(cents: number): string {
  const sign = cents < 0 ? "−" : "";
  const abs = Math.abs(cents);
  const value = abs % 100 === 0 ? rupees.format(abs / 100) : (abs / 100).toLocaleString("en-LK", { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  return `${sign}Rs ${value}`;
}

/**
 * Parses what someone typed as rupees ("12,345.5") into cents, exactly (no floating point).
 * Returns null for anything that is not a positive amount with at most two decimals.
 */
export function parseRupees(input: string): number | null {
  const cleaned = input.replace(/[,\s]/g, "").replace(/^rs\.?/i, "");
  const found = /^(\d+)(?:\.(\d{0,2}))?$/.exec(cleaned);
  if (!found) return null;
  const cents = Number(found[1]) * 100 + Number((found[2] ?? "").padEnd(2, "0"));
  return Number.isSafeInteger(cents) && cents > 0 ? cents : null;
}

const relative = new Intl.RelativeTimeFormat("en", { numeric: "auto" });

export function ago(iso: string): string {
  const seconds = (new Date(iso).getTime() - Date.now()) / 1000;
  const abs = Math.abs(seconds);
  if (abs < 45) return "just now";
  if (abs < 3600) return relative.format(Math.round(seconds / 60), "minute");
  if (abs < 86400) return relative.format(Math.round(seconds / 3600), "hour");
  if (abs < 86400 * 7) return relative.format(Math.round(seconds / 86400), "day");
  return date(iso);
}

export function date(iso: string): string {
  return new Date(iso).toLocaleDateString("en-GB", { day: "numeric", month: "short", year: "numeric" });
}

/** "25 Dec": plan deadlines are days (they fall at the end of the day). */
export function day(iso: string): string {
  return new Date(iso).toLocaleDateString("en-GB", { day: "numeric", month: "short" });
}

export function dateTime(iso: string): string {
  return new Date(iso).toLocaleString("en-GB", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" });
}

export const squadTypes: Record<SquadType, string> = {
  TRIP: "Trip",
  EVENT: "Event",
  HOUSE: "House",
  GIFT: "Gift",
};

export const topupMethods: Record<TopupMethod, string> = {
  CARD: "Card",
  LANKAQR: "LankaQR",
  BANK_TRANSFER: "Bank transfer",
};

export const refundStates: Record<RefundState, string> = {
  REQUESTED: "Requested",
  SENT: "Sent to bank",
  CONFIRMED: "Refunded",
  FAILED: "Failed",
};

/** A squad's passbook number, from its ID: "64AD 7888". */
export function passbookNo(id: string): string {
  const hex = id.replace(/-/g, "").toUpperCase();
  return `${hex.slice(0, 4)} ${hex.slice(4, 8)}`;
}

/** Statement dates: "22 Dec" and "10:41". */
export function statementDay(iso: string): string {
  return new Date(iso).toLocaleDateString("en-GB", { day: "2-digit", month: "short" });
}

export function statementTime(iso: string): string {
  return new Date(iso).toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit" });
}

/** Money for statement columns: no "Rs", always two decimals, like a passbook. */
export function figures(cents: number): string {
  return (cents / 100).toLocaleString("en-LK", { minimumFractionDigits: 2, maximumFractionDigits: 2 });
}
