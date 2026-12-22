import { useState, type FormEvent } from "react";
import { api, ApiError } from "../api";
import { ErrorNote } from "../components/ui";
import { linkProps, navigate, query } from "../router";
import { signIn } from "../session";

/** Sign-in and sign-up, laid out as a passbook: the cover on the left, the first page on the right. */
export function AuthPage({ mode }: { mode: "signin" | "signup" }) {
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [name, setName] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const next = query("next") ?? "/";
  const signingUp = mode === "signup";
  const invited = next.startsWith("/join/");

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
      <section className="cover" aria-label="SquadUp">
        <div className="cover-frame">
          <p className="cover-kicker">Group passbook</p>
          <h1 className="cover-title">SquadUp</h1>
          <p className="cover-line">
            Everyone pays in first. Spend from one pot. Each person is charged only for what they were part of, and
            whatever is left comes back to them.
          </p>
          <p className="cover-foot">Trips · Events · Shared houses · Gifts</p>
        </div>
      </section>

      <section className="auth-page">
        <form className="auth-form" onSubmit={submit}>
          <h2>{signingUp ? "Open your account" : "Sign in"}</h2>
          <p className="muted">
            {invited
              ? "You've been invited to a squad. Sign in or create an account to see it."
              : signingUp
                ? "Takes a few seconds. No card needed until you top up."
                : "Welcome back."}
          </p>

          {signingUp && (
            <label className="field">
              <span>Your name</span>
              <input value={name} onChange={(e) => setName(e.target.value)} autoComplete="name" required />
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
            {signingUp ? "Already have an account?" : "New here?"}{" "}
            <a {...linkProps(next === "/" ? other : `${other}?next=${encodeURIComponent(next)}`)}>
              {signingUp ? "Sign in" : "Create an account"}
            </a>
          </p>
        </form>
        <p className="auth-note">Each browser tab keeps its own sign-in, so a second tab can be a second friend.</p>
      </section>
    </main>
  );
}
