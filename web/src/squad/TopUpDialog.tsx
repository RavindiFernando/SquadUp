import { useState, type FormEvent } from "react";
import { api, ApiError, type TopupIntent, type TopupMethod } from "../api";
import { money, parseRupees, topupMethods } from "../format";
import { Dialog, ErrorNote } from "../components/ui";

const CAP_CENTS = 200_000 * 100; // the Wallet enforces it; shown here so nobody is surprised
const QUICK = [5_000, 10_000, 20_000];

/**
 * Step 1 asks the Wallet for a top-up (it checks the cap and opens a payment at the gateway).
 * Step 2 plays the gateway's checkout page: paying makes the mock gateway send its signed webhook,
 * and the Wallet credits the share only then.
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
  onPaid: () => void;
}) {
  const [amount, setAmount] = useState("");
  const [method, setMethod] = useState<TopupMethod>("LANKAQR");
  const [intent, setIntent] = useState<TopupIntent | null>(null);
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
      onPaid();
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "The payment did not go through");
      setBusy(false);
    }
  }

  if (intent) {
    return (
      <Dialog title="Checkout" onClose={onClose}>
        <div className="checkout">
          <p className="checkout-badge">Mock payment gateway</p>
          <p className="muted">Paying SquadUp with {topupMethods[method]}</p>
          <p className="figure figure-xl">{money(intent.amountCents)}</p>
          {method === "LANKAQR" && <FakeQr seed={intent.paymentId} />}
          <p className="muted small checkout-note">
            This stands in for the bank's or card network's page. No real money moves. When you pay, the gateway sends the
            Wallet a signed webhook, and only then is your share credited.
          </p>
          <ErrorNote>{error}</ErrorNote>
          <button className="button button-primary button-block" onClick={pay} disabled={busy}>
            {busy ? "Paying…" : `Pay ${money(intent.amountCents)}`}
          </button>
          <button className="button button-quiet button-block" onClick={onClose} disabled={busy}>
            Cancel payment
          </button>
        </div>
      </Dialog>
    );
  }

  return (
    <Dialog title="Top up your share" onClose={onClose}>
      <form className="stack" onSubmit={start}>
        <label className="field">
          <span>Amount</span>
          <div className="money-input">
            <span>Rs</span>
            <input inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} placeholder="10,000" autoFocus />
          </div>
          <small>
            You can add up to {money(room)} more to this plan (Rs 200,000 per person).
          </small>
        </label>
        <div className="quick-amounts">
          {QUICK.map((rs) => (
            <button type="button" key={rs} className="chip-button" onClick={() => setAmount(rs.toLocaleString("en-LK"))}>
              {money(rs * 100)}
            </button>
          ))}
        </div>
        <fieldset className="field">
          <legend>Pay with</legend>
          <div className="segmented">
            {(Object.keys(topupMethods) as TopupMethod[]).map((m) => (
              <label key={m} className={m === method ? "selected" : ""}>
                <input type="radio" name="method" checked={m === method} onChange={() => setMethod(m)} />
                {topupMethods[m]}
              </label>
            ))}
          </div>
        </fieldset>
        <ErrorNote>{error || (amount && !cents ? "Enter an amount in rupees, like 10,000 or 2,500.50" : "")}</ErrorNote>
        <div className="dialog-actions">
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
  const finder = (x: number, y: number) =>
    [
      [0, 0],
      [size - 7, 0],
      [0, size - 7],
    ].some(([fx, fy]) => x >= fx && x < fx + 7 && y >= fy && y < fy + 7);
  // The three corner squares: dark ring, light ring, dark centre.
  const finderOn = (x: number, y: number) => {
    const [fx, fy] = x < 7 && y < 7 ? [0, 0] : x >= size - 7 ? [size - 7, 0] : [0, size - 7];
    const dx = x - fx;
    const dy = y - fy;
    const ring = Math.max(Math.abs(dx - 3), Math.abs(dy - 3));
    return ring !== 2;
  };
  return (
    <svg className="fake-qr" viewBox={`-1 -1 ${size + 2} ${size + 2}`} role="img" aria-label="Example QR code">
      <rect x="-1" y="-1" width={size + 2} height={size + 2} fill="#fff" />
      {cells.map((on, i) => {
        const x = i % size;
        const y = Math.floor(i / size);
        const filled = finder(x, y) ? finderOn(x, y) : on;
        return filled ? <rect key={i} x={x} y={y} width="1" height="1" fill="#111" /> : null;
      })}
    </svg>
  );
}
