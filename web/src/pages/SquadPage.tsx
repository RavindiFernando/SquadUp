import { useMemo, useState } from "react";
import { api, ApiError, type ActivityItem, type Member, type MemberBalance, type Squad, type Wallet } from "../api";
import { dateTime, day, figures, money, passbookNo, refundStates, squadTypes, statementDay, statementTime, topupMethods } from "../format";
import { Dialog, ErrorNote, Spinner, Stamp, usePoll, useToast } from "../components/ui";
import { TopUpDialog } from "../squad/TopUpDialog";
import { SpendDialog } from "../squad/SpendDialog";
import { linkProps, navigate } from "../router";
import { useSession } from "../session";

type Data = { squad: Squad; wallet: Wallet | null; activity: ActivityItem[] };
type Totals = { spent: number; refunded: number };

/**
 * One squad's passbook: the pool, each member's account and the statement. Polls every 2 seconds,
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
        <div className="sheet empty">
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
        <Spinner label="Opening the passbook" />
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

  return (
    <main className="page">
      <a className="back" {...linkProps("/")}>
        ← All squads
      </a>

      <header className="passbook-head">
        <div>
          <p className="kicker mono">
            No. {passbookNo(squad.id)} · {squadTypes[squad.type]}
          </p>
          <h1 className="passbook-title">{squad.name}</h1>
          <p className="muted">
            Led by {isLead ? "you" : (names.get(squad.leadId) ?? "someone")} · {activeMembers.length}{" "}
            {activeMembers.length === 1 ? "member" : "members"}
            {squad.topupDeadline && squad.status === "OPEN" && <> · top up by {day(squad.topupDeadline)}</>}
            {squad.closesAt && squad.status === "OPEN" && <> · ends {day(squad.closesAt)}</>}
          </p>
        </div>
        {squad.status === "CLOSED" && <Stamp tone="red">Closed</Stamp>}
        {squad.status === "CLOSING" && <Stamp tone="amber">Closing</Stamp>}
      </header>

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
      {!iAmActive && <p className="notice">You left this squad and your leftover was refunded. The statement stays here for you.</p>}

      <section className="summary" aria-label="Balances">
        <div className="summary-figure summary-main">
          <span className="label">In the pool</span>
          <span className="amount-xl">{money(wallet?.poolCents ?? 0)}</span>
        </div>
        <div className="summary-figure">
          <span className="label">Your share</span>
          <span className="amount-lg">{money(mine?.availableCents ?? 0)}</span>
          {!!mine?.reservedCents && <span className="muted small">+ {money(mine.reservedCents)} held for tickets</span>}
        </div>
        <div className="summary-figure">
          <span className="label">Spent together</span>
          <span className="amount-lg">{money(spentTotal)}</span>
        </div>
        {open && iAmActive && (
          <div className="summary-actions">
            <button className="button button-primary" onClick={() => setDialog("topup")}>
              Top up
            </button>
            <button className="button" onClick={() => setDialog("spend")} disabled={!wallet?.poolCents}>
              Pay from the pool
            </button>
          </div>
        )}
      </section>

      {isLead && squad.inviteLink && <InviteLink link={squad.inviteLink} />}

      <section className="block">
        <h2 className="block-title">Members</h2>
        <MembersTable
          members={squad.members}
          balances={balances}
          totals={totals}
          me={me.userId}
          showActions={isLead && open}
          leadId={squad.leadId}
          onRemove={(member) => setDialog({ remove: member })}
        />
      </section>

      <section className="block">
        <h2 className="block-title">Statement</h2>
        <Statement items={activity} names={names} me={me.userId} />
      </section>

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
                <span className="mono">{money(balances.get(m.userId)?.availableCents ?? 0)}</span>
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
      <label htmlFor="invite-link">Invite link</label>
      <div className="invite-link-row">
        <input id="invite-link" readOnly value={link} onFocus={(e) => e.target.select()} />
        <button className="button" onClick={copy}>
          {copied ? "Copied" : "Copy"}
        </button>
      </div>
      <p className="muted small">Send it on WhatsApp. Anyone with it can join, up to 20 people.</p>
    </section>
  );
}

function MembersTable({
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
  const anyRefunds = [...totals.values()].some((t) => t.refunded > 0);
  const sum = { in: 0, spent: 0, refunded: 0, left: 0 };
  members.forEach((m) => {
    sum.in += m.toppedUpCents;
    sum.spent += totals.get(m.userId)?.spent ?? 0;
    sum.refunded += totals.get(m.userId)?.refunded ?? 0;
    sum.left += balances.get(m.userId)?.availableCents ?? 0;
  });

  return (
    <table className="ledger members-table">
      <thead>
        <tr>
          <th scope="col">Member</th>
          <th scope="col" className="num hide-sm">
            Paid in
          </th>
          <th scope="col" className="num hide-sm">
            Spent
          </th>
          {anyRefunds && (
            <th scope="col" className="num hide-sm">
              Refunded
            </th>
          )}
          <th scope="col" className="num">
            Left
          </th>
          {showActions && (
            <th scope="col" className="actions-col">
              <span className="visually-hidden">Actions</span>
            </th>
          )}
        </tr>
      </thead>
      <tbody>
        {members.map((member) => {
          const t = totals.get(member.userId) ?? { spent: 0, refunded: 0 };
          const left = balances.get(member.userId)?.availableCents ?? 0;
          return (
            <tr key={member.userId} className={member.active ? "" : "row-gone"}>
              <th scope="row">
                <span className="member-name">
                  {member.displayName}
                  {member.userId === me && <span className="muted"> (you)</span>}
                </span>
                <span className="member-notes">
                  {member.userId === leadId && <span>lead</span>}
                  {!member.active && <span>left the squad</span>}
                  {member.active && !member.funded && <span className="note-warn">hasn't paid in</span>}
                  <span className="show-sm mono">
                    in {figures(member.toppedUpCents)} · spent {figures(t.spent)}
                  </span>
                </span>
              </th>
              <td className="num mono hide-sm">{figures(member.toppedUpCents)}</td>
              <td className="num mono hide-sm">{figures(t.spent)}</td>
              {anyRefunds && <td className="num mono hide-sm">{figures(t.refunded)}</td>}
              <td className="num mono strong">{figures(left)}</td>
              {showActions && (
                <td className="actions-col">
                  {member.active && member.userId !== leadId && (
                    <button className="link-button" onClick={() => onRemove(member)}>
                      Remove
                    </button>
                  )}
                </td>
              )}
            </tr>
          );
        })}
      </tbody>
      <tfoot>
        <tr>
          <th scope="row">Total</th>
          <td className="num mono hide-sm">{figures(sum.in)}</td>
          <td className="num mono hide-sm">{figures(sum.spent)}</td>
          {anyRefunds && <td className="num mono hide-sm">{figures(sum.refunded)}</td>}
          <td className="num mono strong">{figures(sum.left)}</td>
          {showActions && <td />}
        </tr>
      </tfoot>
    </table>
  );
}

const refundTone = { REQUESTED: "amber", SENT: "amber", CONFIRMED: "blue", FAILED: "red" } as const;

/**
 * The statement, oldest first like a passbook, with the pool's running balance. Top-ups are money
 * in; payments and refunds are money out (a failed refund goes back to the member, so it moves nothing).
 */
