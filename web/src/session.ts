// The signed-in user, kept per browser tab (sessionStorage), so two tabs can be two friends in one squad.

import { useSyncExternalStore } from "react";
import type { Session } from "./api";

const KEY = "squadup.session";
const listeners = new Set<() => void>();
let current: Session | null = read();

function read(): Session | null {
  try {
    const raw = sessionStorage.getItem(KEY);
    return raw ? (JSON.parse(raw) as Session) : null;
  } catch {
    return null;
  }
}

function emit() {
  listeners.forEach((listener) => listener());
}

export function session(): Session | null {
  return current;
}

export function signIn(value: Session) {
  sessionStorage.setItem(KEY, JSON.stringify(value));
  current = value;
  emit();
}

export function signOut() {
  sessionStorage.removeItem(KEY);
  current = null;
  emit();
}

export function useSession(): Session | null {
  return useSyncExternalStore(
    (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    () => current,
  );
}
