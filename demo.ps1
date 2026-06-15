# Event Ledger -- local demo script (PowerShell)
# Prerequisites: both services running  (mvn spring-boot:run  or  docker compose up)
# Usage:  .\demo.ps1

$GW      = "http://localhost:8000"
$ACCT    = "http://localhost:8001"
$API_KEY = "internal-secret-key"
$ACCOUNT = "acc-demo"

function Step($msg) {
    Write-Host ""
    Write-Host "---------------------------------------------" -ForegroundColor DarkGray
    Write-Host " $msg" -ForegroundColor Cyan
    Write-Host "---------------------------------------------" -ForegroundColor DarkGray
}

# ---------- 1. JWT token ---------------------------------------------------
Step "1. POST /auth/token -- obtain JWT"
$auth  = Invoke-RestMethod -Method Post -Uri "$GW/auth/token" `
             -ContentType "application/json" `
             -Body '{"username":"admin","password":"admin123"}'
$TOKEN = $auth.token.Trim()
Write-Host "  Token: $($TOKEN.Substring(0,40))..." -ForegroundColor Green

# ---------- 2. Submit six events ------------------------------------------
$bodies = @(
    '{"eventId":"evt-demo-001","accountId":"acc-demo","type":"CREDIT","amount":1000.00,"currency":"USD","eventTimestamp":"2024-01-15T09:00:00Z","metadata":{"note":"Initial deposit"}}'
    '{"eventId":"evt-demo-002","accountId":"acc-demo","type":"CREDIT","amount":500.00,"currency":"USD","eventTimestamp":"2024-01-15T10:00:00Z","metadata":{"note":"Bonus credit"}}'
    '{"eventId":"evt-demo-003","accountId":"acc-demo","type":"DEBIT","amount":200.00,"currency":"USD","eventTimestamp":"2024-01-16T14:00:00Z","metadata":{"note":"Grocery purchase"}}'
    '{"eventId":"evt-demo-004","accountId":"acc-demo","type":"DEBIT","amount":75.50,"currency":"USD","eventTimestamp":"2024-01-17T11:30:00Z","metadata":{"note":"Subscription"}}'
    '{"eventId":"evt-demo-005","accountId":"acc-demo","type":"CREDIT","amount":25.00,"currency":"USD","eventTimestamp":"2024-01-18T16:00:00Z","metadata":{"note":"Cashback"}}'
    '{"eventId":"evt-demo-006","accountId":"acc-demo","type":"CREDIT","amount":300.00,"currency":"USD","eventTimestamp":"2024-01-10T08:00:00Z","metadata":{"note":"Out-of-order: older timestamp submitted last"}}'
)

