import { useState, type FormEvent } from "react";
import { api, ApiError, type SquadSummary, type SquadType } from "../api";
import { date, squadTypes } from "../format";
import { Badge, Dialog, ErrorNote, Spinner, TypeIcon, usePoll } from "../components/ui";
import { linkProps, navigate } from "../router";
import { useSession } from "../session";

export function HomePage() {
  const me = useSession()!;
  const { data: squads, error } = usePoll(api.mySquads, 10_000, []);
  const [creating, setCreating] = useState(false);

  const current = squads?.filter((s) => s.active && s.status !== "CLOSED") ?? [];
  const past = squads?.filter((s) => !s.active || s.status === "CLOSED") ?? [];
  const first = me.displayName.split(" ")[0];

  return (
    <main className="page">
      <header className="page-head">
        <div>
          <p className="eyebrow">Hi {first}</p>
          <h1>Your squads</h1>
          <p className="muted">One pool per plan. Top up your share, pay together, get the rest back.</p>
        </div>
        <button className="button button-primary" onClick={() => setCreating(true)}>
          <Plus /> Start a squad
        </button>
      </header>

      {error ? <ErrorNote>{error instanceof ApiError ? error.message : "Could not load your squads"}</ErrorNote> : null}
      {!squads && !error && <Spinner label="Loading your squads" />}

      {squads && squads.length === 0 && (
        <section className="empty-hero">
          <div>
            <h2>No squads yet</h2>
            <p>
              Start one for your next trip and send the invite link to your friends. If someone sent you a link, open it and
              you'll land here with the squad.
            </p>
            <button className="button button-lime" onClick={() => setCreating(true)}>
              <Plus /> Start a squad
            </button>
          </div>
          <div className="empty-icons" aria-hidden="true">
            {(Object.keys(squadTypes) as SquadType[]).map((t) => (
              <TypeIcon key={t} type={t} />
            ))}
          </div>
        </section>
      )}

      {current.length > 0 && (
        <SquadGrid squads={current}>
          <li>
            <button className="squad-card squad-card-new" onClick={() => setCreating(true)}>
              <span className="new-plus">
                <Plus />
              </span>
              <span>Start a new squad</span>
            </button>
          </li>
        </SquadGrid>
      )}

      {past.length > 0 && (
        <>
          <h2 className="section-label">Closed and left</h2>
          <SquadGrid squads={past} />
        </>
      )}

      {creating && <CreateSquadDialog onClose={() => setCreating(false)} />}
    </main>
  );
}

function Plus() {
  return (
    <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
      <path d="M12 5v14M5 12h14" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" />
    </svg>
  );
}

function SquadGrid({ squads, children }: { squads: SquadSummary[]; children?: React.ReactNode }) {
  return (
    <ul className="squad-grid">
      {squads.map((squad) => {
        const status = !squad.active ? "Left" : squad.status === "CLOSING" ? "Closing" : squad.status === "CLOSED" ? "Closed" : "Open";
        const tone = status === "Open" ? "green" : status === "Closing" ? "amber" : "neutral";
        return (
          <li key={squad.id}>
            <a className="squad-card" {...linkProps(`/squads/${squad.id}`)}>
              <span className="squad-card-top">
                <TypeIcon type={squad.type} />
                <Badge tone={tone}>{status}</Badge>
              </span>
              <span className="squad-card-name">{squad.name}</span>
              <span className="squad-card-meta">
                {squadTypes[squad.type]} · {squad.memberCount} {squad.memberCount === 1 ? "member" : "members"}
              </span>
              <span className="squad-card-foot">
                <span>{squad.role === "LEAD" ? "You lead" : "Member"} · since {date(squad.createdAt)}</span>
                <span className="go" aria-hidden="true">
                  →
                </span>
              </span>
            </a>
          </li>
        );
      })}
      {children}
    </ul>
  );
}

/** Dates are picked as days; the plan's deadlines fall at the end of that day, local time. */
function endOfDay(day: string): string | null {
  return day ? new Date(`${day}T23:59:00`).toISOString() : null;
}

function CreateSquadDialog({ onClose }: { onClose: () => void }) {
  const [name, setName] = useState("");
  const [type, setType] = useState<SquadType>("TRIP");
  const [deadline, setDeadline] = useState("");
  const [closesAt, setClosesAt] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const today = new Date().toLocaleDateString("en-CA"); // YYYY-MM-DD, local

  async function submit(event: FormEvent) {
    event.preventDefault();
    setBusy(true);
    setError("");
    try {
      const squad = await api.createSquad(name.trim(), type, endOfDay(deadline), endOfDay(closesAt));
      navigate(`/squads/${squad.id}`);
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "Could not create the squad");
      setBusy(false);
    }
  }

  return (
    <Dialog title="Start a squad" onClose={onClose}>
      <form onSubmit={submit} className="form">
        <label className="field">
          <span>Name</span>
          <input value={name} onChange={(e) => setName(e.target.value)} placeholder="Ella, long weekend" required autoFocus maxLength={80} />
        </label>

        <fieldset className="field">
          <legend>Kind</legend>
          <div className="options options-types" role="radiogroup">
            {(Object.keys(squadTypes) as SquadType[]).map((t) => (
              <label key={t} className={t === type ? "option selected" : "option"}>
                <input type="radio" name="type" value={t} checked={t === type} onChange={() => setType(t)} />
                <TypeIcon type={t} />
                {squadTypes[t]}
              </label>
            ))}
          </div>
        </fieldset>

        <label className="field">
          <span>
            Top up by <em className="optional">optional</em>
          </span>
          <input type="date" value={deadline} min={today} max={closesAt || undefined} onChange={(e) => setDeadline(e.target.value)} />
          <small>Members who haven't paid in get a reminder the day before.</small>
        </label>

        <label className="field">
          <span>
            Plan ends <em className="optional">optional</em>
          </span>
          <input type="date" value={closesAt} min={deadline || today} onChange={(e) => setClosesAt(e.target.value)} />
          <small>The squad closes that night and everyone's leftover is refunded.</small>
        </label>

        <ErrorNote>{error}</ErrorNote>
        <div className="form-actions">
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
