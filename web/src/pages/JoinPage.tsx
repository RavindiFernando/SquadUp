import { useState } from "react";
import { api, ApiError } from "../api";
import { squadTypes } from "../format";
import { ErrorNote, Spinner, TypeIcon, usePoll } from "../components/ui";
import { linkProps, navigate } from "../router";

/** Where an invite link lands: shows the squad, then joins it. */
export function JoinPage({ token }: { token: string }) {
  const { data: invite, error } = usePoll(() => api.invite(token), 60_000, [token]);
  const [joining, setJoining] = useState(false);
  const [joinError, setJoinError] = useState("");

  async function join() {
    setJoining(true);
    setJoinError("");
    try {
      const squad = await api.join(token);
      navigate(`/squads/${squad.id}`, { replace: true });
    } catch (e) {
      setJoinError(e instanceof ApiError ? e.message : "Could not join");
      setJoining(false);
    }
  }

  if (error) {
    return (
      <main className="page page-narrow">
        <div className="card empty">
          <h1>This invite doesn't work</h1>
          <p className="muted">{error instanceof ApiError ? error.message : "Ask your friend for a new link."}</p>
          <a className="button" {...linkProps("/")}>
            Back to your squads
          </a>
        </div>
      </main>
    );
  }
  if (!invite) {
    return (
      <main className="page page-narrow">
        <Spinner label="Opening the invite" />
      </main>
    );
  }

  const full = invite.memberCount >= invite.maxMembers;
  const closed = invite.status !== "OPEN";
  return (
    <main className="page page-narrow">
      <article className="card invite">
        <header className="invite-band">
          <TypeIcon type={invite.type} />
          <p className="invite-from">{invite.leadName ?? "A friend"} asks you to join</p>
          <h1 className="invite-name">{invite.name}</h1>
          <p className="invite-facts">
            <span className="chip-light">{squadTypes[invite.type]}</span>
            <span className="chip-light">
              {invite.memberCount} of {invite.maxMembers} spots taken
            </span>
          </p>
        </header>
        <div className="invite-body">
          <h2>How it works</h2>
          <ol className="steps">
            <li>
              <strong>Top up your share.</strong> Card, LankaQR or bank transfer.
            </li>
            <li>
              <strong>Pay together.</strong> Each payment comes out of the shares of the people it was for.
            </li>
            <li>
              <strong>Get the rest back.</strong> Whatever is left of yours is refunded when the plan ends.
            </li>
          </ol>
          <ErrorNote>{joinError}</ErrorNote>
          {invite.alreadyMember ? (
            <button className="button button-primary button-block" onClick={join}>
              You're in. Open the squad
            </button>
          ) : closed ? (
            <ErrorNote>This plan is closing, so it can't take new members.</ErrorNote>
          ) : full ? (
            <ErrorNote>This squad is full.</ErrorNote>
          ) : (
            <button className="button button-primary button-block" onClick={join} disabled={joining}>
              {joining ? "Joining…" : `Join ${invite.name}`}
            </button>
          )}
        </div>
      </article>
    </main>
  );
}
