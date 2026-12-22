import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import type { SquadType } from "../api";
import { initials } from "../format";

// ------------------------------------------------------------------ dialog

/** A modal on the native <dialog>: focus trapping, Escape and the backdrop come from the browser. */
export function Dialog({ title, onClose, children, wide = false }: { title: string; onClose: () => void; children: ReactNode; wide?: boolean }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = ref.current!;
    if (!dialog.open) dialog.showModal();
    return () => dialog.close();
  }, []);
  return (
    <dialog
      ref={ref}
      className={wide ? "dialog dialog-wide" : "dialog"}
      onCancel={(event) => {
        event.preventDefault();
        onClose();
      }}
      onMouseDown={(event) => {
        if (event.target === ref.current) onClose();
      }}
    >
      <div className="dialog-body">
        <header className="dialog-head">
          <h2>{title}</h2>
          <button type="button" className="icon-button" aria-label="Close" onClick={onClose}>
            <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
              <path d="M6 6l12 12M18 6L6 18" stroke="currentColor" strokeWidth="2" strokeLinecap="round" />
            </svg>
          </button>
        </header>
        {children}
      </div>
    </dialog>
  );
}

// ------------------------------------------------------------------ toasts

type Toast = { id: number; message: string; tone: "ok" | "error" };
const ToastContext = createContext<(message: string, tone?: Toast["tone"]) => void>(() => {});

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([]);
  const push = useCallback((message: string, tone: Toast["tone"] = "ok") => {
    const id = Date.now() + Math.random();
    setToasts((all) => [...all, { id, message, tone }]);
    setTimeout(() => setToasts((all) => all.filter((t) => t.id !== id)), 4500);
  }, []);
  return (
    <ToastContext.Provider value={push}>
      {children}
      <div className="toasts" role="status" aria-live="polite">
        {toasts.map((toast) => (
          <div key={toast.id} className={`toast toast-${toast.tone}`}>
            {toast.message}
          </div>
        ))}
      </div>
    </ToastContext.Provider>
  );
}

export const useToast = () => useContext(ToastContext);

// ------------------------------------------------------------------ bits

export type Tone = "neutral" | "green" | "lime" | "blue" | "red" | "amber";

/** A small status pill: a refund's state, a closed plan, the lead. */
export function Badge({ children, tone = "neutral" }: { children: ReactNode; tone?: Tone }) {
  return <span className={`badge badge-${tone}`}>{children}</span>;
}

const avatarColours = ["av-lime", "av-forest", "av-mint", "av-sky", "av-rose", "av-violet"];

/** Initials in a coloured circle; the colour follows the person, so it stays the same everywhere. */
export function Avatar({ name, id, size = "md" }: { name: string; id: string; size?: "sm" | "md" | "lg" }) {
  let hash = 0;
  for (const ch of id) hash = (hash * 31 + ch.charCodeAt(0)) >>> 0;
  return (
    <span className={`avatar avatar-${size} ${avatarColours[hash % avatarColours.length]}`} aria-hidden="true">
      {initials(name)}
    </span>
  );
}

export function LogoMark({ size = 32 }: { size?: number }) {
  return (
    <svg className="logo-mark" width={size} height={size} viewBox="0 0 32 32" aria-hidden="true">
      <rect width="32" height="32" rx="9" fill="#1f4a3a" />
      <circle cx="13" cy="16" r="6.5" fill="#ddf2a0" />
      <circle cx="19.5" cy="16" r="6.5" fill="none" stroke="#fff" strokeWidth="2.2" />
    </svg>
  );
}

const typePaths: Record<SquadType, ReactNode> = {
  TRIP: (
    <>
      <path d="M3 11 21 3l-7 18-2.6-7.4L3 11Z" />
      <path d="M11.4 13.6 21 3" />
    </>
  ),
  EVENT: (
    <>
      <path d="M4 7h16v3a2 2 0 0 0 0 4v3H4v-3a2 2 0 0 0 0-4V7Z" />
      <path d="M14 7.5v9" strokeDasharray="2 2" />
    </>
  ),
  HOUSE: (
    <>
      <path d="m3 11 9-7 9 7" />
      <path d="M5.5 9.5V20h13V9.5" />
      <path d="M10 20v-5h4v5" />
    </>
  ),
  GIFT: (
    <>
      <path d="M4.5 11h15v9h-15z" />
      <path d="M3.5 7.5h17V11h-17zM12 7.5V20" />
      <path d="M12 7.5C10.5 4.5 7 4.5 7 6.2s3 1.3 5 1.3Zm0 0c1.5-3 5-3 5-1.3s-3 1.3-5 1.3Z" />
    </>
  ),
};

export function TypeIcon({ type }: { type: SquadType }) {
  return (
    <span className="type-icon" aria-hidden="true">
      <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
        {typePaths[type]}
      </svg>
    </span>
  );
}

export function Spinner({ label }: { label?: string }) {
  return (
    <span className="spinner-wrap">
      <span className="spinner" aria-hidden="true" />
      {label && <span>{label}</span>}
    </span>
  );
}

export function ErrorNote({ children }: { children: ReactNode }) {
  if (!children) return null;
  return (
    <p className="error-note" role="alert">
      {children}
    </p>
  );
}

// ------------------------------------------------------------------ polling

/**
 * Loads data now and again every `everyMs` while the tab is visible, so balances move as friends
 * spend and as Kafka events arrive. `reload()` fetches straight away (after an action).
 */
export function usePoll<T>(load: () => Promise<T>, everyMs: number, deps: unknown[]) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<unknown>(null);
  const loadRef = useRef(load);
  loadRef.current = load;
  const tick = useRef(0);

  const reload = useCallback(async () => {
    const mine = ++tick.current;
    try {
      const value = await loadRef.current();
      if (mine === tick.current) {
        setData(value);
        setError(null);
      }
    } catch (e) {
      if (mine === tick.current) setError(e);
    }
  }, []);

  useEffect(() => {
    setData(null);
    setError(null);
    reload();
    const timer = setInterval(() => {
      if (document.visibilityState === "visible") reload();
    }, everyMs);
    return () => clearInterval(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, deps);

  return { data, error, reload };
}
