# Argo CD / Kubernetes Baseline

## 1) Replace placeholders
- Update image registry owner in:
  - `deploy/k8s/backend/deployment.yaml`
  - `deploy/k8s/ai/deployment.yaml`
  - `deploy/k8s/frontend/deployment.yaml`
- Update Git repo URL in:
  - `deploy/argocd/backend-application.yaml`
  - `deploy/argocd/ai-application.yaml`
  - `deploy/argocd/frontend-application.yaml`
  - `deploy/argocd/milvus-application.yaml`
- The repository now lives at `https://github.com/Dev-Forge-Group/IBM-1st-Project.git` (moved from `SeolJhin` on
  2026-11-07). Changing `repoURL` in Git does not change the Applications already in the cluster: register the new
  repository's credentials in Argo CD (the old ones were issued for the personal account), then apply again each
  Application file the cluster uses (step 3, and `milvus-application.yaml` if Milvus is managed by Argo CD).

## 2) Prepare secrets in cluster
- `backend-secrets` in namespace `uniplace`
- `ai-secrets` in namespace `uniplace`

Use the same `AI_INTERNAL_TOKEN` in both secrets. The AI ConfigMap sets `SPRING_BASE_URL` to the Spring Service so the AI can upload documents and run internal lookups. The AI Deployment reads that key directly from the ConfigMap. For purchase orders, payment summaries and
administrator chat, deploy the Spring version that forwards the token and authenticated account before
the FastAPI version that requires them.

## 3) Apply Argo CD applications
```bash
kubectl apply -n argocd -f deploy/argocd/backend-application.yaml
kubectl apply -n argocd -f deploy/argocd/ai-application.yaml
kubectl apply -n argocd -f deploy/argocd/frontend-application.yaml
```

## 4) Notes
- Backend probe is TCP based (port `8080`) to avoid actuator dependency.
- AI probe uses `GET /health` on port `8000`.
- Frontend probe uses `GET /` on port `80`.
- AI RAG engine is expected to run with Milvus (`RAG_ENGINE=milvus`).
- `MILVUS_URI` must point to a reachable k8s Service (example: `http://milvus-service.uniplace.svc.cluster.local:19530`).
- Deploy Milvus stack first:
```bash
kubectl -n uniplace apply -k deploy/k8s/milvus
kubectl -n uniplace rollout status deployment/milvus-etcd
kubectl -n uniplace rollout status deployment/milvus-minio
kubectl -n uniplace rollout status deployment/milvus
```
- If migrating from Chroma, remove old PVC:
```bash
kubectl -n uniplace delete pvc ai-chroma-pvc --ignore-not-found=true
```
- The AI service's source is now [Dev-Forge-Group/uniplace-ai](https://github.com/Dev-Forge-Group/uniplace-ai). Its Image
  workflow pushes `uniplace-ai:<commit>` and `uniplace-ai:main`; it moves `uniplace-ai:latest`, which `deploy/k8s/ai` runs,
  only when run by hand with "promote to latest". Until then `latest` still comes from this repository's `dev` pipeline.
- Apply AI secret changes and restart deployment:
```bash
kubectl -n uniplace create secret generic ai-secrets --from-env-file=AI/aws.env --dry-run=client -o yaml | kubectl apply -f -
kubectl -n uniplace apply -k deploy/k8s/ai
kubectl -n uniplace rollout restart deployment/ai
kubectl -n uniplace rollout status deployment/ai
```

## Public frontend configuration and optional weather

The static deployment workflow and the PowerShell uploader use the same Node script.
Only `BACKEND_BASE_URL` and the browser JavaScript key `KAKAO_MAP_KEY` belong in
`app-config.js`. Restrict the map key to the site's origins. Configure model credentials
only on the AI server. Chat uses the Spring API.

For the building weather card, set the **decoded** public data portal service key as
`KMA_KEY` on Spring. Roll out Spring before the frontend. The browser sends the two
KMA grid numbers to `GET /api/buildings/weather?nx=60&ny=127`. Only the server
contacts the forecast service. Out-of-range coordinates return 400. A missing key,
incomplete forecast, upstream failure or exhausted request budget returns 204 and the
building page omits the weather card.

The server uses the hourly ultra-short forecast available at 45 minutes past the hour
in Seoul. Each Spring instance shares concurrent lookups for a grid, caches successes
until the next issue and waits a minute before retrying a failed grid. Each instance
allows up to 128 provider requests per issue including retries. Size the provider quota
for the replica count.

If older builds included a private key, rotate it with the provider, remove the old
frontend settings, rebuild all static assets and invalidate cached copies including
old JavaScript bundles. Regenerating the runtime configuration alone leaves old bundles
unchanged.

