import { useMemo, useState } from "react";
import { api, ApiError, type ActivityItem, type Member, type MemberBalance, type Squad, type Wallet } from "../api";
import { ago, dateTime, money, refundStates, squadTypes, topupMethods } from "../format";
import { Avatar, Dialog, ErrorNote, Spinner, usePoll, useToast } from "../components/ui";
import { TypeIcon } from "../components/TypeIcon";
import { TopUpDialog } from "../squad/TopUpDialog";
import { SpendDialog } from "../squad/SpendDialog";
import { linkProps, navigate } from "../router";
import { useSession } from "../session";

type Data = { squad: Squad; wallet: Wallet | null; activity: ActivityItem[] };

/**
 * One squad: the pool, each member's share, and the statement. Polls every 2 seconds, so a friend's
 * spend in another tab, a gateway webhook or a Kafka event shows up without a refresh.
 */
export function SquadPage({ id }: { id: string }) {
  const me = useSession()!;
  const toast = useToast();
  const { data, error, reload } = usePoll<Data>(
    async () => {
      const squad = await api.squad(id);
      // The Wallet learns about a new squad (404) or a new member (403) from Kafka events a moment
      // after the Squad service; until then the page shows that it is catching up.
      const notYet = (e: unknown) => e instanceof ApiError && (e.status === 404 || e.status === 403);
      const [wallet, activity] = await Promise.all([
        api.wallet(id).catch((e) => (notYet(e) ? null : Promise.reject(e))),
        api.activity(id).catch((e) => (notYet(e) ? [] : Promise.reject(e))),
      ]);
      return { squad, wallet, activity };
    },
    2000,
    [id],
  );
  const [dialog, setDialog] = useState<null | "topup" | "spend" | "close" | "leave" | { remove: Member }>(null);

  const names = useMemo(() => {
    const map = new Map<string, string>();
    data?.squad.members.forEach((m) => map.set(m.userId, m.displayName));
    return map;
  }, [data?.squad]);

  if (error && !data) {
    return (
      <main className="page narrow">
        <section className="card empty">
          <h1>Can't open this squad</h1>
          <p className="muted">{error instanceof ApiError ? error.message : "Something went wrong."}</p>
          <a className="button" {...linkProps("/")}>
            Back to your squads
          </a>
        </section>
      </main>
    );
  }
  if (!data) return <main className="page"><Spinner label="Loading the squad" /></main>;

  const { squad, wallet, activity } = data;
  const isLead = squad.leadId === me.userId;
  const meMember = squad.members.find((m) => m.userId === me.userId);
  const iAmActive = meMember?.active ?? false;
  const balances = new Map(wallet?.members.map((b) => [b.memberId, b]) ?? []);
  const mine = balances.get(me.userId);
  const open = squad.status === "OPEN" && wallet?.status === "OPEN";
  const activeMembers = squad.members.filter((m) => m.active);
  const spentCents = activity.filter((a) => a.kind === "SPEND").reduce((sum, a) => sum + a.amountCents, 0);

  return (
    <main className="page">
      <a className="back-link" {...linkProps("/")}>
        ← Your squads
      </a>

      <header className="squad-head">
        <TypeIcon type={squad.type} />
        <div>
          <h1>{squad.name}</h1>
          <p className="muted">
            {squadTypes[squad.type]} · led by {names.get(squad.leadId) ?? "someone"}
            {squad.closesAt && squad.status === "OPEN" && <> · ends {dateTime(squad.closesAt)}</>}
          </p>
        </div>
        <StatusChip squad={squad} wallet={wallet} />
      </header>

      {!wallet && squad.status === "OPEN" && iAmActiveInSquad(squad, me.userId) && (
        <div className="notice">
          <Spinner /> The Wallet is catching up: the Squad service has told it about this over Kafka, which takes a moment.
        </div>
      )}
      {squad.status === "CLOSING" && (
        <div className="notice">
          <Spinner /> Closing the plan: the Wallet is refunding everyone's leftover share.
        </div>
      )}
      {!iAmActive && (
        <div className="notice">You left this squad. Your leftover share was refunded; you can still see the statement.</div>
      )}

      <div className="squad-layout">
        <div className="stack-lg">
          <section className="card pool-card">
            <div className="pool-figures">
              <div>
                <p className="label">In the pool</p>
                <p className="figure figure-xl">{money(wallet?.poolCents ?? 0)}</p>
              </div>
              <div>
                <p className="label">Your share</p>
                <p className="figure">{money(mine?.availableCents ?? 0)}</p>
                {!!mine?.reservedCents && <p className="muted small">+ {money(mine.reservedCents)} held for tickets</p>}
              </div>
              <div>
                <p className="label">Spent together</p>
                <p className="figure">{money(spentCents)}</p>
              </div>
            </div>
            {open && iAmActive && (
              <div className="pool-actions">
                <button className="button button-primary" onClick={() => setDialog("topup")}>
                  Top up
                </button>
                <button className="button" onClick={() => setDialog("spend")} disabled={!wallet?.poolCents}>
                  Pay from the pool
                </button>
              </div>
            )}
          </section>

          {isLead && squad.inviteLink && <InviteBox link={squad.inviteLink} />}

          <section className="card">
            <div className="card-head">
              <h2>Members</h2>
              <span className="muted small">{activeMembers.length} of 20</span>
            </div>
            <ul className="members">
              {squad.members.map((member) => (
                <MemberRow
                  key={member.userId}
                  member={member}
                  balance={balances.get(member.userId)}
                  isMe={member.userId === me.userId}
                  showActions={isLead && open}
                  canRemove={isLead && open && member.active && member.userId !== squad.leadId}
                  onRemove={() => setDialog({ remove: member })}
                />
              ))}
            </ul>
          </section>

          {open && iAmActive && (
            <div className="danger-zone">
              {isLead ? (
                <button className="button button-quiet" onClick={() => setDialog("close")}>
                  Close the plan and refund everyone
                </button>
              ) : (
                <button className="button button-quiet" onClick={() => setDialog("leave")}>
                  Leave this squad
                </button>
              )}
            </div>
          )}
        </div>

        <section className="card activity-card">
          <div className="card-head">
            <h2>Activity</h2>
            <span className="live-dot" title="Updates every 2 seconds">
              Live
            </span>
          </div>
          <Activity items={activity} names={names} me={me.userId} />
        </section>
      </div>

      {dialog === "topup" && (
        <TopUpDialog
          squadId={squad.id}
          toppedUpCents={meMember?.toppedUpCents ?? 0}
          onClose={() => setDialog(null)}
          onPaid={() => {
            setDialog(null);
            toast("Payment done. Your share updates when the gateway confirms it.");
            reload();
          }}
        />
      )}
      {dialog === "spend" && wallet && (
        <SpendDialog
          squadId={squad.id}
          members={activeMembers}
          balances={balances}
          onClose={() => setDialog(null)}
          onPaid={(total, replayed) => {
            setDialog(null);
            toast(replayed ? "Already paid: this was a repeat of the same payment." : `Paid ${money(total)} from the pool`);
            reload();
          }}
        />
      )}
      {dialog === "close" && (
        <Confirm
          title="Close the plan?"
          action="Close and refund"
          onClose={() => setDialog(null)}
          run={async () => {
            await api.close(squad.id);
            toast("Closing: everyone's leftover share is being refunded");
            reload();
          }}
        >
          <p>
            Nobody can top up or pay after this. Each member gets back what's left of their share:{" "}
            {activeMembers.map((m) => `${m.displayName} ${money(balances.get(m.userId)?.availableCents ?? 0)}`).join(", ")}.
          </p>
        </Confirm>
      )}
      {dialog === "leave" && (
        <Confirm
          title="Leave this squad?"
          action="Leave and get my refund"
          onClose={() => setDialog(null)}
          run={async () => {
            await api.leave(squad.id);
            toast(`You left. ${money(mine?.availableCents ?? 0)} is on its way back to you.`);
            navigate("/");
          }}
        >
          <p>
            You'll get back {money(mine?.availableCents ?? 0)}, what's left of your share. You can't rejoin this squad
            afterwards.
          </p>
        </Confirm>
      )}
      {dialog && typeof dialog === "object" && (
        <Confirm
          title={`Remove ${dialog.remove.displayName}?`}
          action="Remove and refund"
          onClose={() => setDialog(null)}
          run={async () => {
            await api.remove(squad.id, dialog.remove.userId);
            toast(`${dialog.remove.displayName} was removed and refunded`);
            reload();
          }}
        >
          <p>
            They'll get back what's left of their share ({money(balances.get(dialog.remove.userId)?.availableCents ?? 0)}) and
            won't be part of future spends.
          </p>
        </Confirm>
      )}
    </main>
  );
}

