import { useMemo, useState, type FormEvent } from "react";
import { api, ApiError, type Member, type MemberBalance, type Shortfall } from "../api";
import { money, parseRupees } from "../format";
import { Avatar, Dialog, ErrorNote } from "../components/ui";

/**
 * Pay a merchant from the pool. Each tagged member pays only their share, out of their own balance.
 * The idempotency key is fixed for the life of the dialog, so a double click or a retry after a
 * dropped connection charges once.
 */
export function SpendDialog({
  squadId,
  members,
  balances,
  onClose,
  onPaid,
}: {
  squadId: string;
  members: Member[];
  balances: Map<string, MemberBalance>;
  onClose: () => void;
  onPaid: (totalCents: number, replayed: boolean) => void;
}) {
  const [idempotencyKey] = useState(() => crypto.randomUUID());
  const [merchantId] = useState(() => crypto.randomUUID());
  const [what, setWhat] = useState("");
  const [amount, setAmount] = useState("");
  const [method, setMethod] = useState<"EQUAL" | "CUSTOM">("EQUAL");
  const [tagged, setTagged] = useState<Set<string>>(() => new Set(members.map((m) => m.userId)));
  const [custom, setCustom] = useState<Record<string, string>>({});
  const [error, setError] = useState("");
  const [shortfalls, setShortfalls] = useState<Shortfall[]>([]);
  const [busy, setBusy] = useState(false);

  const total = parseRupees(amount);
  const names = new Map(members.map((m) => [m.userId, m.displayName]));

  // What each person would pay: an even split (the Wallet spreads leftover cents fairly), or as typed.
  const shares = useMemo(() => {
    const result = new Map<string, number | null>();
    if (method === "EQUAL") {
      const people = members.filter((m) => tagged.has(m.userId));
      if (!total || people.length === 0) return result;
      const base = Math.floor(total / people.length);
      const extra = total % people.length;
      people.forEach((m, i) => result.set(m.userId, base + (i < extra ? 1 : 0)));
    } else {
      members.forEach((m) => {
        const typed = custom[m.userId];
        if (typed) result.set(m.userId, parseRupees(typed));
      });
    }
    return result;
  }, [method, members, tagged, total, custom]);

  const customSum = [...shares.values()].reduce<number>((sum, v) => sum + (v ?? 0), 0);
  const customBad = method === "CUSTOM" && [...shares.values()].some((v) => v === null);
  const remaining = method === "CUSTOM" && total ? total - customSum : 0;
  const ready =
    !!total &&
    what.trim() !== "" &&
    (method === "EQUAL" ? tagged.size > 0 : !customBad && customSum > 0 && remaining === 0);

  function toggle(id: string) {
    setTagged((current) => {
      const next = new Set(current);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (!ready || !total) return;
    setBusy(true);
    setError("");
    setShortfalls([]);
    try {
      const result = await api.spend(squadId, idempotencyKey, {
        merchantId,
        totalCents: total,
        method,
        description: what.trim(),
        ...(method === "EQUAL"
          ? { members: [...tagged] }
          : { amounts: Object.fromEntries([...shares].filter(([, v]) => v).map(([k, v]) => [k, v as number])) }),
      });
      onPaid(total, result.replayed);
    } catch (e) {
      if (e instanceof ApiError) {
        setError(e.shortfalls.length ? "Not everyone has enough left for their share:" : e.message);
        setShortfalls(e.shortfalls);
      } else {
        setError("The payment did not go through");
      }
      setBusy(false);
    }
  }

  return (
    <Dialog title="Pay from the pool" onClose={onClose} wide>
      <form className="stack" onSubmit={submit}>
        <div className="field-row">
          <label className="field">
            <span>What for</span>
            <input value={what} onChange={(e) => setWhat(e.target.value)} placeholder="Villa deposit" maxLength={120} autoFocus required />
          </label>
          <label className="field">
            <span>Total</span>
            <div className="money-input">
              <span>Rs</span>
              <input inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} placeholder="15,000" required />
            </div>
          </label>
        </div>

        <fieldset className="field">
          <legend>Split</legend>
          <div className="segmented">
            <label className={method === "EQUAL" ? "selected" : ""}>
              <input type="radio" name="split" checked={method === "EQUAL"} onChange={() => setMethod("EQUAL")} />
              Equally
            </label>
            <label className={method === "CUSTOM" ? "selected" : ""}>
              <input type="radio" name="split" checked={method === "CUSTOM"} onChange={() => setMethod("CUSTOM")} />
              By amount
            </label>
          </div>
        </fieldset>

        <ul className="split-list">
          {members.map((member) => {
            const available = balances.get(member.userId)?.availableCents ?? 0;
            const share = shares.get(member.userId);
            const short = share != null && share > available;
            const included = method === "EQUAL" ? tagged.has(member.userId) : !!custom[member.userId];
            return (
              <li key={member.userId} className={`split-row${included ? "" : " split-row-off"}`}>
                {method === "EQUAL" ? (
                  <input
                    type="checkbox"
                    checked={tagged.has(member.userId)}
                    onChange={() => toggle(member.userId)}
                    aria-label={`Include ${member.displayName}`}
                  />
                ) : null}
                <Avatar name={member.displayName} id={member.userId} size={30} />
                <div className="split-name">
                  <p>{member.displayName}</p>
                  <p className={`small ${short ? "text-danger" : "muted"}`}>{money(available)} left</p>
                </div>
                {method === "EQUAL" ? (
                  <span className={`split-share${short ? " text-danger" : ""}`}>{share != null ? money(share) : "—"}</span>
                ) : (
                  <div className="money-input money-input-sm">
                    <span>Rs</span>
                    <input
                      inputMode="decimal"
                      value={custom[member.userId] ?? ""}
                      onChange={(e) => setCustom({ ...custom, [member.userId]: e.target.value })}
                      placeholder="0"
                      aria-label={`${member.displayName}'s share`}
                    />
                  </div>
                )}
              </li>
            );
          })}
        </ul>

        {method === "CUSTOM" && total ? (
          <p className={`small ${remaining === 0 ? "muted" : "text-danger"}`}>
            {remaining === 0
              ? "The shares add up to the total."
              : remaining > 0
                ? `${money(remaining)} still to assign`
                : `${money(-remaining)} more than the total`}
          </p>
        ) : null}

        {error && (
          <ErrorNote>
            {error}
            {shortfalls.length > 0 && (
            <ul className="shortfalls">
              {shortfalls.map((s) => (
                <li key={s.memberId}>
                  {names.get(s.memberId) ?? "A member"} needs to top up {money(s.neededCents)} more
                </li>
              ))}
            </ul>
            )}
          </ErrorNote>
        )}

        <div className="dialog-actions">
          <button type="button" className="button" onClick={onClose}>
            Cancel
          </button>
          <button className="button button-primary" disabled={busy || !ready}>
            {busy ? "Paying…" : total ? `Pay ${money(total)}` : "Pay"}
          </button>
        </div>
      </form>
    </Dialog>
  );
}