Run the local checks without publishing assets or using live provider credentials.

```bash
(cd uni-place-backend && bash gradlew test --tests '*BuildingWeatherServiceTest')
(cd uni-place-frontend && npm test -- --run && npm run build && node scripts/write-app-config.mjs dist/app-config.js)
```

## Verify Spring and FastAPI images together

1. Build the Spring commit with the **backend-docker** workflow using `candidate_only`. It publishes the full commit tag without moving `latest`. The AI **Image** workflow records its commit and digest without promoting `latest` by default. Use the full commit and digest recorded by each build.
2. Run **Verify published Spring and AI images** in this repository with those four values. The job pulls by digest and checks each image's source revision. It runs real Spring and FastAPI containers with a fresh MySQL database and synthetic logins. It checks payment workbook upload and ownership, an administrator chat query that reads synthetic stock from Spring, and the original order receipt, retry and XLSX after replacing the AI container with its volume attached.
3. Use the image references in the successful run's `verified-service-pair` artifact for the deployment change. Set the corresponding Kubernetes `image` values to the full `repository@sha256:…` references and review the rendered resources before changing the Argo CD revision. Keep the previous verified pair for rollback.

To run the same image tests locally, authenticate Docker to ECR, set `SPRING_IMAGE` and `AI_IMAGE` to the full digest references, and set `SPRING_REVISION` and `AI_REVISION` to the matching commits.

```bash
PAIR_RECORD_PATH="$PWD/service-pair.json" bash deploy/tests/verify-service-pair.sh
```

The test uses an isolated Docker network and disposable volumes. Production uses the existing AI order-form PVC. Keep the order XLSX files and their hidden request, lock and expiration records together during replacement or restore. The deployment test exercises a deterministic administrator stock query. Live model-provider verification can use a separate staging request with the deployed credentials.

The move-out check uses two synthetic residents of one building. It books the last day
of a lease, checks that the next day is blocked, and ends the lease through the admin API.
The former resident can cancel the booking and read the original payment and workbook.
The other resident can book the released slot returned by FastAPI. Retrying the previous
cancellation must leave the new booking intact.

To check the same-room transition separately, run the following with JDK 21 and Docker.
The test advances the Seoul clock through midnight and invokes the transition job directly.
The default scheduled run remains at 00:05 Seoul time.

```bash
cd uni-place-backend
bash gradlew test --tests '*ContractHandoverMySqlTest'
```

## Purchase order notification delivery

1. Deploy Spring with Flyway V27 and the administrator UI. Configure the same `AI_INTERNAL_TOKEN`
   on both services. Preserve the MySQL `ai_order_notification_receipt` table across restarts and restores,
   including receipts for notices the administrator deleted.
2. Verify the new Spring and FastAPI builds together using the image test above. Its isolated callback
   fixture drops the first successful notification response. The test checks that the workbook remains
   available, replaces FastAPI, then retries twice and checks the original notification ID and XLSX bytes.
3. Set `PAYMENT_ORDER_NOTIFICATION_VIA_SPRING=true` on FastAPI to deliver new tracked orders to the
   generating administrator's inbox. This option defaults to `false`. The original webhook remains
   available for other events. The choice is saved per completed request, so turning off the option
   affects future orders. Keep the receiver available while earlier requests can still be retried.

An administrator can refresh the notification state or retry a pending or unconfirmed in-app delivery
from the order form. The original file stays downloadable during recovery. Older webhooks with unknown
outcomes are never sent again by this action.

Run the receiver, rollback and access tests with JDK 21 and Docker from `uni-place-backend`.

```bash
bash gradlew test --tests '*OrderFormNotificationMySqlTest' --tests '*AiDownloadAccessMySqlTest'
```

## MySQL restore check

Run this check with JDK 21 and Docker from `uni-place-backend`.

```bash
bash gradlew test --tests '*BookingBackupRestoreMySqlTest'
```

The test runs twice, starting from synthetic V17 and V21 databases. Each run exports a
consistent snapshot with `mysqldump --single-transaction --hex-blob`, imports it into an
independent MySQL 8.4 container and applies the pending Flyway migrations. It validates the
prior checksums and verifies that a second migration applies no changes. Both cases check
the original reservation time and retry key, the unique active slot rule and the owner and
bytes of a private payment document. The containers use temporary in-memory data directories.

The V21 case also checks document expiration down to microseconds, tour request links,
contact locks and attempt limits, opt-in PIN conversion, and a completed partial refund.
Old payments keep their recorded amounts without acquiring approval attempts, refund item
allocations, notification receipts or building access grants during migration.