function iAmActiveInSquad(squad: Squad, me: string) {
  return squad.members.some((m) => m.userId === me && m.active);
}

function StatusChip({ squad, wallet }: { squad: Squad; wallet: Wallet | null }) {
  if (squad.status === "CLOSED") return <span className="chip">Closed</span>;
  if (squad.status === "CLOSING") return <span className="chip chip-warn">Closing</span>;
  if (!wallet) return <span className="chip">Starting</span>;
  return <span className="chip chip-ok">Open</span>;
}

function InviteBox({ link }: { link: string }) {
  const toast = useToast();
  const [copied, setCopied] = useState(false);
  async function copy() {
    try {
      await navigator.clipboard.writeText(link);
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    } catch {
      toast("Couldn't copy: select the link and copy it", "error");
    }
  }
  return (
    <section className="card invite-card">
      <div>
        <h2>Invite friends</h2>
        <p className="muted small">Send this link on WhatsApp. Anyone with it can join, up to 20 people.</p>
      </div>
      <div className="invite-row">
        <input readOnly value={link} onFocus={(e) => e.target.select()} aria-label="Invite link" />
        <button className="button" onClick={copy}>
          {copied ? "Copied" : "Copy"}
        </button>
      </div>
    </section>
  );
}

function MemberRow({
  member,
  balance,
  isMe,
  showActions,
  canRemove,
  onRemove,
}: {
  member: Member;
  balance: MemberBalance | undefined;
  isMe: boolean;
  showActions: boolean;
  canRemove: boolean;
  onRemove: () => void;
}) {
  const available = balance?.availableCents ?? 0;
  const putIn = member.toppedUpCents;
  const left = putIn > 0 ? Math.min(100, (available / putIn) * 100) : 0;
  return (
    <li className={`member${member.active ? "" : " member-gone"}`}>
      <Avatar name={member.displayName} id={member.userId} />
      <div className="member-main">
        <p className="member-name">
          {member.displayName}
          {isMe && <span className="muted"> (you)</span>}
          {member.role === "LEAD" && <span className="chip chip-small">Lead</span>}
          {!member.active && <span className="chip chip-small">Left</span>}
          {member.active && !member.funded && <span className="chip chip-small chip-warn">Not topped up</span>}
        </p>
        <div className="meter" aria-hidden="true">
          <span style={{ width: `${left}%` }} />
        </div>
        <p className="muted small">
          Put in {money(putIn)}
          {!!balance?.reservedCents && <> · {money(balance.reservedCents)} held</>}
        </p>
      </div>
      <div className="member-figure">
        <p className="figure-sm">{money(available)}</p>
        <p className="muted small">left</p>
      </div>
      {showActions && !canRemove && <span className="icon-spacer" />}
      {canRemove && (
        <button className="icon-button" aria-label={`Remove ${member.displayName}`} title="Remove" onClick={onRemove}>
          <svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">
            <path d="M6 6l12 12M18 6L6 18" stroke="currentColor" strokeWidth="2" strokeLinecap="round" />
          </svg>
        </button>
      )}
    </li>
  );
}

