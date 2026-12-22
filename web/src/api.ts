// Typed client for the Squad and Wallet APIs. Both sit behind the same origin (Vite in development,
// nginx in the container), so paths are relative. Amounts are whole cents throughout.

import { session, signOut } from "./session";

export type SquadType = "TRIP" | "EVENT" | "HOUSE" | "GIFT";
export type SquadStatus = "OPEN" | "CLOSING" | "CLOSED";
export type TopupMethod = "CARD" | "LANKAQR" | "BANK_TRANSFER";
export type RefundState = "REQUESTED" | "SENT" | "CONFIRMED" | "FAILED";

export interface Session {
  userId: string;
  displayName: string;
  token: string;
}

export interface Member {
  userId: string;
  displayName: string;
  role: "LEAD" | "MEMBER";
  active: boolean;
  toppedUpCents: number;
  funded: boolean;
}

export interface Squad {
  id: string;
  name: string;
  type: SquadType;
  leadId: string;
  status: SquadStatus;
  topupDeadline: string | null;
  closesAt: string | null;
  inviteLink: string | null;
  members: Member[];
}

export interface SquadSummary {
  id: string;
  name: string;
  type: SquadType;
  status: SquadStatus;
  role: "LEAD" | "MEMBER";
  active: boolean;
  memberCount: number;
  createdAt: string;
}

export interface InvitePreview {
  name: string;
  type: SquadType;
  leadName: string | null;
  status: SquadStatus;
  memberCount: number;
  maxMembers: number;
  alreadyMember: boolean;
}

export interface MemberBalance {
  memberId: string;
  availableCents: number;
  reservedCents: number;
  active: boolean;
}

export interface Wallet {
  squadId: string;
  status: "OPEN" | "CLOSED";
  poolCents: number;
  members: MemberBalance[];
}

export interface ActivityItem {
  kind: "TOPUP" | "SPEND" | "REFUND";
  id: number;
  at: string;
  memberId: string | null;
  amountCents: number;
  detail: string | null;
  state: RefundState | null;
  shares: Record<string, number> | null;
}

export interface TopupIntent {
  intentId: number;
  paymentId: string;
  checkoutUrl: string;
  amountCents: number;
}

export interface SpendResult {
  transactionId: number;
  shares: Record<string, number>;
  replayed: boolean;
}

export interface Shortfall {
  memberId: string;
  neededCents: number;
  message: string;
}

/** An RFC 9457 problem from either service, with the Wallet's shortfalls when a spend is refused. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
    readonly shortfalls: Shortfall[] = [],
  ) {
    super(message);
  }
}

async function call<T>(method: string, path: string, body?: unknown, headers: Record<string, string> = {}): Promise<T> {
  const token = session()?.token;
  let response: Response;
  try {
    response = await fetch(path, {
      method,
      headers: {
        ...(body === undefined ? {} : { "Content-Type": "application/json" }),
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
        ...headers,
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new ApiError(0, "Can't reach SquadUp. Are the services running?");
  }
  if (response.status === 401 && token && !path.startsWith("/api/auth")) {
    signOut();
    throw new ApiError(401, "Your session ended. Sign in again.");
  }
  const text = await response.text();
  const data = text ? JSON.parse(text) : undefined;
  if (!response.ok) {
    const message =
      data?.detail ??
      (response.status === 401 ? "Wrong email or password" : `Something went wrong (${response.status})`);
    throw new ApiError(response.status, message, data?.shortfalls ?? []);
  }
  return data as T;
}

export const api = {
  signUp: (email: string, password: string, displayName: string) =>
    call<Session>("POST", "/api/auth/signup", { email, password, displayName }),
  signIn: (email: string, password: string) => call<Session>("POST", "/api/auth/login", { email, password }),

  mySquads: () => call<SquadSummary[]>("GET", "/api/squads"),
  squad: (id: string) => call<Squad>("GET", `/api/squads/${id}`),
  createSquad: (name: string, type: SquadType, topupDeadline: string | null, closesAt: string | null) =>
    call<Squad>("POST", "/api/squads", { name, type, topupDeadline, closesAt }),
  invite: (token: string) => call<InvitePreview>("GET", `/api/squads/invites/${encodeURIComponent(token)}`),
  join: (token: string) => call<Squad>("POST", `/api/squads/join/${encodeURIComponent(token)}`),
  leave: (id: string) => call<void>("POST", `/api/squads/${id}/leave`),
  remove: (id: string, memberId: string) => call<Squad>("POST", `/api/squads/${id}/members/${memberId}/remove`),
  close: (id: string) => call<Squad>("POST", `/api/squads/${id}/close`),

  wallet: (squadId: string) => call<Wallet>("GET", `/api/wallets/${squadId}`),
  activity: (squadId: string) => call<ActivityItem[]>("GET", `/api/wallets/${squadId}/activity`),
  startTopup: (squadId: string, amountCents: number, method: TopupMethod) =>
    call<TopupIntent>("POST", `/api/wallets/${squadId}/topups`, { amountCents, method }),
  spend: (
    squadId: string,
    idempotencyKey: string,
    command: {
      merchantId: string;
      totalCents: number;
      method: "EQUAL" | "CUSTOM";
      members?: string[];
      amounts?: Record<string, number>;
      description: string;
    },
  ) => call<SpendResult>("POST", `/api/wallets/${squadId}/spends`, command, { "Idempotency-Key": idempotencyKey }),

  /** The member completing checkout at the mock gateway; a real gateway would host this page. */
  mockPay: (paymentId: string) => call<{ status: string }>("POST", `/mock-gateway/payments/${paymentId}/pay`),
};
