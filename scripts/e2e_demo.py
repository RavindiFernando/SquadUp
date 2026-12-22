"""End-to-end demo across both services. Needs: docker compose up -d, then both services running.

Signs up two friends, creates a squad, joins by invite link, tops up through the mock gateway,
spends from the pool, closes the plan, and waits for the refunds to settle.

Run: python3 scripts/e2e_demo.py
"""
import json, time, uuid, urllib.request, urllib.error
S, W = "http://localhost:8081", "http://localhost:8082"
def call(method, url, body=None, token=None, headers=None):
    h = {"Content-Type": "application/json"}
    if token: h["Authorization"] = "Bearer " + token
    h.update(headers or {})
    req = urllib.request.Request(url, data=json.dumps(body).encode() if body is not None else None, headers=h, method=method)
    try:
        with urllib.request.urlopen(req) as r:
            raw = r.read(); return r.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        raw = e.read(); return e.code, (json.loads(raw) if raw else None)
def wait(fn, what, timeout=20):
    end = time.time() + timeout
    while time.time() < end:
        v = fn()
        if v: return v
        time.sleep(0.3)
    raise SystemExit("TIMEOUT waiting for " + what)

tag = uuid.uuid4().hex[:6]
_, amaya = call("POST", S + "/api/auth/signup", {"email": f"amaya-{tag}@example.com", "password": "long enough pw", "displayName": "Amaya"})
_, kasun = call("POST", S + "/api/auth/signup", {"email": f"kasun-{tag}@example.com", "password": "long enough pw", "displayName": "Kasun"})
st, squad = call("POST", S + "/api/squads", {"name": "Ella trip", "type": "TRIP"}, amaya["token"])
sid = squad["id"]; print("1. squad created:", st, sid)
wait(lambda: call("GET", f"{W}/api/wallets/{sid}", token=amaya["token"])[0] == 200, "wallet opened via squad.events")
print("2. wallet opened from SquadCreated event")
token = squad["inviteLink"].rsplit("/", 1)[1]
st, _ = call("POST", f"{S}/api/squads/join/{token}", token=kasun["token"]); print("3. Kasun joined:", st)
wait(lambda: len(call("GET", f"{W}/api/wallets/{sid}", token=amaya["token"])[1]["members"]) == 2, "member added in wallet")
for who, amt in ((amaya, 2_000_000), (kasun, 1_000_000)):
    st, intent = call("POST", f"{W}/api/wallets/{sid}/topups", {"amountCents": amt, "method": "LANKAQR"}, who["token"])
    call("POST", f"{W}/mock-gateway/payments/{intent['paymentId']}/pay")
st, big = call("POST", f"{W}/api/wallets/{sid}/topups", {"amountCents": 19_000_000, "method": "CARD"}, amaya["token"])
print("4. topped up Rs 20,000 + Rs 10,000; over-cap attempt ->", st, big["detail"])
st, spend = call("POST", f"{W}/api/wallets/{sid}/spends", {"merchantId": str(uuid.uuid4()), "totalCents": 1_500_000, "method": "EQUAL",
               "members": [amaya["userId"], kasun["userId"]], "description": "Villa deposit"}, amaya["token"], {"Idempotency-Key": "villa-1"})
print("5. spend Rs 15,000 for both:", st, spend["shares"])
st, view = call("GET", f"{W}/api/wallets/{sid}", token=kasun["token"]); print("   pool:", view["poolCents"], [(m["availableCents"]) for m in view["members"]])
funded = wait(lambda: all(m["funded"] for m in call("GET", f"{S}/api/squads/{sid}", token=amaya["token"])[1]["members"]), "funded flags from TopupCredited")
print("6. squad service sees both members funded (from ledger.transactions)")
st, closed = call("POST", f"{S}/api/squads/{sid}/close", token=amaya["token"]); print("7. lead closes:", st, closed["status"])
wait(lambda: call("GET", f"{S}/api/squads/{sid}", token=amaya["token"])[1]["status"] == "CLOSED", "WalletClosed -> squad CLOSED")
print("8. squad CLOSED after WalletClosed event")
refunds = wait(lambda: (lambda r: r if r and all(x["state"] == "CONFIRMED" for x in r) else None)(call("GET", f"{W}/api/wallets/{sid}/refunds", token=amaya["token"])[1]), "refunds confirmed", 30)
print("9. refunds confirmed by gateway webhook:", [(x["amountCents"], x["state"]) for x in refunds])
st, view = call("GET", f"{W}/api/wallets/{sid}", token=kasun["token"]); print("   final wallet:", view["status"], "pool", view["poolCents"])
