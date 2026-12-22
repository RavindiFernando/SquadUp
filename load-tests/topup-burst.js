// Design doc target: "10,000 top-ups per minute — every confirmed top-up credited exactly once."
//
// 50 squads of 20 members. Signed gateway webhooks arrive at a constant 170 per second for one minute
// (10,200 top-ups of Rs 1,000). One in ten is delivered twice, as real gateways sometimes do. Afterwards
// the number and total of credited top-ups must match exactly the number of distinct payments sent.
import { check } from 'k6';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';
import { textSummary } from 'https://jslib.k6.io/k6-summary/0.1.0/index.js';
import { balanced, ledgerCheck, ledgerHealthy, openWallet, reconcile, token, topupWebhook, uuid } from './lib.js';

const RATE = Number(__ENV.RATE || 170);
const DURATION = __ENV.DURATION || '60s';
const SQUADS = 50;
const MEMBERS = 20;
const AMOUNT_CENTS = 1_000 * 100;

const sent = new Counter('payments_sent');
const redeliveries = new Counter('webhook_redeliveries');
const credited = new Counter('topups_credited');
const creditedCents = new Counter('topup_cents_credited');

export const options = {
  scenarios: {
    burst: {
      executor: 'constant-arrival-rate', rate: RATE, timeUnit: '1s', duration: DURATION,
      preAllocatedVUs: 100, maxVUs: 500,
    },
  },
  thresholds: {
    checks: ['rate==1'],
    http_req_failed: ['rate==0'],
    dropped_iterations: ['count==0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const admin = token(uuid(), ['ADMIN']);
  const run = uuid().slice(0, 8);
  const squads = [];
  for (let s = 0; s < SQUADS; s++) {
    const id = uuid();
    const members = Array.from({ length: MEMBERS }, () => uuid());
    openWallet(admin, id, members);
    squads.push({ id, members });
  }
  return { admin, run, squads };
}

export default function (data) {
  const i = exec.scenario.iterationInTest;
  const squad = data.squads[i % SQUADS];
  const member = squad.members[Math.floor(i / SQUADS) % MEMBERS];
  const paymentId = `load-${data.run}-${i}`;

  const res = topupWebhook(paymentId, squad.id, member, AMOUNT_CENTS, { name: 'topup-webhook' });
  sent.add(1);
  check(res, { 'webhook accepted (204)': (r) => r.status === 204 });
  if (i % 10 === 0) {
    redeliveries.add(1);
    const again = topupWebhook(paymentId, squad.id, member, AMOUNT_CENTS, { name: 'topup-redelivery' });
    check(again, { 'redelivered webhook accepted (204)': (r) => r.status === 204 });
  }
}

// k6 cannot read its own counters in teardown, so teardown records what the Wallet credited and
// handleSummary compares that with the number of distinct payments sent.
export function teardown(data) {
  let count = 0;
  let cents = 0;
  let allBalanced = true;
  for (const squad of data.squads) {
    const r = reconcile(data.admin, squad.id);
    count += r.topupCount;
    cents += r.toppedUpCents;
    allBalanced = allBalanced && balanced(r);
  }
  credited.add(count);
  creditedCents.add(cents);
  const l = ledgerCheck(data.admin);
  console.log(`top-ups credited: ${count}, total Rs ${cents / 100}`);
  console.log(`ledger check: ${JSON.stringify(l)}`);
  check(null, {
    'every squad reconciles': () => allBalanced,
    'ledger invariants hold': () => ledgerHealthy(l),
  });
}

export function handleSummary(data) {
  const value = (name) => (data.metrics[name] ? data.metrics[name].values.count : 0);
  const paymentsSent = value('payments_sent');
  const ok = paymentsSent > 0
    && value('topups_credited') === paymentsSent
    && value('topup_cents_credited') === paymentsSent * AMOUNT_CENTS;
  const verdict = `\nEXACTLY-ONCE ${ok ? 'PASS' : 'FAIL'}: ${paymentsSent} distinct payments sent `
    + `(+${value('webhook_redeliveries')} redelivered), ${value('topups_credited')} top-ups credited, `
    + `Rs ${value('topup_cents_credited') / 100} credited\n`;
  return { stdout: textSummary(data, { indent: ' ', enableColors: false }) + verdict };
}
