import { useState, type FormEvent } from "react";
import { api, ApiError } from "../api";
import { Avatar, ErrorNote, LogoMark, TypeIcon } from "../components/ui";
import { linkProps, navigate, query } from "../router";
import { signIn } from "../session";

/** Sign-in and sign-up: what SquadUp does on the left, the form on the right. */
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
      <section className="hero" aria-label="SquadUp">
        <div className="hero-brand">
          <LogoMark size={36} />
          <span>SquadUp</span>
        </div>

        <div className="hero-copy">
          <p className="hero-pill">
            <span className="dot" /> A shared wallet for friends
          </p>
          <h1>
            Plan together.
            <br />
            Pay <mark>together.</mark>
          </h1>
          <p className="hero-line">
            Everyone tops up first and you spend from one pool. Each person pays only for what they were part of, and
            whatever is left goes back to them.
          </p>
        </div>

        <div className="hero-preview" aria-hidden="true">
          <div className="preview-card preview-pool">
            <div className="preview-top">
              <span className="preview-icon">
                <TypeIcon type="TRIP" />
              </span>
              <div>
                <strong>Ella, long weekend</strong>
                <small>Trip · 5 friends</small>
              </div>
            </div>
            <small className="preview-label">In the pool</small>
            <span className="preview-amount">Rs 120,000</span>
            <div className="preview-bar">
              <span style={{ width: "80%" }} />
            </div>
            <div className="preview-foot">
              <span className="avatar-stack">
                <Avatar name="Amaya" id="a" size="sm" />
                <Avatar name="Kasun" id="kasun" size="sm" />
                <Avatar name="Nethmi" id="n1" size="sm" />
                <Avatar name="Sahan" id="sahan" size="sm" />
              </span>
              <small>4 of 5 paid in</small>
            </div>
          </div>
          <div className="preview-card preview-topup">
            <span className="preview-arrow">↓</span>
            <div>
              <strong>Kasun topped up</strong>
              <small>LankaQR · just now</small>
            </div>
            <span className="preview-plus">+Rs 20,000</span>
          </div>
          <div className="preview-card preview-spend">
            <div>
              <strong>Villa deposit</strong>
              <small>Split 5 ways · Rs 9,000 each</small>
            </div>
            <span>−Rs 45,000</span>
          </div>
        </div>

        <dl className="hero-stats">
          <div>
            <dt>20</dt>
            <dd>friends in a squad</dd>
          </div>
          <div>
            <dt>Rs 200k</dt>
            <dd>top-up limit each</dd>
          </div>
          <div>
            <dt>100%</dt>
            <dd>of leftovers refunded</dd>
          </div>
        </dl>
      </section>

      <section className="auth-page">
        <form className="auth-form" onSubmit={submit}>
          <h2>{signingUp ? "Create your account" : "Welcome back"}</h2>
          <p className="muted">
            {invited
              ? "You've been invited to a squad. Sign in or create an account to see it."
              : signingUp
                ? "Takes a few seconds. No card needed until you top up."
                : "Sign in to see your squads."}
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
