import { useState, type FormEvent } from "react";
import { api, ApiError } from "../api";
import { ErrorNote } from "../components/ui";
import { linkProps, navigate, query } from "../router";
import { signIn } from "../session";

export function AuthPage({ mode }: { mode: "signin" | "signup" }) {
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [name, setName] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const next = query("next") ?? "/";
  const signingUp = mode === "signup";

  async function submit(event: FormEvent) {
    event.preventDefault();
    setBusy(true);
    setError("");
    try {
      const result = signingUp ? await api.signUp(email, password, name) : await api.signIn(email, password);
      signIn(result);
      navigate(next.startsWith("/") ? next : "/", { replace: true });
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "Something went wrong");
    } finally {
      setBusy(false);
    }
  }

  const other = signingUp ? "/signin" : "/signup";
  return (
    <main className="auth">
      <section className="auth-intro">
        <Logo />
        <h1>Pool the money first. Spend it together.</h1>
        <p>
          Each friend tops up their own share of one wallet. Anyone can pay from it, and each person pays only for what
          they were part of. When the plan ends, everyone gets back exactly what's left of theirs.
        </p>
        <ul className="auth-points">
          <li>No chasing friends for money afterwards</li>
          <li>Every rupee tracked in a double-entry ledger</li>
          <li>Leftovers refunded automatically</li>
        </ul>
      </section>
      <form className="card auth-card" onSubmit={submit}>
        <h2>{signingUp ? "Create your account" : "Welcome back"}</h2>
        {signingUp && (
          <label className="field">
            <span>Your name</span>
            <input value={name} onChange={(e) => setName(e.target.value)} autoComplete="name" required placeholder="Amaya" />
          </label>
        )}
        <label className="field">
          <span>Email</span>
          <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} autoComplete="email" required />
        </label>
        <label className="field">
          <span>Password</span>
          <input
            type="password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            autoComplete={signingUp ? "new-password" : "current-password"}
            minLength={signingUp ? 8 : undefined}
            required
          />
          {signingUp && <small>At least 8 characters</small>}
        </label>
        <ErrorNote>{error}</ErrorNote>
        <button className="button button-primary button-block" disabled={busy}>
          {busy ? "One moment…" : signingUp ? "Create account" : "Sign in"}
        </button>
        <p className="auth-switch">
          {signingUp ? "Already have an account?" : "New to SquadUp?"}{" "}
          <a {...linkProps(next === "/" ? other : `${other}?next=${encodeURIComponent(next)}`)}>
            {signingUp ? "Sign in" : "Create an account"}
          </a>
        </p>
        <p className="auth-hint">Signed in per tab: open a second tab to play a second friend.</p>
      </form>
    </main>
  );
}

export function Logo() {
  return (
    <a className="logo" {...linkProps("/")}>
      <svg viewBox="0 0 32 32" width="28" height="28" aria-hidden="true">
        <rect width="32" height="32" rx="9" fill="var(--accent)" />
        <g fill="var(--accent-ink)">
          <circle cx="20.5" cy="11.5" r="3.6" opacity="0.6" />
          <path d="M13.5 25a7 7 0 0 1 14 0z" opacity="0.6" />
          <circle cx="12.5" cy="11.5" r="3.6" />
          <path d="M5.5 25a7 7 0 0 1 14 0z" />
        </g>
      </svg>
      <span>SquadUp</span>
    </a>
  );
}