function Statement({ items, names, me }: { items: ActivityItem[]; names: Map<string, string>; me: string }) {
  const who = (id: string | null) => (id === me ? "you" : (id && names.get(id)) || "someone");
  const rows = [...items].reverse();
  const complete = items.length < 100; // the API returns the last 100 lines; a running balance needs them all
  let balance = 0;

  if (rows.length === 0) {
    return <p className="statement-empty muted">No entries yet. Top-ups, payments and refunds are written here as they happen.</p>;
  }

  return (
    <table className="ledger statement">
      <thead>
        <tr>
          <th scope="col" className="hide-sm">
            Date
          </th>
          <th scope="col">Particulars</th>
          <th scope="col" className="num hide-sm">
            Out
          </th>
          <th scope="col" className="num hide-sm">
            In
          </th>
          <th scope="col" className="num show-sm-cell">
            Amount
          </th>
          {complete && (
            <th scope="col" className="num hide-sm">
              Balance
            </th>
          )}
        </tr>
      </thead>
      <tbody>
        {rows.map((item) => {
          const incoming = item.kind === "TOPUP";
          const moves = !(item.kind === "REFUND" && item.state === "FAILED");
          if (moves) balance += incoming ? item.amountCents : -item.amountCents;
          const shares = Object.entries(item.shares ?? {});
          return (
            <tr key={`${item.kind}-${item.id}`}>
              <td className="mono date-cell hide-sm" title={dateTime(item.at)}>
                {statementDay(item.at)}
                <span className="muted"> {statementTime(item.at)}</span>
              </td>
              <td>
                {item.kind === "TOPUP" && (
                  <>
                    <span className="particular">Top-up by {who(item.memberId)}</span>
                    <span className="sub">{topupMethods[item.detail as keyof typeof topupMethods] ?? item.detail}</span>
                  </>
                )}
                {item.kind === "SPEND" && (
                  <>
                    <span className="particular">{item.detail || "Payment"}</span>
                    <span className="sub">
                      paid by {who(item.memberId)} · shares{" "}
                      {shares.map(([m, cents], i) => (
                        <span key={m} className="share">
                          {i > 0 && ", "}
                          {who(m)} <span className="mono">{figures(cents)}</span>
                        </span>
                      ))}
                    </span>
                  </>
                )}
                {item.kind === "REFUND" && (
                  <>
                    <span className="particular">
                      Refund to {who(item.memberId)}{" "}
                      {item.state && <Stamp tone={refundTone[item.state]}>{refundStates[item.state]}</Stamp>}
                    </span>
                    <span className="sub">
                      back to the card or account {item.memberId === me ? "you" : "they"} paid with
                    </span>
                  </>
                )}
                <span className="sub show-sm mono">
                  {statementDay(item.at)} {statementTime(item.at)}
                </span>
              </td>
              <td className="num mono hide-sm">
                {incoming ? "" : <span className={moves ? "" : "struck"}>{figures(item.amountCents)}</span>}
              </td>
              <td className="num mono hide-sm in">{incoming ? figures(item.amountCents) : ""}</td>
              <td className={`num mono show-sm-cell${incoming ? " in" : ""}`}>
                {incoming ? "+" : "−"}
                {figures(item.amountCents)}
              </td>
              {complete && <td className="num mono hide-sm muted">{figures(balance)}</td>}
            </tr>
          );
        })}
      </tbody>
    </table>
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