foreach ($body in $bodies) {
    Step "2. POST /events"
    $r = Invoke-RestMethod -Method Post -Uri "$GW/events" `
             -Headers @{ Authorization = "Bearer $TOKEN" } `
             -ContentType "application/json" `
             -Body $body
    Write-Host "  HTTP 201  eventId=$($r.eventId)  type=$($r.type)  amount=$($r.amount)  status=$($r.status)" -ForegroundColor Green
}

# ---------- 3. Duplicate --------------------------------------------------
Step "3. POST /events -- Duplicate of evt-demo-001 (idempotency check)"
$dup = Invoke-RestMethod -Method Post -Uri "$GW/events" `
           -Headers @{ Authorization = "Bearer $TOKEN" } `
           -ContentType "application/json" `
           -Body '{"eventId":"evt-demo-001","accountId":"acc-demo","type":"DEBIT","amount":9999.00,"currency":"USD","eventTimestamp":"2024-01-15T09:00:00Z"}'
Write-Host "  HTTP 200 (duplicate)  type=$($dup.type)  amount=$($dup.amount)  -- original CREDIT/1000 preserved" -ForegroundColor Yellow

# ---------- 4. Get single event -------------------------------------------
Step "4. GET /events/evt-demo-003"
$single = Invoke-RestMethod -Method Get -Uri "$GW/events/evt-demo-003" `
              -Headers @{ Authorization = "Bearer $TOKEN" }
Write-Host ($single | ConvertTo-Json -Depth 5) -ForegroundColor White

# ---------- 5. List events (paginated, chronological) ----------------------
Step "5. GET /events?account=$ACCOUNT&page=0&size=10"
$page = Invoke-RestMethod -Method Get -Uri "$GW/events?account=$ACCOUNT&page=0&size=10" `
            -Headers @{ Authorization = "Bearer $TOKEN" }
Write-Host "  totalElements : $($page.totalElements)" -ForegroundColor Green
Write-Host "  totalPages    : $($page.totalPages)"    -ForegroundColor Green
Write-Host "  Chronological order (eventTimestamp ASC):" -ForegroundColor Green
foreach ($e in $page.content) {
    Write-Host ("    {0}  {1,-6}  `${2,-8}  {3}" -f $e.eventTimestamp, $e.type, $e.amount, $e.eventId) -ForegroundColor White
}

# ---------- 6. Balance ----------------------------------------------------
Step "6. GET /accounts/$ACCOUNT/balance  (Account Service)"
$bal = Invoke-RestMethod -Method Get -Uri "$ACCT/accounts/$ACCOUNT/balance" `
           -Headers @{ "X-Internal-Api-Key" = $API_KEY }
Write-Host "  Balance : $($bal.currency) $($bal.balance)" -ForegroundColor Green

# ---------- 7. Account summary --------------------------------------------
Step "7. GET /accounts/$ACCOUNT  (Account Service summary)"
$sum = Invoke-RestMethod -Method Get -Uri "$ACCT/accounts/$ACCOUNT" `
           -Headers @{ "X-Internal-Api-Key" = $API_KEY }
Write-Host "  transactionCount : $($sum.transactionCount)" -ForegroundColor Green
Write-Host "  balance          : $($sum.currency) $($sum.balance)" -ForegroundColor Green
Write-Host "  Recent transactions (latest first):" -ForegroundColor Green
foreach ($t in $sum.recentTransactions) {
    Write-Host ("    {0}  {1,-6}  `${2}" -f $t.eventTimestamp, $t.type, $t.amount) -ForegroundColor White
}

# ---------- 8. Custom metric ----------------------------------------------
Step "8. GET /actuator/metrics/events.submitted  (custom metric)"
$mNew = Invoke-RestMethod -Method Get -Uri "$GW/actuator/metrics/events.submitted?tag=outcome:new" `
            -Headers @{ Authorization = "Bearer $TOKEN" }
$mDup = Invoke-RestMethod -Method Get -Uri "$GW/actuator/metrics/events.submitted?tag=outcome:duplicate" `
            -Headers @{ Authorization = "Bearer $TOKEN" }
Write-Host "  events.submitted{outcome=new}       : $($mNew.measurements[0].value)" -ForegroundColor Green
Write-Host "  events.submitted{outcome=duplicate} : $($mDup.measurements[0].value)" -ForegroundColor Green

# ---------- 9. Health -----------------------------------------------------
Step "9. GET /actuator/health  (both services)"
$gwH   = Invoke-RestMethod -Method Get -Uri "$GW/actuator/health"
$acctH = Invoke-RestMethod -Method Get -Uri "$ACCT/actuator/health" `
             -Headers @{ "X-Internal-Api-Key" = $API_KEY }
Write-Host "  Gateway        status=$($gwH.status)   db=$($gwH.components.db.status)   diskSpace=$($gwH.components.diskSpace.status)" -ForegroundColor Green
Write-Host "  AccountService status=$($acctH.status)   db=$($acctH.components.db.status)   diskSpace=$($acctH.components.diskSpace.status)" -ForegroundColor Green

Write-Host ""
Write-Host "Demo complete." -ForegroundColor Cyan
