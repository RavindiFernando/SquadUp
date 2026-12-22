import { useMemo, useState } from "react";
import { api, ApiError, type ActivityItem, type Member, type MemberBalance, type Squad, type Wallet } from "../api";
import { dateTime, day, money, refundStates, squadTypes, topupMethods } from "../format";
import { Avatar, Badge, Dialog, ErrorNote, Spinner, TypeIcon, usePoll, useToast } from "../components/ui";
import { TopUpDialog } from "../squad/TopUpDialog";
import { SpendDialog } from "../squad/SpendDialog";
import { linkProps, navigate } from "../router";
import { useSession } from "../session";

type Data = { squad: Squad; wallet: Wallet | null; activity: ActivityItem[] };
type Totals = { spent: number; refunded: number };

/**
 * One squad: the pool, each member's share and the activity. Polls every 2 seconds,
 * so a friend's payment, a gateway webhook or a Kafka event shows up without a refresh.
 */
export function SquadPage({ id }: { id: string }) {
  const me = useSession()!;
  const toast = useToast();
  const { data, error, reload } = usePoll<Data>(
    async () => {
      const squad = await api.squad(id);
      // The Wallet learns about a new squad (404) or a new member (403) from Kafka events a moment
      // after the Squad service; until then the page says it is catching up.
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

  const names = useMemo(() => new Map(data?.squad.members.map((m) => [m.userId, m.displayName]) ?? []), [data?.squad]);
  const totals = useMemo(() => {
    const map = new Map<string, Totals>();
    const get = (memberId: string) => map.get(memberId) ?? map.set(memberId, { spent: 0, refunded: 0 }).get(memberId)!;
    for (const item of data?.activity ?? []) {
      if (item.kind === "SPEND") Object.entries(item.shares ?? {}).forEach(([m, cents]) => (get(m).spent += cents));
      if (item.kind === "REFUND" && item.memberId && item.state !== "FAILED") get(item.memberId).refunded += item.amountCents;
    }
    return map;
  }, [data?.activity]);

  if (error && !data) {
    return (
      <main className="page page-narrow">
        <div className="card empty">
          <h1>Can't open this squad</h1>
          <p className="muted">{error instanceof ApiError ? error.message : "Something went wrong."}</p>
          <a className="button" {...linkProps("/")}>
            Back to your squads
          </a>
        </div>
      </main>
    );
  }
  if (!data) {
    return (
      <main className="page">
        <Spinner label="Opening the squad" />
      </main>
    );
  }

  const { squad, wallet, activity } = data;
  const isLead = squad.leadId === me.userId;
  const meMember = squad.members.find((m) => m.userId === me.userId);
  const iAmActive = meMember?.active ?? false;
  const balances = new Map(wallet?.members.map((b) => [b.memberId, b]) ?? []);
  const mine = balances.get(me.userId);
  const open = squad.status === "OPEN" && wallet?.status === "OPEN";
  const activeMembers = squad.members.filter((m) => m.active);
  const spentTotal = activity.filter((a) => a.kind === "SPEND").reduce((sum, a) => sum + a.amountCents, 0);
  const spends = activity.filter((a) => a.kind === "SPEND").length;

  const fundedCount = activeMembers.filter((m) => m.funded).length;
  const statusBadge =
    squad.status === "CLOSED" ? <Badge tone="red">Closed</Badge> : squad.status === "CLOSING" ? <Badge tone="amber">Closing</Badge> : <Badge tone="lime">Open</Badge>;

  return (
    <main className="page">
      <a className="back" {...linkProps("/")}>
        ← All squads
      </a>

      <section className="squad-hero">
        <div className="squad-hero-info">
          <div className="squad-hero-tags">
            <TypeIcon type={squad.type} />
            <span className="chip-light">{squadTypes[squad.type]}</span>
            {statusBadge}
          </div>
          <h1 className="squad-title">{squad.name}</h1>
          <p className="squad-meta">
            Led by {isLead ? "you" : (names.get(squad.leadId) ?? "someone")} · {activeMembers.length}{" "}
            {activeMembers.length === 1 ? "member" : "members"}
            {squad.topupDeadline && squad.status === "OPEN" && <> · top up by {day(squad.topupDeadline)}</>}
            {squad.closesAt && squad.status === "OPEN" && <> · ends {day(squad.closesAt)}</>}
          </p>
          <span className="avatar-stack">
            {activeMembers.slice(0, 6).map((m) => (
              <Avatar key={m.userId} name={m.displayName} id={m.userId} />
            ))}
            {activeMembers.length > 6 && <span className="avatar avatar-md av-more">+{activeMembers.length - 6}</span>}
          </span>
        </div>
        <div className="squad-hero-pool">
          <span className="label">In the pool</span>
          <span className="pool-amount">{money(wallet?.poolCents ?? 0)}</span>
          {open && iAmActive && (
            <div className="hero-actions">
              <button className="button button-lime" onClick={() => setDialog("topup")}>
                Top up
              </button>
              <button className="button button-on-dark" onClick={() => setDialog("spend")} disabled={!wallet?.poolCents}>
                Pay from the pool
              </button>
            </div>
          )}
        </div>
      </section>

      {!wallet && squad.status === "OPEN" && iAmActive && (
        <p className="notice">
          <Spinner /> The Wallet is catching up. The Squad service told it about this over Kafka; it takes a moment.
        </p>
      )}
      {squad.status === "CLOSING" && (
        <p className="notice">
          <Spinner /> Closing: the Wallet is refunding what's left of everyone's share.
        </p>
      )}
      {!iAmActive && <p className="notice">You left this squad and your leftover was refunded. The activity stays here for you.</p>}

      <section className="stats" aria-label="Balances">
        <div className="stat stat-lime">
          <span className="label">Your share</span>
          <span className="stat-value">{money(mine?.availableCents ?? 0)}</span>
          <span className="stat-note">
            {mine?.reservedCents ? `+ ${money(mine.reservedCents)} held for tickets` : `of ${money(meMember?.toppedUpCents ?? 0)} you paid in`}
          </span>
        </div>
        <div className="stat">
          <span className="label">Spent together</span>
          <span className="stat-value">{money(spentTotal)}</span>
          <span className="stat-note">
            {spends} {spends === 1 ? "payment" : "payments"}
          </span>
        </div>
        <div className="stat stat-mint">
          <span className="label">Paid in</span>
          <span className="stat-value">
            {fundedCount} <small>of {activeMembers.length}</small>
          </span>
          <span className="stat-note">{fundedCount === activeMembers.length ? "everyone has topped up" : "members have topped up"}</span>
        </div>
      </section>

      {isLead && squad.inviteLink && open && <InviteLink link={squad.inviteLink} />}

      <div className="columns">
        <section className="card panel">
          <header className="panel-head">
            <h2>Members</h2>
            <span className="count">{activeMembers.length}</span>
          </header>
          <MembersList
            members={squad.members}
            balances={balances}
            totals={totals}
            me={me.userId}
            showActions={isLead && open}
            leadId={squad.leadId}
            onRemove={(member) => setDialog({ remove: member })}
          />
        </section>

        <section className="card panel">
          <header className="panel-head">
            <h2>Activity</h2>
            {activity.length > 0 && <span className="count">{activity.length}</span>}
          </header>
          <ActivityFeed items={activity} names={names} me={me.userId} />
        </section>
      </div>

      {open && iAmActive && (
        <footer className="page-foot">
          {isLead ? (
            <button className="link-button link-danger" onClick={() => setDialog("close")}>
              Close the plan and refund everyone
            </button>
          ) : (
            <button className="link-button link-danger" onClick={() => setDialog("leave")}>
              Leave this squad
            </button>
          )}
        </footer>
      )}

      {dialog === "topup" && (
        <TopUpDialog
          squadId={squad.id}
          toppedUpCents={meMember?.toppedUpCents ?? 0}
          onClose={() => setDialog(null)}
          onPaid={(cents) => {
            setDialog(null);
            toast(`Paid ${money(cents)}. Your share goes up when the gateway confirms it.`);
            reload();
          }}
        />
      )}
      {dialog === "spend" && wallet && (
        <SpendDialog
          squadId={squad.id}
          members={activeMembers}
          balances={balances}
          me={me.userId}
          onClose={() => setDialog(null)}
          onPaid={(total, replayed) => {
            setDialog(null);
            toast(replayed ? "Already paid: that was a repeat of the same payment." : `Paid ${money(total)} from the pool`);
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
            toast("Closing. Everyone's leftover is being refunded.");
            reload();
          }}
        >
          <p>Nobody can top up or pay after this. Each member gets back what's left of their share:</p>
          <ul className="refund-preview">
            {activeMembers.map((m) => (
              <li key={m.userId}>
                <span>{m.userId === me.userId ? "You" : m.displayName}</span>
                <span className="num">{money(balances.get(m.userId)?.availableCents ?? 0)}</span>
              </li>
            ))}
          </ul>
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
            You'll get back <strong>{money(mine?.availableCents ?? 0)}</strong>, what's left of your share. You can't rejoin this
            squad afterwards.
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
            They get back <strong>{money(balances.get(dialog.remove.userId)?.availableCents ?? 0)}</strong>, what's left of their
            share, and won't be part of later payments.
          </p>
        </Confirm>
      )}
    </main>
  );
}

function InviteLink({ link }: { link: string }) {
  const toast = useToast();
  const [copied, setCopied] = useState(false);
  async function copy() {
    try {
      await navigator.clipboard.writeText(link);
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    } catch {
      toast("Couldn't copy. Select the link and copy it.", "error");
    }
  }
  return (
    <section className="invite-link">
      <div className="invite-link-text">
        <label htmlFor="invite-link">Invite your friends</label>
        <p className="muted small">Send the link on WhatsApp. Anyone with it can join, up to 20 people.</p>
      </div>
      <div className="invite-link-row">
        <input id="invite-link" readOnly value={link} onFocus={(e) => e.target.select()} />
        <button className="button button-primary" onClick={copy}>
          {copied ? "Copied" : "Copy link"}
        </button>
      </div>
    </section>
  );
}

function MembersList({
  members,
  balances,
  totals,
  me,
  leadId,
  showActions,
  onRemove,
}: {
  members: Member[];
  balances: Map<string, MemberBalance>;
  totals: Map<string, Totals>;
  me: string;
  leadId: string;
  showActions: boolean;
  onRemove: (member: Member) => void;
}) {
  const sum = { in: 0, spent: 0, refunded: 0, left: 0 };
  members.forEach((m) => {
    sum.in += m.toppedUpCents;
    sum.spent += totals.get(m.userId)?.spent ?? 0;
    sum.refunded += totals.get(m.userId)?.refunded ?? 0;
    sum.left += balances.get(m.userId)?.availableCents ?? 0;
  });

  return (
    <>
      <ul className="members">
        {members.map((member) => {
          const t = totals.get(member.userId) ?? { spent: 0, refunded: 0 };
          const left = balances.get(member.userId)?.availableCents ?? 0;
          const used = member.toppedUpCents ? Math.min(100, Math.round((left / member.toppedUpCents) * 100)) : 0;
          return (
            <li key={member.userId} className={member.active ? "member" : "member member-gone"}>
              <Avatar name={member.displayName} id={member.userId} />
              <div className="member-main">
                <div className="member-line">
                  <span className="member-name">
                    {member.displayName}
                    {member.userId === me && <span className="muted"> (you)</span>}
                  </span>
                  {member.userId === leadId && <Badge tone="lime">Lead</Badge>}
                  {!member.active && <Badge>Left</Badge>}
                  {member.active && !member.funded && <Badge tone="amber">Hasn't paid in</Badge>}
                </div>
                <div className="bar" title={`${money(left)} left of ${money(member.toppedUpCents)}`}>
                  <span style={{ width: `${used}%` }} />
                </div>
                <div className="member-sub">
                  <span className="num">Paid in {money(member.toppedUpCents)}</span>
                  <span className="num">spent {money(t.spent)}</span>
                  {t.refunded > 0 && <span className="num">refunded {money(t.refunded)}</span>}
                  {showActions && member.active && member.userId !== leadId && (
                    <button className="link-button link-danger member-remove" onClick={() => onRemove(member)}>
                      Remove
                    </button>
                  )}
                </div>
              </div>
              <div className="member-amount">
                <span className="member-left num">{money(left)}</span>
                <span className="muted small">left</span>
              </div>
            </li>
          );
        })}
      </ul>
      <dl className="totals">
        <div>
          <dt>Paid in</dt>
          <dd className="num">{money(sum.in)}</dd>
        </div>
        <div>
          <dt>Spent</dt>
          <dd className="num">{money(sum.spent)}</dd>
        </div>
        {sum.refunded > 0 && (
          <div>
            <dt>Refunded</dt>
            <dd className="num">{money(sum.refunded)}</dd>
          </div>
        )}
        <div>
          <dt>Left</dt>
          <dd className="num strong">{money(sum.left)}</dd>
        </div>
      </dl>
    </>
  );
}

const refundTone = { REQUESTED: "amber", SENT: "amber", CONFIRMED: "blue", FAILED: "red" } as const;

/** Newest first: top-ups add to the pool; payments and refunds take from it (a failed refund takes nothing). */
function ActivityFeed({ items, names, me }: { items: ActivityItem[]; names: Map<string, string>; me: string }) {
  const who = (id: string | null) => (id === me ? "you" : (id && names.get(id)) || "someone");
  const Who = (id: string | null) => {
    const name = who(id);
    return name.charAt(0).toUpperCase() + name.slice(1);
  };

  if (items.length === 0) {
    return (
      <div className="feed-empty">
        <p>No activity yet.</p>
        <p className="muted">Top-ups, payments and refunds show up here as they happen.</p>
      </div>
    );
  }

  return (
    <ul className="feed">
      {items.map((item) => {
        const incoming = item.kind === "TOPUP";
        const failed = item.kind === "REFUND" && item.state === "FAILED";
        const shares = Object.entries(item.shares ?? {});
        return (
          <li key={`${item.kind}-${item.id}`} className="feed-item">
            <span className={`feed-icon feed-${item.kind.toLowerCase()}`} aria-hidden="true">
              {item.kind === "TOPUP" ? "↓" : item.kind === "SPEND" ? "↑" : "↩"}
            </span>
            <div className="feed-main">
              {item.kind === "TOPUP" && (
                <>
                  <span className="feed-title">{Who(item.memberId)} topped up</span>
                  <span className="feed-sub">
                    {topupMethods[item.detail as keyof typeof topupMethods] ?? item.detail} · {dateTime(item.at)}
                  </span>
                </>
              )}
              {item.kind === "SPEND" && (
                <>
                  <span className="feed-title">{item.detail || "Payment"}</span>
                  <span className="feed-sub">
                    Paid by {who(item.memberId)} · {dateTime(item.at)}
                  </span>
                  <span className="shares">
                    {shares.map(([m, cents]) => (
                      <span key={m} className="share">
                        {Who(m)} <span className="num">{money(cents)}</span>
                      </span>
                    ))}
                  </span>
                </>
              )}
              {item.kind === "REFUND" && (
                <>
                  <span className="feed-title">
                    Refund to {who(item.memberId)} {item.state && <Badge tone={refundTone[item.state]}>{refundStates[item.state]}</Badge>}
                  </span>
                  <span className="feed-sub">
                    To the card or account {item.memberId === me ? "you" : "they"} paid with · {dateTime(item.at)}
                  </span>
                </>
              )}
            </div>
            <span className={`feed-amount num${incoming ? " in" : ""}${failed ? " struck" : ""}`}>
              {incoming ? "+" : "−"}
              {money(item.amountCents)}
            </span>
          </li>
        );
      })}
    </ul>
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
      <div className="form">
        {children}
        <ErrorNote>{error}</ErrorNote>
        <div className="form-actions">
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
