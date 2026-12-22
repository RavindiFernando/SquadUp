import { useState, type FormEvent } from "react";
import { api, ApiError, type TopupIntent, type TopupMethod } from "../api";
import { money, parseRupees, topupMethods } from "../format";
import { Dialog, ErrorNote } from "../components/ui";

const CAP_CENTS = 200_000 * 100; // the Wallet enforces it; shown here so nobody is surprised
const QUICK = [5_000, 10_000, 20_000];

/**
 * Step 1 asks the Wallet for a top-up (it checks the cap and opens a payment at the gateway).
 * Step 2 is the gateway's checkout: paying makes the mock gateway send its
 * signed webhook, and the Wallet credits the share only then.
 */
export function TopUpDialog({
  squadId,
  toppedUpCents,
  onClose,
  onPaid,
}: {
  squadId: string;
  toppedUpCents: number;
  onClose: () => void;
  onPaid: (cents: number) => void;
}) {
  const [amount, setAmount] = useState("");
  const [method, setMethod] = useState<TopupMethod>("LANKAQR");
  const [intent, setIntent] = useState<TopupIntent | null>(null);
  const [paid, setPaid] = useState(false);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const cents = parseRupees(amount);
  const room = Math.max(0, CAP_CENTS - toppedUpCents);

  async function start(event: FormEvent) {
    event.preventDefault();
    if (!cents) return;
    setBusy(true);
    setError("");
    try {
      setIntent(await api.startTopup(squadId, cents, method));
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "Could not start the top-up");
    } finally {
      setBusy(false);
    }
  }

  async function pay() {
    setBusy(true);
    setError("");
    try {
      await api.mockPay(intent!.paymentId);
      setPaid(true);
      setTimeout(() => onPaid(intent!.amountCents), 900);
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "The payment did not go through");
      setBusy(false);
    }
  }

  if (intent) {
    return (
      <Dialog title="Checkout" onClose={onClose}>
        <div className="checkout">
          <div className="checkout-head">
            <span className="checkout-brand">
              <span className="lock" aria-hidden="true">
                <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round">
                  <rect x="5" y="11" width="14" height="9" rx="2" />
                  <path d="M8 11V8a4 4 0 0 1 8 0v3" />
                </svg>
              </span>
              Mock gateway
            </span>
            <span className="checkout-id">{intent.paymentId.slice(0, 13)}…</span>
          </div>
          <div className="checkout-amount">
            <span className="label">You pay</span>
            <span className="checkout-total num">{money(intent.amountCents)}</span>
          </div>
          <dl className="checkout-lines">
            <div>
              <dt>Pay to</dt>
              <dd>SquadUp pool</dd>
            </div>
            <div>
              <dt>Method</dt>
              <dd>{topupMethods[method]}</dd>
            </div>
          </dl>
          {method === "LANKAQR" && <FakeQr seed={intent.paymentId} />}
          {paid && (
            <div className="paid-check" role="status">
              <span className="paid-tick" aria-hidden="true">
                <svg viewBox="0 0 24 24" width="30" height="30" fill="none" stroke="currentColor" strokeWidth="2.6" strokeLinecap="round" strokeLinejoin="round">
                  <path d="m5 12.5 4.5 4.5L19 7.5" />
                </svg>
              </span>
              <strong>Paid</strong>
              <span>Waiting for the gateway to confirm…</span>
            </div>
          )}
          <p className="checkout-note">
            A stand-in for the bank's or card network's page; no real money moves. Paying sends the Wallet a signed webhook,
            and your share is credited only when it arrives.
          </p>
        </div>
        <ErrorNote>{error}</ErrorNote>
        <div className="form-actions">
          <button className="button" onClick={onClose} disabled={busy}>
            Cancel
          </button>
          <button className="button button-primary" onClick={pay} disabled={busy}>
            {paid ? "Paid" : busy ? "Paying…" : `Pay ${money(intent.amountCents)}`}
          </button>
        </div>
      </Dialog>
    );
  }

  return (
    <Dialog title="Top up your share" onClose={onClose}>
      <form className="form" onSubmit={start}>
        <label className="field">
          <span>Amount</span>
          <div className="money-input">
            <span>Rs</span>
            <input inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} placeholder="0.00" autoFocus />
          </div>
          <small>
            {toppedUpCents === 0
              ? "Up to Rs 200,000 a person for this plan."
              : `You can add up to ${money(room)} more (the limit is Rs 200,000 a person).`}
          </small>
        </label>
        <div className="quick">
          {QUICK.map((rs) => (
            <button type="button" key={rs} className="quick-amount" onClick={() => setAmount(rs.toLocaleString("en-LK"))}>
              {money(rs * 100)}
            </button>
          ))}
        </div>
        <fieldset className="field">
          <legend>Pay with</legend>
          <div className="options" role="radiogroup">
            {(Object.keys(topupMethods) as TopupMethod[]).map((m) => (
              <label key={m} className={m === method ? "option selected" : "option"}>
                <input type="radio" name="method" checked={m === method} onChange={() => setMethod(m)} />
                {topupMethods[m]}
              </label>
            ))}
          </div>
        </fieldset>
        <ErrorNote>{error || (amount && !cents ? "Enter an amount in rupees, like 10,000 or 2,500.50" : "")}</ErrorNote>
        <div className="form-actions">
          <button type="button" className="button" onClick={onClose}>
            Cancel
          </button>
          <button className="button button-primary" disabled={busy || !cents}>
            {busy ? "Starting…" : cents ? `Continue to pay ${money(cents)}` : "Continue"}
          </button>
        </div>
      </form>
    </Dialog>
  );
}

/** A decorative QR-like grid derived from the payment ID: the mock gateway has no real QR. */
function FakeQr({ seed }: { seed: string }) {
  const size = 21;
  let state = 0;
  for (const ch of seed) state = (state * 33 + ch.charCodeAt(0)) >>> 0;
  const cells: boolean[] = [];
  for (let i = 0; i < size * size; i++) {
    state = (state * 1664525 + 1013904223) >>> 0;
    cells.push((state >>> 16) % 2 === 0);
  }
  const corners = [
    [0, 0],
    [size - 7, 0],
    [0, size - 7],
  ];
  // The three corner squares: dark ring, light ring, dark centre.
  const corner = (x: number, y: number) => {
    const found = corners.find(([cx, cy]) => x >= cx && x < cx + 7 && y >= cy && y < cy + 7);
    if (!found) return null;
    const ring = Math.max(Math.abs(x - found[0] - 3), Math.abs(y - found[1] - 3));
    return ring !== 2;
  };
  return (
    <svg className="fake-qr" viewBox={`-1 -1 ${size + 2} ${size + 2}`} role="img" aria-label="Example QR code">
      <rect x="-1" y="-1" width={size + 2} height={size + 2} fill="#fff" />
      {cells.map((on, i) => {
        const x = i % size;
        const y = Math.floor(i / size);
        const c = corner(x, y);
        return (c ?? on) ? <rect key={i} x={x} y={y} width="1" height="1" fill="#0d1f18" /> : null;
      })}
    </svg>
  );
}
