#!/usr/bin/env bash
# Event Ledger — local demo script (bash / Git Bash / macOS / Linux)
# Prerequisites: both services running (mvn spring-boot:run or docker compose up)
#
# Usage:  chmod +x demo.sh && ./demo.sh

set -euo pipefail

GW="http://localhost:8000"
ACCT="http://localhost:8001"
API_KEY="internal-secret-key"
ACCOUNT="acc-demo"

CYAN='\033[0;36m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
GRAY='\033[0;90m'
NC='\033[0m'

step() { echo; echo -e "${GRAY}─────────────────────────────────────────────${NC}"; echo -e " ${CYAN}$1${NC}"; echo -e "${GRAY}─────────────────────────────────────────────${NC}"; }

# ── 1. Obtain JWT ───────────────────────────────────────────────────────────────
step "1. Obtain JWT from POST /auth/token"
TOKEN=$(curl -sf -X POST "$GW/auth/token" \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"admin123"}' \
  | sed 's/.*"token":"\([^"]*\)".*/\1/')
echo -e "${GREEN}Token (truncated): ${TOKEN:0:40}...${NC}"

AUTH="Authorization: Bearer $TOKEN"

# ── 2. Submit events ────────────────────────────────────────────────────────────
submit() {
  local id=$1 type=$2 amount=$3 ts=$4 note=$5
  step "2. POST /events — $note"
  resp=$(curl -sf -X POST "$GW/events" \
    -H "$AUTH" -H "Content-Type: application/json" \
    -d "{\"eventId\":\"$id\",\"accountId\":\"$ACCOUNT\",\"type\":\"$type\",
         \"amount\":$amount,\"currency\":\"USD\",\"eventTimestamp\":\"$ts\",
         \"metadata\":{\"note\":\"$note\"}}")
  status=$(echo "$resp" | sed 's/.*"status":"\([^"]*\)".*/\1/')
  echo -e "${GREEN}HTTP 201  eventId=$id  type=$type  amount=$amount  status=$status${NC}"
}

submit "evt-demo-001" "CREDIT" "1000.00" "2024-01-15T09:00:00Z" "Initial deposit"
submit "evt-demo-002" "CREDIT" "500.00"  "2024-01-15T10:00:00Z" "Bonus credit"
submit "evt-demo-003" "DEBIT"  "200.00"  "2024-01-16T14:00:00Z" "Grocery purchase"
submit "evt-demo-004" "DEBIT"  "75.50"   "2024-01-17T11:30:00Z" "Subscription"
submit "evt-demo-005" "CREDIT" "25.00"   "2024-01-18T16:00:00Z" "Cashback"
submit "evt-demo-006" "CREDIT" "300.00"  "2024-01-10T08:00:00Z" "Out-of-order (older timestamp, submitted last)"

# ── 3. Duplicate submission ─────────────────────────────────────────────────────
step "3. POST /events — Duplicate of evt-demo-001 (idempotency check)"
dup=$(curl -sf -X POST "$GW/events" \
  -H "$AUTH" -H "Content-Type: application/json" \
  -d '{"eventId":"evt-demo-001","accountId":"acc-demo","type":"DEBIT",
       "amount":9999.00,"currency":"USD","eventTimestamp":"2024-01-15T09:00:00Z"}')
dup_type=$(echo "$dup" | sed 's/.*"type":"\([^"]*\)".*/\1/')
dup_amt=$(echo "$dup"  | sed 's/.*"amount":\([0-9.]*\).*/\1/')
echo -e "${YELLOW}HTTP 200 (duplicate)  type=$dup_type  amount=$dup_amt  — original data preserved${NC}"

# ── 4. Get single event ─────────────────────────────────────────────────────────
step "4. GET /events/evt-demo-003"
curl -sf "$GW/events/evt-demo-003" -H "$AUTH" | python3 -m json.tool

# ── 5. List events (paginated, chronological order) ─────────────────────────────
step "5. GET /events?account=$ACCOUNT&page=0&size=10"
list=$(curl -sf "$GW/events?account=$ACCOUNT&page=0&size=10" -H "$AUTH")
total=$(echo "$list" | sed 's/.*"totalElements":\([0-9]*\).*/\1/')
pages=$(echo "$list" | sed 's/.*"totalPages":\([0-9]*\).*/\1/')
echo -e "${GREEN}totalElements: $total   totalPages: $pages${NC}"
echo -e "${GREEN}Events in chronological order:${NC}"
echo "$list" | python3 -c "
import json, sys
data = json.load(sys.stdin)
for e in data['content']:
    print(f\"  {e['eventTimestamp']}  {e['type']:<6}  \${e['amount']}  ({e['eventId']})\")
"

# ── 6. Account balance ──────────────────────────────────────────────────────────
step "6. GET /accounts/$ACCOUNT/balance  (Account Service direct)"
curl -sf "$ACCT/accounts/$ACCOUNT/balance" \
  -H "X-Internal-Api-Key: $API_KEY" | python3 -m json.tool

# ── 7. Account summary ──────────────────────────────────────────────────────────
step "7. GET /accounts/$ACCOUNT  (Account Service summary)"
curl -sf "$ACCT/accounts/$ACCOUNT" \
  -H "X-Internal-Api-Key: $API_KEY" | python3 -m json.tool

# ── 8. Custom metric ────────────────────────────────────────────────────────────
step "8. GET /actuator/metrics/events.submitted  (custom metric)"
new_count=$(curl -sf "$GW/actuator/metrics/events.submitted?tag=outcome:new" \
  -H "$AUTH" | sed 's/.*"value":\([0-9.]*\).*/\1/')
dup_count=$(curl -sf "$GW/actuator/metrics/events.submitted?tag=outcome:duplicate" \
  -H "$AUTH" | sed 's/.*"value":\([0-9.]*\).*/\1/')
echo -e "${GREEN}events.submitted{outcome=new}       : $new_count${NC}"
echo -e "${GREEN}events.submitted{outcome=duplicate} : $dup_count${NC}"

# ── 9. Health check ─────────────────────────────────────────────────────────────
step "9. GET /actuator/health  (both services)"
gw_status=$(curl -sf "$GW/actuator/health" \
  | python3 -c "import json,sys; d=json.load(sys.stdin); print(d['status'], '| db:', d['components']['db']['status'])")
echo -e "${GREEN}Gateway  : $gw_status${NC}"

acct_status=$(curl -sf "$ACCT/actuator/health" \
  -H "X-Internal-Api-Key: $API_KEY" \
  | python3 -c "import json,sys; d=json.load(sys.stdin); print(d['status'], '| db:', d['components']['db']['status'])")
echo -e "${GREEN}Account  : $acct_status${NC}"

echo
echo -e "${CYAN}Demo complete.${NC}"
