import { useState, type FormEvent } from "react";
import { api, ApiError, type SquadSummary, type SquadType } from "../api";
import { date, squadTypes } from "../format";
import { Dialog, ErrorNote, Spinner, usePoll } from "../components/ui";
import { TypeIcon } from "../components/TypeIcon";
import { linkProps, navigate } from "../router";

export function HomePage() {
  const { data: squads, error } = usePoll(api.mySquads, 10_000, []);
  const [creating, setCreating] = useState(false);

  const open = squads?.filter((s) => s.active && s.status !== "CLOSED") ?? [];
  const past = squads?.filter((s) => !s.active || s.status === "CLOSED") ?? [];

  return (
    <main className="page">
      <div className="page-head">
        <div>
          <h1>Your squads</h1>
          <p className="muted">Trips, events, a shared house or a group gift: one pot each.</p>
        </div>
        <button className="button button-primary" onClick={() => setCreating(true)}>
          <PlusIcon /> New squad
        </button>
      </div>

      {error ? <ErrorNote>{error instanceof ApiError ? error.message : "Could not load your squads"}</ErrorNote> : null}
      {!squads && !error && <Spinner label="Loading your squads" />}

      {squads && squads.length === 0 && (
        <section className="empty card">
          <h2>No squads yet</h2>
          <p className="muted">
            Start one for your next trip and share the invite link with your friends, or open an invite link someone sent you.
          </p>
          <button className="button button-primary" onClick={() => setCreating(true)}>
            Start a squad
          </button>
        </section>
      )}

      {open.length > 0 && (
        <div className="squad-grid">
          {open.map((squad) => (
            <SquadCard key={squad.id} squad={squad} />
          ))}
        </div>
      )}

      {past.length > 0 && (
        <>
          <h2 className="section-title">Past and closed</h2>
          <div className="squad-grid">
            {past.map((squad) => (
              <SquadCard key={squad.id} squad={squad} />
            ))}
          </div>
        </>
      )}

      {creating && <CreateSquadDialog onClose={() => setCreating(false)} />}
    </main>
  );
}

function SquadCard({ squad }: { squad: SquadSummary }) {
  const status = !squad.active ? "You left" : squad.status === "OPEN" ? null : squad.status === "CLOSING" ? "Closing" : "Closed";
  return (
    <a className={`card squad-card${status ? " squad-card-past" : ""}`} {...linkProps(`/squads/${squad.id}`)}>
      <TypeIcon type={squad.type} />
      <div className="squad-card-text">
        <h3>{squad.name}</h3>
        <p className="muted">
          {squadTypes[squad.type]} · {squad.memberCount} {squad.memberCount === 1 ? "member" : "members"}
          {squad.role === "LEAD" && " · You lead"}
        </p>
      </div>
      {status ? <span className="chip">{status}</span> : <span className="muted small">{date(squad.createdAt)}</span>}
    </a>
  );
}

function CreateSquadDialog({ onClose }: { onClose: () => void }) {
  const [name, setName] = useState("");
  const [type, setType] = useState<SquadType>("TRIP");
  const [deadline, setDeadline] = useState("");
  const [closesAt, setClosesAt] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent) {
    event.preventDefault();
    setBusy(true);
    setError("");
    try {
      const toIso = (value: string) => (value ? new Date(value).toISOString() : null);
      const squad = await api.createSquad(name.trim(), type, toIso(deadline), toIso(closesAt));
      navigate(`/squads/${squad.id}`);
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "Could not create the squad");
      setBusy(false);
    }
  }

  return (
    <Dialog title="Start a squad" onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <label className="field">
          <span>Name</span>
          <input value={name} onChange={(e) => setName(e.target.value)} placeholder="Ella trip" required autoFocus maxLength={80} />
        </label>
        <fieldset className="field">
          <legend>What is it for?</legend>
          <div className="type-picker">
            {(Object.keys(squadTypes) as SquadType[]).map((t) => (
              <label key={t} className={`type-option${t === type ? " selected" : ""}`}>
                <input type="radio" name="type" value={t} checked={t === type} onChange={() => setType(t)} />
                <TypeIcon type={t} />
                <span>{squadTypes[t]}</span>
              </label>
            ))}
          </div>
        </fieldset>
        <div className="field-row">
          <label className="field">
            <span>Top up by (optional)</span>
            <input type="datetime-local" value={deadline} onChange={(e) => setDeadline(e.target.value)} />
            <small>Friends get a reminder the day before</small>
          </label>
          <label className="field">
            <span>Plan ends (optional)</span>
            <input type="datetime-local" value={closesAt} onChange={(e) => setClosesAt(e.target.value)} />
            <small>Leftovers are refunded then</small>
          </label>
        </div>
        <ErrorNote>{error}</ErrorNote>
        <div className="dialog-actions">
          <button type="button" className="button" onClick={onClose}>
            Cancel
          </button>
          <button className="button button-primary" disabled={busy || !name.trim()}>
            {busy ? "Creating…" : "Create squad"}
          </button>
        </div>
      </form>
    </Dialog>
  );
}

export function PlusIcon() {
  return (
    <svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">
      <path d="M12 5v14M5 12h14" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" />
    </svg>
  );
}
