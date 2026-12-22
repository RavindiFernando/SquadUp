#!/usr/bin/env bash
# Runs both load tests against a running Wallet service and saves the summaries in load-tests/results/.
# Start first:  docker compose up -d  &&  java -jar wallet-service/target/wallet-service-0.1.0-SNAPSHOT.jar
set -euo pipefail
cd "$(dirname "$0")"
WALLET_URL="${WALLET_URL:-http://localhost:8082}"

if ! curl -sf "$WALLET_URL/actuator/health" >/dev/null; then
  echo "The Wallet service is not reachable at $WALLET_URL" >&2
  exit 1
fi

mkdir -p results
status=0
for test in spend-rush topup-burst; do
  echo "=== $test ==="
  k6 run --quiet -e WALLET_URL="$WALLET_URL" "$test.js" 2>&1 | tee "results/$test.txt" || status=1
done
if grep -q 'EXACTLY-ONCE FAIL' results/topup-burst.txt; then status=1; fi
exit $status
