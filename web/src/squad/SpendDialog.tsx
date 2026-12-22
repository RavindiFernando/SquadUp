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
  me,
  onClose,
  onPaid,
}: {
  squadId: string;
  members: Member[];
  balances: Map<string, MemberBalance>;
  me: string;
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
  const nameOf = (id: string) => (id === me ? "You" : (members.find((m) => m.userId === id)?.displayName ?? "A member"));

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

  const assigned = [...shares.values()].reduce<number>((sum, v) => sum + (v ?? 0), 0);
  const badCustom = method === "CUSTOM" && [...shares.values()].some((v) => v === null);
  const remaining = method === "CUSTOM" && total ? total - assigned : 0;
  const ready =
    !!total && what.trim() !== "" && (method === "EQUAL" ? tagged.size > 0 : !badCustom && assigned > 0 && remaining === 0);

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
        setError(e.shortfalls.length ? "Not everyone has enough left for their share." : e.message);
        setShortfalls(e.shortfalls);
      } else {
        setError("The payment did not go through");
      }
      setBusy(false);
    }
  }

  return (
    <Dialog title="Pay from the pool" onClose={onClose} wide>
      <form className="form" onSubmit={submit}>
        <div className="field-pair">
          <label className="field">
            <span>What for</span>
            <input value={what} onChange={(e) => setWhat(e.target.value)} placeholder="Villa deposit" maxLength={120} autoFocus required />
          </label>
          <label className="field">
            <span>Total</span>
            <div className="money-input">
              <span>Rs</span>
              <input inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} placeholder="0.00" required />
            </div>
          </label>
        </div>

        <fieldset className="field">
          <legend>Split</legend>
          <div className="options" role="radiogroup">
            <label className={method === "EQUAL" ? "option selected" : "option"}>
              <input type="radio" name="split" checked={method === "EQUAL"} onChange={() => setMethod("EQUAL")} />
              Equally
            </label>
            <label className={method === "CUSTOM" ? "option selected" : "option"}>
              <input type="radio" name="split" checked={method === "CUSTOM"} onChange={() => setMethod("CUSTOM")} />
              By amount
            </label>
          </div>
        </fieldset>

        <table className="split-table">
          <thead>
            <tr>
              <th scope="col">{method === "EQUAL" ? "For" : "Who"}</th>
              <th scope="col" className="num">
                Has left
              </th>
              <th scope="col" className="num">
                Pays
              </th>
            </tr>
          </thead>
          <tbody>
            {members.map((member) => {
              const available = balances.get(member.userId)?.availableCents ?? 0;
              const share = shares.get(member.userId);
              const short = share != null && share > available;
              const included = method === "EQUAL" ? tagged.has(member.userId) : !!custom[member.userId];
              return (
                <tr key={member.userId} className={included ? "" : "row-off"}>
                  <th scope="row">
                    {method === "EQUAL" ? (
                      <label className="check">
                        <input type="checkbox" checked={tagged.has(member.userId)} onChange={() => toggle(member.userId)} />
                        <Avatar name={member.displayName} id={member.userId} size="sm" />
                        {nameOf(member.userId)}
                      </label>
                    ) : (
                      <span className="check">
                        <Avatar name={member.displayName} id={member.userId} size="sm" />
                        {nameOf(member.userId)}
                      </span>
                    )}
                  </th>
                  <td className={`num${short ? " text-danger" : " muted"}`}>{money(available)}</td>
                  <td className="num">
                    {method === "EQUAL" ? (
                      <span className={`strong${short ? " text-danger" : ""}`}>{share != null ? money(share) : "—"}</span>
                    ) : (
                      <input
                        className="share-input num"
                        inputMode="decimal"
                        value={custom[member.userId] ?? ""}
                        onChange={(e) => setCustom({ ...custom, [member.userId]: e.target.value })}
                        placeholder="0.00"
                        aria-label={`${member.displayName}'s share`}
                      />
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
          {method === "CUSTOM" && total ? (
            <tfoot>
              <tr>
                <th scope="row">{remaining === 0 ? "Adds up" : remaining > 0 ? "Still to assign" : "Over the total by"}</th>
                <td />
                <td className={`num strong${remaining === 0 ? "" : " text-danger"}`}>{money(Math.abs(remaining))}</td>
              </tr>
            </tfoot>
          ) : null}
        </table>

        {error && (
          <ErrorNote>
            {error}
            {shortfalls.length > 0 && (
              <ul className="shortfalls">
                {shortfalls.map((s) => (
                  <li key={s.memberId}>
                    {nameOf(s.memberId)} {s.memberId === me ? "need" : "needs"} to top up {money(s.neededCents)} more
                  </li>
                ))}
              </ul>
            )}
          </ErrorNote>
        )}

        <div className="form-actions">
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
