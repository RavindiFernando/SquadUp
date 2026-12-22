// Design doc target: "1,000 simultaneous spends on one squad's pool — no balance below zero; ledger sums to zero."
//
// One squad of 20 members, Rs 200,000 each (Rs 4,000,000 pool). 200 virtual users fire 1,000 spends at
// once, each tagging 1–5 random members for Rs 500–10,000. Demand (about Rs 5,250,000) is more than the
// pool, so members run dry mid-rush and later spends must be refused (422): the race is real. Every tenth accepted spend is retried with the same
// Idempotency-Key and must return the same transaction, not a second charge.
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { WALLET, balanced, json, ledgerCheck, ledgerHealthy, openWallet, reconcile, token, topupWebhook, uuid } from './lib.js';

const MEMBERS = 20;
const TOPUP_CENTS = 200_000 * 100; // the per-member cap

const accepted = new Counter('spends_accepted');
const refused = new Counter('spends_refused_insufficient_funds');
const acceptedCents = new Counter('spent_cents');

export const options = {
  scenarios: {
    rush: { executor: 'shared-iterations', vus: 200, iterations: 1000, maxDuration: '3m' },
  },
  thresholds: {
    checks: ['rate==1'],
    http_req_failed: ['rate==0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

http.setResponseCallback(http.expectedStatuses(200, 201, 204, 422));

export function setup() {
  const admin = token(uuid(), ['ADMIN']);
  const squad = uuid();
  const members = Array.from({ length: MEMBERS }, () => uuid());
  openWallet(admin, squad, members);
  members.forEach((m, i) => {
    const res = topupWebhook(`load-spend-${squad}-${i}`, squad, m, TOPUP_CENTS);
    if (res.status !== 204) throw new Error(`top-up failed: ${res.status}`);
  });
  return { admin, squad, members, tokens: members.map((m) => token(m)) };
}

export default function (data) {
  const size = 1 + Math.floor(Math.random() * 5);
  const picked = [...data.members].sort(() => Math.random() - 0.5).slice(0, size);
  const cents = (500 + Math.floor(Math.random() * 9_500)) * 100;
  const caller = data.tokens[data.members.indexOf(picked[0])];
  const body = JSON.stringify({ merchantId: uuid(), totalCents: cents, method: 'EQUAL', members: picked });
  const params = Object.assign(json(caller, { 'Idempotency-Key': uuid() }), { tags: { name: 'spend' } });

  const res = http.post(`${WALLET}/api/wallets/${data.squad}/spends`, body, params);
  check(res, { 'spend is accepted (200) or refused for funds (422)': (r) => r.status === 200 || r.status === 422 });
  if (res.status === 422) {
    refused.add(1);
    return;
  }
  accepted.add(1);
  acceptedCents.add(cents);

  if (Math.random() < 0.1) {
    params.tags = { name: 'spend-retry' };
    const retry = http.post(`${WALLET}/api/wallets/${data.squad}/spends`, body, params);
    check(retry, {
      'a retry with the same key returns the first result': (r) =>
        r.status === 200 && r.json('transactionId') === res.json('transactionId') && r.json('replayed') === true,
    });
  }
}

export function teardown(data) {
  const r = reconcile(data.admin, data.squad);
  const l = ledgerCheck(data.admin);
  console.log(`reconciliation: ${JSON.stringify(r)}`);
  console.log(`ledger check:   ${JSON.stringify(l)}`);
  check(r, {
    'no member balance below zero': (x) => x.negativeBalances === 0,
    'pool + spent + refunded = topped up': balanced,
    'exactly Rs 4,000,000 topped up': (x) => x.toppedUpCents === MEMBERS * TOPUP_CENTS && x.topupCount === MEMBERS,
  });
  check(l, { 'ledger invariants hold (sum zero, no negative or drifted balance)': ledgerHealthy });
}