The AI persistent volume holds locally generated order forms and their replay records. Run the
test from the AI repository to verify that storage separately.
[Order form restore check](https://github.com/Dev-Forge-Regime/uniplace-ai/blob/main/docs/AI_API_CONTRACT.md#order-form-restore-check)

## Restore a Spring and FastAPI pair

Use the same four image and revision variables as the [image pair check](#verify-spring-and-fastapi-images-together).
Run from the repository root on Linux with Docker Compose, Python 3 and `sha256sum`.

```bash
PAIR_RECORD_PATH="$PWD/recovery.json" bash deploy/tests/verify-service-pair.sh --restore
```

This drill creates synthetic data on an isolated network. It stops the writers, records the
UTC recovery point, exports MySQL with binary document data and archives uploads, order
forms including hidden records, drafts, policy sources and test expectations. It removes
the disposable source project and verifies both archive checksums. A new Compose project
imports the dump and volumes before starting the services. The seed SQL runs only once.

The checks compare the payment and partial refund, replay the same reservation request,
reject a second resident's booking and open the original policy references. They compare
the original XLSX links and SHA-256 hashes under fresh logins, including denials for
anonymous and unauthorized requests. The new callback service loses a second receipt.
The normal retry tests then verify that the original notice and order survive confirmation.

After success the JSON record includes both image digests and revisions, `recovery.point_utc`
and `recovery.restore_seconds`. Timing starts with archive verification and ends after the
restored data and API checks. Image pulls, backup, teardown and subsequent lease handover
checks are excluded. Temporary backups and test volumes are removed at exit.
The fixture uses file-based policy search. Verify a restored Milvus collection separately
with the AI service's [policy index recovery procedure](https://github.com/Dev-Forge-Regime/uniplace-ai/blob/main/docs/AI_API_CONTRACT.md#restoring-a-policy-index).

## Rehearse a Spring and FastAPI rollback

The manual **Verify published Spring and AI images** workflow accepts three operations.
`restart` replaces FastAPI by default. `restore` runs the cold restore above. For `rollback`,
provide the candidate digests and full commits plus `previous_spring_digest`,
`previous_spring_revision`, `previous_ai_digest` and `previous_ai_revision` from the last
verified pair. At least one image digest must change.

For a local run, export the four [candidate variables](#verify-spring-and-fastapi-images-together)
and the corresponding `PREVIOUS_SPRING_IMAGE`, `PREVIOUS_SPRING_REVISION`,
`PREVIOUS_AI_IMAGE` and `PREVIOUS_AI_REVISION`. Use full digest references for both pairs.

```bash
PAIR_RECORD_PATH="$PWD/rollback.json" bash deploy/tests/verify-service-pair.sh --rollback
python3 -B -m unittest discover -s deploy/tests -p 'test_*.py'
```

The rehearsal keeps one disposable MySQL container and the same file volumes throughout.
The candidate initializes the schema and creates a reservation. The previous services
replay the request, reject a competing booking, cancel the original and book the slot for
the other resident. After switching back, a delayed cancellation must leave that booking
intact. Both versions also check the payment, partial refund, original document links and
permissions, policy references and pending order notification. The final retry must keep
one administrator notice. Run with `LEGACY_EXECUTE_ENABLED=false` to exercise REST alone.

The schema stays at the candidate version. Choose a previous pair compatible with that
schema and file format. A startup or data check failure blocks verification. Test any
database migration separately against a restored copy before deployment.
The successful artifact records the previous pair under `rollback.previous`. The
`rollback.rollback_seconds` and `rollback.return_seconds` values cover each switch through
its API checks, excluding image pulls and the final notification and lease checks.

## Payment history and confirmed refunds

`GET /api/payments/my?year=2026&month=12&page=1&size=10` returns a one-based page
and `monthlyTotals` for the authenticated account across all pages. The optional
`targetType` filter applies to both. The month follows the original payment time in
Seoul, using the creation time until payment. A later refund updates that original month.
Pass both year and month to receive the totals. A month without payments returns an empty list.

Each currency has separate decimal strings for `captured`, `refunded` and `netPaid`.
Only completed refunds count. If a refund amount is missing, inconsistent, or unknown
after cancellation or dispute, the affected currency has null refund and net totals.
`unresolvedCount` gives the number of affected payments. A confirmed full refund leaves
`netPaid` equal to `"0"`. List and detail rows also expose `netPaid` alongside the
unchanged `paymentAmounts` fields. Older servers still support the page subtotal.

### Download a monthly workbook

In **전체 결제 내역**, select the month and payment type, then choose **월별 내역 엑셀 다운로드**.
Each click prepares a new snapshot of every matching payment across all pages. The workbook
contains **월별 요약** (one total per currency) and **거래 내역** (one row per payment).
Unknown amounts appear as `-`. A fully refunded payment has a numeric zero balance.

`POST /api/payments/my/monthly-statement` accepts `{"month":"2026-12","targetType":"order"}`.
Omit `targetType` for all payments or use `monthly_charge` for rent. Spring reads the account
from authentication and loads rows and totals in one read-only transaction. The response's
`data` contains `month`, `paymentCount` and `downloadUrl`. Fetch that URL with the same account.
The existing private document retention period applies. A guest, another resident or a different
administrator cannot download the workbook.

Empty selections return HTTP 404. More than 2,000 matching payments return HTTP 422 before
file generation. A missing or incompatible document service returns HTTP 503. Keep the
single-payment `POST /api/ai/payment/summary` for individual receipts. Its month-only request
still selects the latest matching payment.

Use a FastAPI version with `POST /api/v1/ai/payments/monthly-statements` before enabling the
Spring endpoint and the new UI. With the image digests and revisions from the service pair
check above, run the following command to include authenticated downloads, workbook cell values,
currency and filter isolation, and the 2,000-row boundary. The optional check adds
`monthly_statement` to the verification record on success.

```bash
VERIFY_MONTHLY_STATEMENT=true PAIR_RECORD_PATH="$PWD/service-pair.json" bash deploy/tests/verify-service-pair.sh
```

Run the database and display checks from the repository root with Docker and JDK 21.

```bash
(cd uni-place-backend && bash gradlew test --tests '*PaymentStatusMySqlTest' --tests '*MyPaymentStatementControllerTest' --tests '*AiActorGatewayTest')
(cd uni-place-frontend && npm test -- src/features/payment/pages/MyPaymentHistory.test.jsx)
python3 -m unittest discover -s deploy/tests -p 'test_*.py'
```

## Payment approval recovery

Flyway V24 adds two nullable columns to persist the approval request before contacting the payment provider.
Check `flyway_schema_history` on the deployment database and rehearse the upgrade on a restored copy. Review V5
and V6 before any upgrade that would apply them because those migrations include data deletion.

Switch payment traffic and scheduled reconciliation to the V24-aware release together. The old release can act
on a payment without checking its stored approval request. Keep a V24-aware Spring instance available for
reconciliation before rolling back while any of these rows remain.

```sql
SELECT payment_st, COUNT(*)
FROM payment
WHERE approval_requested_at IS NOT NULL
GROUP BY payment_st;
```

The reconciler checks the provider and updates the payment and all linked charges in one transaction. Review
disputed payments against the provider's history.

For Toss and Kakao, an approval lookup must identify the order and transaction and include the original
amount. A cancellation for another order or transaction, or a reported total or remaining refund balance
that contradicts the result, leaves the order and inventory unchanged. Review these payments in
`disputed` before opening another checkout. Notifications for a superseded checkout reference do not
replace the current checkout or spend its retry allowance.

Toss refunds must use the stored transaction key and match the order lookup. A full refund must leave
zero available, and a partial refund must leave the expected positive balance. For Kakao, keep the
pending receipt if the response disagrees with the balance and follow the recovery checks below.

To verify with synthetic accounts and MySQL, run from `uni-place-backend` with JDK 21 and Docker.

```bash
bash gradlew test --tests '*PaymentDeliveryMySqlTest' --tests '*PartialRefundMySqlTest'
```

## Monthly rent checkout and repayment

Deploy Spring before the updated billing screen. The screen sends the selected unpaid rent
IDs and their sum in whole won as `expectedTotalPrice` to `POST /api/payments/prepare/monthly-batch`.
Spring locks the charges and calculates the amount from their stored prices. When a charge
disappears, becomes ineligible for payment or the sum changes, the screen handles HTTP 409
(`PAYMENT_SELECTION_CHANGED`) by refreshing the list and asking the tenant to select again.
Clients that omit the amount still skip paid charges. A negative line or a zero total cannot
start checkout.

Repeated requests from the same tenant for the same provider and set of charges share the
latest ready checkout for up to 30 seconds. A later request can renew that checkout. Once the
payment has been fully refunded, a new payment references the previous payment ID in its key.
The original receipt and refund records keep their IDs. Review unresolved approvals and
payments with missing refund evidence before retrying. If the key would exceed the existing
100-character column, split the selection into smaller groups (`PAYMENT_BATCH_TOO_LARGE`).

Run these checks from the repository root with JDK 21, Docker and frontend dependencies installed.

```bash
(cd uni-place-backend && bash gradlew test --tests '*PaymentDeliveryMySqlTest' --tests '*PaymentServiceImplTest')
(cd uni-place-frontend && npm test -- src/features/billing/pages/MyMonthlyCharges.test.jsx)
```

## Rent due dates and reminders

Flyway V31 creates `rent_notice_receipt`. It leaves all existing charges and payments intact.
Before enabling reminders, compare older contracts with the original signed documents.
Earlier application versions could save a short stay as monthly rent. The following
read-only query lists differences between the contract and the current room, with active
and approved contracts first. A room may have changed since signing. A matching type
also cannot confirm what a tenant selected on an older form.

```bash
mysql --defaults-extra-file="$MYSQL_CLIENT_CONFIG" "$MYSQL_DATABASE" < DB/contract_rent_type_audit.sql
```

Administrators can filter by **계약과 방 유형이 다른 항목만** on the contracts page
or open `/admin/contracts?contractId=<id>` to check a single record. Reviewing a difference
does not change either type, stop billing or overwrite a charge. The contract type determines
billing. New applications use the stored room type. When the submitted type differs, reload
the room details before signing again.

Review existing duplicate months against the original receipts
before collecting rent. New checkouts, approvals and reminders skip those months. Recovery of
already captured payments remains available.

```sql
SELECT contract_id, billing_dt, COUNT(*) AS rent_rows
FROM monthly_charge
WHERE charge_type = 'rent'
GROUP BY contract_id, billing_dt
HAVING COUNT(*) > 1;
```

At midnight in Seoul, the daily job prepares missing rent invoices due that day or three days
later, even if the tenant has never opened the rent screen. It then checks unpaid invoices.
The first visit still fills the rest of the schedule. Both paths use the same contract lock
as manual entry and only generate positive monthly rent for approved or active contracts.
The payment day is capped at month end and must fall inside the inclusive contract dates.
The scheduler leaves earlier gaps alone. A reminder three days before the deadline, a due-day
notice and an overdue notice each get a separate delivery record. The job locks each charge,
rechecks its state and commits the inbox entry, delivery record and any overdue transition
together. Clearing the inbox keeps the delivery record. V31 tracks deliveries from the upgrade
onward. Keep older schedulers stopped during the transition. Set `BILLING_NOTICE_CRON=-` to
disable the new job on an instance.

Tenant list and detail responses include `dueDate` for rent. The notification link identifies
the contract and charge without selecting a payment. Existing links with only the charge ID
still work. Overdue charges remain outside online checkout. Review the exact months and prices
in the confirmation dialog.

Spring sends the optional `chargeSchedule` to the payment status API only when it can verify
every linked charge and deadline for the signed-in account. The older API continues to receive
the transaction month, a shared status where applicable and the deadline of a single charge.
The administrator workbook uses the optional `due_date` to identify upcoming rent in both
charge sheets. Older responses without this field keep their previous status labels.

```bash
(cd uni-place-backend && bash gradlew test --tests '*RentBillingMySqlTest' --tests '*PaymentDeliveryMySqlTest' --tests '*PaymentStatusMySqlTest')
(cd uni-place-frontend && npm test -- src/features/billing/pages/MyMonthlyCharges.test.jsx src/features/notification/utils/rentNotification.test.js)
(cd uni-place-frontend && CHROMIUM_PATH=/usr/bin/chromium bash e2e/run-booking-conflict.sh --contracts)
```

## Anonymous community posts and replies

Deploy Spring and the web client together. Replace all older Spring instances
and expire cached board lists and searches before relying on anonymous display.
Older clients used author IDs to show edit controls. The new client uses
`mine`, and uses `anonymousNumber` for anonymous replies within a thread.
Numbers reflect the first remaining anonymous reply by each author and can
change after moderation. They are display labels, never account identifiers.

Only current administrators receive the account fields used for moderation.
Identity searches exclude anonymous posts. Reply notifications omit the sender
for both named and anonymous replies because a reply can become anonymous after
the original notification. Existing notification records are unchanged.

The web client filters board HTML before rendering. Inline images use the
application file routes. Unknown external images in older posts are hidden.
Other consumers of the board API must also treat the stored HTML as untrusted.

```bash
# From uni-place-backend with Docker available
bash gradlew test --tests '*AnonymousCommunityMySqlTest' --tests '*AiSqlRewriterTest'
# From uni-place-frontend
npm test -- --maxWorkers=2 src/features/community
CHROMIUM_PATH=/usr/bin/chromium bash e2e/run-booking-conflict.sh --contracts
```

## Room service checkout and recommendations

Apply V32 and V33 and update all Spring instances before publishing the new
storefront. V33 starts existing carts at revision zero and leaves their checkout
reference empty. Older servers do not advance the revision on edits. The new
storefront requires a revision even when the cart has no items.

Send the displayed `cartRevision` as `expectedRevision` when posting one selection
to `/cart/items/batch`, patching a quantity or deleting an item or cart contents.
DELETE takes the revision as a query parameter. The batch contains one building
and positive quantity increments. Only send `replaceExisting: true` after the
buyer confirms a replacement. Refresh the cart after a lost response or a
`CART_CHANGED` conflict before preparing another selection.

Orders from this screen include `expectedCartRevision`, the displayed total and
an account-scoped request key. Retrying the same request can recover its order
after cart cleanup. A second key for the same revision returns
`ORDER_REQUEST_CONFLICT` until the first order is cancelled or fails. If the cart
changes after payment preparation, keep the newer contents and open the original
payment page. Legacy single-item and direct order clients that omit the revision
still work without the cross-tab checks.

Run the MySQL concurrency tests with Docker from `uni-place-backend`.

```bash
bash gradlew test --tests '*RoomCheckoutMySqlTest' --tests '*ProductStockMySqlTest'
```

For the two-way chat test, start the matching FastAPI checkout in a separate
terminal with its Python environment active. Use a local test configuration
with no provider credentials. The test server calls back through the Vite
proxy on port 14174 to reach the disposable Spring and MySQL instances.

```bash
# In uniplace-ai
AI_INTERNAL_TOKEN=booking-fixture-internal-token SPRING_BASE_URL=http://127.0.0.1:14174 \
  OPENAI_API_KEY= ACTION_WEBHOOK_URL= MILVUS_URI= LEGACY_EXECUTE_ENABLED=false \
  python -m uvicorn app.main:app --host 127.0.0.1 --port 3107

# In uni-place-frontend
CHROMIUM_PATH=/usr/bin/chromium bash e2e/run-booking-conflict.sh --room-service
```

The test compares two tenants' purchase counts after a partial refund, reserves
the last units and verifies that cancellation makes the product available again.
Use `--contracts` for multi-item selection, cart edits during payment preparation,
checkout retry and administrator link checks without FastAPI. Payment redirects
are simulated within the test browser.

### Building inventory edits

Update Spring before the admin screen. The stock editor sends the last displayed
quantity as `expectedStock` to `PUT /admin/products/{prodId}/building-stocks/{buildingId}`.
Use `expectMissing: true` to create a row. A registered quantity of zero is a
real value. On HTTP 409 (`STOCK_CHANGED`), reload the affected building and
confirm the new count before submitting again. Older integrations sending only
`stock` still set an absolute quantity and cannot detect a stale screen.

The `--contracts` browser check opens a stock editor, places a separate tenant
order, verifies that the stale save fails, registers zero for another building,
and cancels the order to confirm stock recovery.

## Kakao refund recovery

Flyway V25 adds two nullable refund columns. Move refund traffic to the release that reads these columns
before enabling refunds during a rollout. An older release can issue a refund while a recorded request is
still unresolved.

Repeat the original refund amount and, for an item refund, the same selection, quantities, and stock setting.
The retry applies a stored confirmation or checks Kakao's read-only order history. A matching cancellation
must include the original request reference, transaction IDs, amount, and remaining balance. Keep the request
under review if the history is incomplete or inconsistent. The application sends no additional cancellation
for that recorded request.

```sql
SELECT refund_id, payment_id, refund_price, gateway_confirmed_at
FROM payment_refund
WHERE request_fingerprint IS NOT NULL AND refund_st = 'requested'
ORDER BY refund_id;
```

Verify in staging with the development merchant that cancellation `payload` is returned in the order
action history. The MySQL test uses a synthetic Kakao client.

## Item refunds and stock quantities

Flyway V26 records each refunded item quantity with its completed refund. Route item refund writes through
the V26-aware release during a rollout so each newly refunded quantity is recorded. The application keeps
the original order quantity and calculates the available quantity from completed item refunds.

Earlier refunds without item records still count against the refundable amount. When they exist, the
application requires an explicit item selection before restoring stock. Historical records alone cannot
identify which units were previously restored.

## Visit reservation PIN migration

1. Roll out the Spring version that applies Flyway V22 and reads both PIN formats. It continues to serve existing reservations.
2. Store a random, Base64-encoded key of at least 32 bytes in the Spring secret. Configure `TOUR_PIN_KEYS` as a comma-separated list of `version:base64` entries. Set `TOUR_PIN_WRITE_KEY` to the version for new bookings. Set these values on all Spring instances before starting the backfill. New bookings then store an HMAC verification token scoped to the normalized phone number.
3. Set `TOUR_PIN_BACKFILL_ENABLED=true` on a Spring instance. Every minute it converts up to 100 legacy rows. The next run continues with any unconverted rows. The query below counts remaining rows.

   ```sql
   SELECT COUNT(*) FROM room_reservation WHERE tour_pin_token IS NULL AND tour_pwd IS NOT NULL;
   ```

4. Verify lookup, cancellation, and request recovery with the same visitor PINs. Use a Spring version that understands protected PINs for rollback after step 2.

For key rotation, distribute the new version alongside all versions still in use before switching the write key. Keep those verification keys available while any live or restorable reservation uses them. Backups created before backfill can contain legacy PINs and are subject to the database backup retention policy.

## Contract and property access

Spring checks the administrator role in both the access token and the current active account for
contract, resident, building, room, shared space, property dashboard and inspection administration.
A newly promoted administrator needs a fresh token. Revoking the database role blocks administrative
access on the next request. Contract holders keep access to their own files through the existing links.
Guest credentials cannot create or list contracts. A residence in a building grants no authority over
other contracts in that building. The existing administrator role applies across buildings.

The request format of `POST /api/ai/contract/anomaly` remains compatible with existing clients.
Spring uses the signed-in account's last 30 contracts ordered by creation time and contract ID.
It computes the count and base score and sends only status and creation time per history entry.
Caller-supplied identities, counts, timestamps, scores and history cannot replace the stored facts.

Run `bash gradlew test --tests '*ContractFileAccessMySqlTest'` from `uni-place-backend` for
the two-building ownership, role-change and analysis input checks. Run
`python tests/run_spring_wire_contract.py ../IBM-1st-Project/uni-place-backend` from the sibling
`uniplace-ai` checkout to verify the FastAPI response when the account has no contracts.

## Building status access

An active global administrator opens `/admin/property/buildings` to grant a single active
member or tenant read access to contract status (`CONTRACT_READ`) or inspection status
(`INSPECTION_READ`) for one building. Each scope needs its own grant. The administrator
enters an expiry in Seoul time. Spring records UTC instants and MySQL enforces the exclusive
expiry. The member opens `/me?tab=building-access` to see active grants and request a summary.
Residence alone gives no such access. No grants are created on upgrade.

| API under `/api` | Behavior |
|---|---|
| `POST /admin/buildings/{id}/delegations` | Send `userId`, `scope`, `expiresAt` (ISO instant) and a fresh 32-character lowercase hexadecimal `requestId`. A retry by the same administrator returns the original grant with its current status. A conflicting payload or duplicate active grant returns 409. |
| `GET /admin/buildings/{id}/delegations` | Paginated active, expired and revoked grants, newest first. |
| `POST /admin/buildings/{id}/delegations/{delegationId}/revoke` | Revoke only that grant. Repeating a revoke keeps a later grant intact. |
| `GET /building-access/me` | List the signed-in account's active grants. |
| `GET /building-access/{id}/contracts` | Contract and room numbers, status and dates. |
| `GET /building-access/{id}/inspections` | Inspection number, space type and ID, status and creation time. |
| `POST /building-access/{id}/summary?scope=INSPECTION_READ` | Pass either scope. Spring calculates the corresponding counts across all pages and rechecks access before returning the answer. |

Paginated requests default to `page=1&size=20` and allow at most 100 records per page.
These grants exclude edits, documents, signatures, photos, tickets, personal details and payments.
The internal summary request carries only the scope and status counts. If the summary service is
unavailable, the summary returns 503 and the ordinary lists remain available.

### Rollout and checks

1. Deploy the FastAPI `/api/v1/ai/buildings/status-summary` endpoint with matching
   `AI_INTERNAL_TOKEN` values on both services.
2. Review historical changes to room and shared space assignments before issuing grants. Flyway V30
   records the building linked at migration time for existing records. It cannot reconstruct earlier
   moves. Keep any uncertain records outside delegated access by leaving `access_building_id` null.
   Schedule time for both table updates and index builds on a production-sized database.
3. Upgrade all Spring writers before enabling the UI. New records retain the building resolved at
   creation. A moved space no longer matches its original building. Rows written by an older version
   during rollout may have no snapshot and stay hidden from the status views pending review.
4. Run the service pair check with both revisions. It verifies a real grant, scoped inspection rows,
   the FastAPI answer, immediate denial on the next request after revocation and a replay.

From `uni-place-backend` run `bash gradlew test --tests '*BuildingAccess*MySqlTest'` with Docker
and JDK 21. From `uni-place-frontend` run `npm test -- --run src/features/building-access
src/features/admin/pages/property/AdminBuildingDelegations.test.jsx`. From the sibling AI checkout
run `python tests/run_spring_wire_contract.py ../IBM-1st-Project/uni-place-backend`.

## Contract attachments in S3

Spring authorizes contract attachments against the current account and the parent contract before reading the file.
Contract responses use the existing file-ID links. Browser preview and download send the signed-in access token.
The application reads S3 with its backend IAM identity.

Before deploying this change to an environment that used direct S3 or CDN links, restrict the existing
`CONTRACT/` object namespace to the backend identity in the bucket policy. Verify that anonymous S3 access
and the CDN origin identity cannot read those objects. Keep the backend's access to the original keys so file-ID
links continue to work. Invalidate any cached contract objects on the existing CDN and verify the deny decision
with a synthetic contract attachment. Public property images can retain their existing CDN policy.

## Inspection photos

Deploy the administrator UI with the Spring access checks. The UI requests the previous, current and
comparison images through authenticated `/api/files/{id}/view` links. Spring checks the current account
role on each file and inspection request. Existing file IDs and storage keys are preserved.

Before rollout, restrict the `INSPECTION/` prefix at the S3 origin to the backend identity and block
direct access through the CDN. Invalidate any cached inspection images. Use a synthetic inspection to
confirm that only an active administrator can read it through the application, including after a role
change. Keep the public building and room photo prefixes accessible.

Run the local storage and access tests from `uni-place-backend` with JDK 21 and Docker.

```bash
bash gradlew test --tests '*InspectionRecoveryMySqlTest' --tests '*ContractFileAccessMySqlTest'
```

## Inspection analysis and cancellation

Deploy Spring with Flyway through V29 to every replica before enabling the new administrator UI. Older Spring
versions do not recognize the new inspection states. Use MySQL 8 with InnoDB and keep inspection
photos on storage shared by all replicas. The FastAPI comparison payload stays compatible. Deploy
the disconnect handling with Spring to release model calls promptly when a comparison is cancelled.

- The new UI submits multipart data to `POST /api/admin/inspections?async=true`. Include a fresh
  lowercase 32-digit hexadecimal `requestId` per form. The 202 response contains the saved inspection
  number, photo ID and `analysisId`. A repeated request with the same admin, key and inputs returns
  the saved inspection. Different inputs return 409. Deleting the inspection invalidates its receipt.
- Recover a lost response through `GET /api/admin/inspections/requests/{requestId}` as the creating
  administrator. Poll `GET /api/admin/inspections/{id}` while pending or running. The UI keeps only
  unresolved request IDs in per-account session storage. The original synchronous create endpoint
  remains available when `async` is omitted.
- Cancel using `POST /api/admin/inspections/{id}/analysis/{analysisId}/cancel`. Once the cancellation
  commits, a late result cannot add a ticket or save a comparison photo. Spring checks for cancellation
  every second while waiting for FastAPI. A provider may still process a request it already received.
  If completion won the race, the response contains the completed inspection.
- Retry a failed or cancelled attempt with `POST /api/admin/inspections/{id}/retry?async=true&analysisId={analysisId}`.
  Omit the attempt ID only for legacy failures. Stale commands return the current state. A retry
  keeps both photo IDs, assigns a new attempt ID and does not create a new inspection.
- V29 processes photos of the same space in registration order. Other spaces may run concurrently.
  On first dispatch Spring saves the most recent earlier successful photo, or records the absence
  of a previous photo. Reanalysis keeps this decision even if a previously failed inspection
  later succeeds. Records created before V29 keep the original pair of photos.
- Each Spring instance runs two workers. Pending jobs resume on restart. Every 15 seconds the service
  marks attempts running longer than 90 seconds as failed for explicit retry. It never automatically
  resubmits an interrupted model request. Set `inspection.analysis.dispatch-enabled=false` to pause
  processing and timeout recovery on a replica. Keep at least one replica enabled during normal use.

For rollback, stop new asynchronous submissions and let active attempts finish. Resolve cancelled
records before rolling back to an application that cannot read those states. Preserve the V28 and V29 columns
and request receipts. Check for unrecognized states before switching versions.

```sql
SELECT inspection_st, COUNT(*) FROM inspection
WHERE inspection_st IN ('analysis_pending', 'analysis_running', 'analysis_cancelled')
GROUP BY inspection_st;
```

Run `bash gradlew test --tests '*InspectionRecoveryMySqlTest'` from `uni-place-backend` with Docker.
From `uni-place-frontend`, run `npm test -- --run src/features/admin/pages/inspection`.
The isolated [service pair check](#verify-spring-and-fastapi-images-together) also uploads a synthetic
photo, recovers its receipt, resubmits it, compares a second identical photo through FastAPI and
checks administrator and tenant access to the three images. This path needs no model credentials.