function Activity({ items, names, me }: { items: ActivityItem[]; names: Map<string, string>; me: string }) {
  const [open, setOpen] = useState<string | null>(null);
  if (items.length === 0) {
    return <p className="muted empty-activity">Nothing yet. Top-ups, payments and refunds will show up here.</p>;
  }
  const who = (id: string | null) => (id === me ? "You" : (id && names.get(id)) || "Someone");
  return (
    <ol className="activity">
      {items.map((item) => {
        const key = `${item.kind}-${item.id}`;
        if (item.kind === "TOPUP") {
          return (
            <li key={key} className="activity-item">
              <span className="activity-icon activity-in">+</span>
              <div className="activity-main">
                <p>
                  <strong>{who(item.memberId)}</strong> topped up
                </p>
                <p className="muted small" title={dateTime(item.at)}>
                  {topupMethods[item.detail as keyof typeof topupMethods] ?? item.detail} · {ago(item.at)}
                </p>
              </div>
              <span className="activity-amount amount-in">+{money(item.amountCents)}</span>
            </li>
          );
        }
        if (item.kind === "REFUND") {
          return (
            <li key={key} className="activity-item">
              <span className="activity-icon activity-back">↩</span>
              <div className="activity-main">
                <p>
                  Refund to <strong>{who(item.memberId)}</strong>
                </p>
                <p className="muted small" title={dateTime(item.at)}>
                  <span className={`state state-${item.state?.toLowerCase()}`}>{item.state ? refundStates[item.state] : ""}</span> ·{" "}
                  {ago(item.at)}
                </p>
              </div>
              <span className="activity-amount">{money(item.amountCents)}</span>
            </li>
          );
        }
        const shares = Object.entries(item.shares ?? {});
        const expanded = open === key;
        return (
          <li key={key} className="activity-item activity-spend">
            <span className="activity-icon activity-out">−</span>
            <button className="activity-main activity-toggle" onClick={() => setOpen(expanded ? null : key)} aria-expanded={expanded}>
              <p>
                <strong>{item.detail || "Payment"}</strong>
              </p>
              <p className="muted small" title={dateTime(item.at)}>
                {who(item.memberId)} paid for {shares.length} {shares.length === 1 ? "person" : "people"} · {ago(item.at)}
              </p>
              {expanded && (
                <ul className="shares">
                  {shares.map(([member, cents]) => (
                    <li key={member}>
                      <span>{who(member)}</span>
                      <span>{money(cents)}</span>
                    </li>
                  ))}
                </ul>
              )}
            </button>
            <span className="activity-amount amount-out">−{money(item.amountCents)}</span>
          </li>
        );
      })}
    </ol>
  );
}

function Confirm({
  title,
  action,
  children,
  onClose,
  run,
}: {
  title: string;
  action: string;
  children: React.ReactNode;
  onClose: () => void;
  run: () => Promise<void>;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  return (
    <Dialog title={title} onClose={onClose}>
      <div className="stack">
        {children}
        <ErrorNote>{error}</ErrorNote>
        <div className="dialog-actions">
          <button className="button" onClick={onClose}>
            Cancel
          </button>
          <button
            className="button button-danger"
            disabled={busy}
            onClick={async () => {
              setBusy(true);
              setError("");
              try {
                await run();
                onClose();
              } catch (e) {
                setError(e instanceof ApiError ? e.message : "Something went wrong");
                setBusy(false);
              }
            }}
          >
            {busy ? "Working…" : action}
          </button>
        </div>
      </div>
    </Dialog>
  );
}
