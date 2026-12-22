// Shared helpers for the SquadUp load tests: tokens, signed gateway webhooks and the admin checks.
import http from 'k6/http';
import crypto from 'k6/crypto';
import encoding from 'k6/encoding';

export const WALLET = __ENV.WALLET_URL || 'http://localhost:8082';
// Local-dev defaults from application.yml; pass the real values with -e when testing elsewhere.
const JWT_SECRET = __ENV.SQUADUP_JWT_SECRET || 'local-dev-jwt-secret-change-me-0123456789';
const WEBHOOK_SECRET = __ENV.SQUADUP_GATEWAY_WEBHOOK_SECRET || 'local-dev-secret';

export function uuid() {
  const b = new Uint8Array(crypto.randomBytes(16));
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

function base64url(base64) {
  return base64.replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/** An HS256 JWT like the Squad service issues: sub = user ID, roles claim. */
export function token(userId, roles = []) {
  const now = Math.floor(Date.now() / 1000);
  const header = encoding.b64encode(JSON.stringify({ alg: 'HS256', typ: 'JWT' }), 'rawurl');
  const claims = encoding.b64encode(
    JSON.stringify({ iss: 'squadup', sub: userId, iat: now, exp: now + 3600, name: 'load test', roles }), 'rawurl');
  const signature = base64url(crypto.hmac('sha256', JWT_SECRET, `${header}.${claims}`, 'base64'));
  return `${header}.${claims}.${signature}`;
}

export function json(tokenValue, extraHeaders = {}) {
  return { headers: Object.assign({ Authorization: `Bearer ${tokenValue}`, 'Content-Type': 'application/json' }, extraHeaders) };
}

/** Opens a squad wallet directly (in production the Squad service does this over Kafka). */
export function openWallet(adminToken, squadId, members) {
  const res = http.post(`${WALLET}/api/wallets/admin`,
    JSON.stringify({ squadId, leadId: members[0], members }), json(adminToken));
  if (res.status !== 201) {
    throw new Error(`could not open wallet ${squadId}: ${res.status} ${res.body}`);
  }
}

/** What the payment gateway sends when a member's top-up succeeds, signed with HMAC-SHA256. */
export function topupWebhook(paymentId, squadId, memberId, amountCents, tags = {}) {
  const body = JSON.stringify({ type: 'topup.succeeded', paymentId, squadId, memberId, method: 'CARD', amountCents });
  return http.post(`${WALLET}/api/gateway/webhooks`, body, {
    headers: { 'Content-Type': 'application/json', 'X-Gateway-Signature': crypto.hmac('sha256', WEBHOOK_SECRET, body, 'hex') },
    tags,
  });
}

export function reconcile(adminToken, squadId) {
  return http.get(`${WALLET}/api/wallets/admin/${squadId}/reconciliation`, json(adminToken)).json();
}

export function ledgerCheck(adminToken) {
  return http.get(`${WALLET}/api/wallets/admin/ledger-check`, json(adminToken)).json();
}

export function balanced(r) {
  return r.negativeBalances === 0
    && r.toppedUpCents === r.poolCents + r.spentCents + r.capturedCents + r.refundedCents;
}

export function ledgerHealthy(l) {
  return l.unbalancedTransactions === 0 && l.ledgerSumCents === 0 && l.negativeBalances === 0 && l.mismatchedBalances === 0;
}
