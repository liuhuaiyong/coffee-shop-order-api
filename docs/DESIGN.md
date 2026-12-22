# Design

## Scope and architecture

This is the backend slice described by [openapi.yaml](openapi.yaml): browse a seeded menu, create and price an order, mock a payment against stock, read a receipt, and list paid orders for an owner. It is intentionally **not** a full commerce platform: there is no catalogue administration, customer account system, cancellation/refund/expiry workflow, real payment provider integration, or multi-currency ledger.

The implementation is a single Spring Boot process backed by one embedded H2 database. Code is grouped by business capability rather than by generic layers:

| Capability | Responsibility |
|---|---|
| `catalog` | Read active categories/items/offers for the public menu; expose the full catalogue snapshot used for pricing |
| `pricing` | Pure, deterministic pricing of requested lines against a catalogue snapshot, including combo allocation |
| `order` | Strict validation, creation transaction, persistent immutable line/discount snapshots, order-number allocation, read model |
| `payment` | Transactional mock authorization, row locking, inventory settlement, idempotent outcome snapshots |
| `receipt` | Read an immutable paid-order receipt; reject unpaid orders |
| `owner` | PBKDF2 credential verification and paid-order queue |
| `common` / `config` | Uniform errors, canonical request hashing, timestamp/idempotency helpers, Jackson strictness, clock, properties |
| `bootstrap` | Idempotent catalogue/counter/owner seed |

The OpenAPI draft is kept unmodified as the contract. The only additional HTTP endpoint is `GET /healthz`, used by the local verifier.

## Main flows

### Menu

`GET /api/v1/menu` reads the current catalogue and returns categories, active items (including `availableStock` and boolean `available = stock > 0`), and active combo offers. Inactive rows remain in the database for pricing/history decisions but are omitted from the public menu.

### Create order

`POST /api/v1/orders` requires `Idempotency-Key` and a JSON body.

1. Validate the key shape and trim/validate the customer name and requested lines. Quantities must be integers in `1..20`, item IDs unique and nonblank, and at least one line is required. Unknown JSON properties and wrong scalar types are rejected rather than coerced.
2. Canonicalize the semantic payload: trimmed customer name plus lines sorted by `itemId`; compute SHA-256 over that canonical JSON. Consequently, merely reordering JSON keys/items is the same request, while a changed customer or quantity is not.
3. In one `READ_COMMITTED` transaction, insert a placeholder idempotency record for scope `ORDER_CREATE`. A competing insert for the same key blocks/fails on the primary key; after rollback the loser reads the committed record and replays it or reports a payload mismatch.
4. Read a catalogue snapshot. Every requested item must exist and be active (`422 UNSUPPORTED_ITEM`), and requested quantity must not exceed current stock (`409 INSUFFICIENT_STOCK`). Creation only checks availability; it does not reserve units.
5. Price the order into immutable lines and discount records. Allocate a durable order number (`C-<sequence>`, seeded at `C-1001`), persist the order as `PENDING_PAYMENT`, store its lines and applied discounts, and serialize the response snapshot into the idempotency row.

If any step fails, the placeholder and partial order/counter writes roll back. A validation, unsupported-item, or stock failure therefore does not burn the idempotency key; the client can fix the request and reuse it. On success, the stored response is returned on later equivalent calls (`201`). Reusing the key with a different canonical payload is `409 IDEMPOTENCY_KEY_REUSED`.

The input may list items in any order; response lines and computed discounts follow request order for lines, and pricing order for discounts. Pricing is covered in detail below.

### Read order

`GET /api/v1/orders/{orderId}` reads the order, its persisted lines, and its discount snapshot. Price or catalogue changes after creation never rewrite an existing order. A malformed UUID is `400 INVALID_ORDER_ID`; a syntactically valid UUID with no row is `404 ORDER_NOT_FOUND`.

### Mock payment

`POST /api/v1/orders/{orderId}/payments/mock` requires `Idempotency-Key`, a valid UUID path, and a JSON body whose only accepted outcome is `APPROVE` or `DECLINE`.

The transaction first locks the order row (`SELECT ... FOR UPDATE`). Locking the order serializes concurrent payment attempts for that order and defines a stable order of states. Idempotency scope is `PAYMENT:<orderId>`; the request hash covers the requested outcome.

| Current status | Requested outcome | Result |
|---|---|---|
| Any | New key + `APPROVE` | Become `PAID`, decrement stock for each line, stamp `paidAt`, create receipt, return `200 APPROVED` and store result under the key |
| `PENDING_PAYMENT` | New key + `DECLINE` | no stock change, no receipt, status unchanged; return `200 DECLINED` with the pending order and store result under the key |
| `PAID` | New key + `APPROVE` | no-op settlement: return `200 APPROVED` with the original `paidAt`; no further stock decrement or receipt insert; store the result under the new key |
| `PAID` | New key + `DECLINE` | `409 ORDER_ALREADY_PAID`; not stored as a successful result |
| Any | Existing key, equivalent outcome | Return the stored outcome/body snapshot, including the original status/order state; no side effects |
| Any | Existing key, different outcome | `409 IDEMPOTENCY_KEY_REUSED` |

Approval of a pending order settles inventory item by item, sorted by `itemId`, using:

```sql
UPDATE menu_items
SET stock = stock - ?
WHERE id = ? AND active = TRUE AND stock >= ?
```

An update count other than one raises `409 INSUFFICIENT_STOCK` with `itemId`, requested quantity, and current available stock. The whole payment transaction rolls back, restoring any earlier decrements from that attempt; the order stays pending, no receipt exists, and no successful idempotency result is stored. Thus retrying the same key later is allowed if stock is replenished. A declined outcome never decrements stock.

`paidAt` is `max(current UTC time, createdAt)`, truncated to microseconds; this avoids a timestamp earlier than creation when tests or hosts use a fixed/stepping clock.

### Receipt

`GET /api/v1/orders/{orderId}/receipt` returns the stored receipt snapshot joined with the order's customer, currency, totals and line names/prices. The receipt row is inserted in the same transaction as the first successful approval, keyed one-to-one by `order_id`, and is never updated. Pending or declined orders return `409 ORDER_NOT_PAID`; unknown orders return `404 ORDER_NOT_FOUND`. Fresh approval keys against an already-paid order do not create another receipt.

### Owner queue

`GET /api/v1/owner/orders` verifies HTTP Basic credentials against the single configured owner row. A missing/malformed header or unknown user/wrong password all return the same `401 UNAUTHORIZED` body with `WWW-Authenticate`. Unknown usernames still execute a PBKDF2 verification against a dummy hash to reduce timing differences.

Only `PAID` orders appear, ordered by `paidAt ASC, orderNumber ASC`; lines are batch-loaded for the matched orders. The optional `status` query defaults to `PAID`; any other value is `400 INVALID_STATUS_FILTER`. Other statuses are not part of the draft contract.

## Pricing and combo allocation

Pricing is a pure service: given requested lines and an active catalogue snapshot it returns priced lines and applied discounts. No database access occurs inside it.

1. Validate/build the base lines in request order. `lineTotalMinor = unitPriceMinor * quantity`; `subtotalMinor` is their sum. Integer arithmetic uses exact operations so overflow cannot silently wrap.
2. Consider only active offers, ordered by **unit saving descending, then offer id ascending**. A unit saving is `firstPrice + secondPrice - bundlePrice`.
3. Track remaining, not-yet-bundled quantity per item. For each offer in that order, if both items have remaining units, apply `pairs = min(remaining[first], remaining[second])` bundles. Each bundle consumes one unit of each item; the offer contributes `pairs * unitSaving` discount. A positive-saving offer is recorded once with bundle count and unit discount. Offers with non-positive saving or missing/inactive sides do nothing.
4. `discountMinor` is the sum of applied bundle discounts; `totalMinor = subtotalMinor - discountMinor`. Line totals remain the regular-price snapshot, so the breakdown is transparent and sums reconcile.

Each physical unit can be part of at most one bundle. Overlapping offers are resolved greedily by the stated order so the result is deterministic and never worse than skipping a positive-saving offer for the units available. For the seed:

- 2 cappuccino + 1 croissant: one pair, discount 100, total 1150.
- 1 cappuccino + 1 croissant: one full pair, total 700.
- 1 cappuccino alone or 1 croissant alone: regular price, no discount.
- 3 cappuccino + 2 croissant: two pairs, discount 200.

The contract does not define overlapping-offer semantics; [ASSUMPTIONS.md](ASSUMPTIONS.md) records why this interpretation was chosen.

## Persistence and invariants

Schema is created by `src/main/resources/db/schema.sql` (`CREATE TABLE IF NOT EXISTS`, Spring SQL initialization runs always). Tables:

| Table | Key/data notes |
|---|---|
| `shop_settings` | single row; currency, currently USD |
| `menu_categories` | stable id, display name, sort order |
| `menu_items` | category FK; name, unit price, currency, stock, active, sort order; checks for nonnegative price/stock |
| `combo_offers` | first/second item FKs, bundle price, active, sort order; check nonnegative bundle price |
| `order_counters` | named counter row `ORDER`, incremented under the transaction that creates the order |
| `orders` | UUID id, unique human order number, customer, status, currency, monetary totals, created/paid timestamps; checks on status, paid timestamp presence and totals |
| `order_lines` | `(order_id, line_no)` PK; item id/name/unit price/quantity/line total snapshot; FK to orders `ON DELETE CASCADE` |
| `order_discounts` | `(order_id, offer_id)` PK; offer name, bundle count, unit discount, total discount snapshot; FK to orders |
| `receipts` | `order_id` PK/FK; issuance timestamp; immutable link to the order's persisted snapshot |
| `idempotency_keys` | `(scope, idem_key)` PK; SHA-256 request hash, response status, serialized JSON response, created timestamp |

Order lines and discounts intentionally do not have a foreign key to mutable menu/offer rows: they are historical facts and must survive later catalogue edits. Order status transitions through rows (`PENDING_PAYMENT` -> `PAID`) only.

`orders` has an index on `(status, paid_at, order_number)` for the owner queue. H2 enforces referential keys and check constraints. Timestamps are `TIMESTAMP(6)` stored as UTC fields and exposed as `Instant` in ISO-8601 `Z` form.

## Concurrency, isolation, and idempotency mechanics

- **Order creation race with same key:** primary-key insertion on `idempotency_keys(scope, key)` is the arbiter; one transaction inserts the finished order and completes the row. The loser catches the duplicate-key condition after rollback, reloads the winner's committed record, and returns the stored response snapshot, or returns conflict if hashes differ.
- **Payment races on the same order:** `SELECT ... FOR UPDATE` on the order serializes outcome checks, stock settlement, receipt creation and idempotency storage. Concurrent first approvals produce one transition; other fresh approval keys see `PAID` and become no-ops. A decline racing an approval is ordered by the lock.
- **Payments across different orders competing for stock:** each row update is conditional on current stock, so total stock never goes negative. Updates are ordered by `itemId` to avoid deadlocks between multi-item orders. If any item is insufficient, earlier stock updates in that transaction roll back.
- **Creation vs payment race:** creation checks current stock without reserving; payment rechecks under conditional updates. Two pending orders may exist for the last unit, but only one approval can succeed. This favors no-reservation simplicity and prevents overselling at settlement; see assumptions.
- **Idempotency record:** a successful create stores status 201 plus response JSON. Payments store 200 plus the `{outcome, order}` snapshot for both approved and declined outcomes. Replay does not recompute price, current order state, or current stock. Idempotency records for failed requests are not retained.
- **Soft-deleted/inactive items:** active menu items/offers are required for new pricing; existing snapshots are unaffected. Offers referencing inactive sides are skipped.

## Storage detail: writable H2 file provider on Windows

The datasource URL deliberately uses `jdbc:h2:rwfile:<path>`, not the stock `jdbc:h2:file:<path>`. H2's stock disk provider uses `Files.isWritable(Path)` to decide whether an existing database is opened read-only. On some Windows configurations that probe reports a writable file as read-only, while opening the file for an actual write succeeds. Opening the seeded database then fails or appears read-only even though the workspace is writable.

The application registers a small custom H2 file provider in `config/H2WritableFilePath` (through the `H2FileSystemEnvironmentPostProcessor` entry in `META-INF/spring.factories`, before any pool creates a connection). It extends H2's `FilePathDisk`, overrides `canWrite()` to attempt an authoritative write-mode channel open on an existing file, and keeps the `rwfile:` prefix in `toString()` because H2 resolves `toRealPath().toString()` again for later operations. Using a distinct scheme ensures that every re-resolution stays on the custom provider; H2 strips the built-in `file:` prefix in a way that could bypass a same-name replacement. The provider uses H2's normal disk storage beneath it, so MVStore file locking and restart persistence still apply to both relative and absolute Windows paths. This was verified with a real file-backed restart (orders/stock/receipts survived). Keep the `rwfile:` prefix when overriding `SPRING_DATASOURCE_URL`; external tools that open the same file directly must use a compatible H2 provider or let the application own the database.

`LOCK_TIMEOUT=15000` avoids immediately failing a concurrent operation while the single-file database arbitrates row locks. The application is intended as one backend process per data file; do not share one file between replicas. The persistence boundary is SQL/JDBC so a production profile can replace H2 with PostgreSQL/MySQL.

## Validation and error model

Error responses have the shape `{"code":"...","message":"...","details":{...}}`; `details` is omitted when not applicable. Error bodies never include stack traces or request contents. Unexpected exceptions are logged as class + message only and returned as a generic `500 INTERNAL_ERROR`.

| HTTP | Code | When |
|---:|---|---|
| 400 | `MALFORMED_REQUEST` | Missing/unreadable JSON body, unknown property, wrong scalar type, invalid enum JSON shape |
| 400 | `IDEMPOTENCY_KEY_REQUIRED` / `INVALID_IDEMPOTENCY_KEY` | Header missing or not 8..128 nonblank characters |
| 400 | `INVALID_ORDER_ID` | Path order ID is not a UUID |
| 400 | `INVALID_PAYMENT_OUTCOME` | Payment body has an outcome other than `APPROVE`/`DECLINE` |
| 400 | `INVALID_STATUS_FILTER`, `INVALID_PARAMETER` | Unsupported owner status filter or bad query parameter binding |
| 409 | `IDEMPOTENCY_KEY_REUSED` | Same scope/key, different canonical payload |
| 409 | `INSUFFICIENT_STOCK` | Creation quantity exceeds stock, or approval cannot settle every line; includes `itemId`, `requestedQuantity`, `availableStock` |
| 409 | `ORDER_ALREADY_PAID` | Fresh payment key requests `DECLINE` on a paid order |
| 409 | `ORDER_NOT_PAID` | Receipt requested for a non-paid order |
| 422 | `VALIDATION_ERROR` | Semantic request validation against the draft's field bounds; `details.fields` maps field paths to messages |
| 422 | `UNSUPPORTED_ITEM` | Item ID is absent or inactive for order creation |
| 404 | `ORDER_NOT_FOUND`, `NOT_FOUND` | Unknown UUID order or unknown route |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | POST body is not `application/json` |
| 405 | `METHOD_NOT_ALLOWED` | Unsupported HTTP method (with `Allow` when available) |
| 401 | `UNAUTHORIZED` | Missing/invalid owner Basic credentials, with `WWW-Authenticate` |
| 500 | `INTERNAL_ERROR` | Unexpected unhandled failure |

Jackson is configured application-wide to reject unknown properties and scalar coercions (for example `"2"` for an integer quantity, `1` for a string, or `0` for a boolean). Validation separates transport-shape errors (`400`) from semantically invalid but well-formed inputs (`422`). Customer names are trimmed before persistence and fingerprinting; blank names and names over 80 Unicode code points are rejected.

## Security and production follow-ups

- Money is integer minor units in application and DB. There is no floating-point conversion.
- Owner credentials are stored as PBKDF2-HMAC-SHA256 with a random 16-byte salt, 210000 iterations and a 256-bit key. Verification compares derived bytes in constant time and rejects malformed/absurd-iteration encodings. The single owner row is seeded from configuration; plaintext demo password exists only in documentation/smoke script for local evaluation.
- HTTP Basic over plain HTTP is used only because the draft specifies Basic for a local demo. Production requires TLS, secret-managed password hash/rotation, rate limiting, audit logging and preferably token/OIDC auth. The demo credentials are not suitable for exposure.
- Input constraints, strict JSON, parameterized SQL, consistent authentication failures, and generic `500` bodies limit injection and information leakage. Logs intentionally omit request bodies and authorization headers.
- The OpenAPI draft leaves some edge-case policies open; [ASSUMPTIONS.md](ASSUMPTIONS.md) documents every chosen behavior and its rationale.

Production extensions outside this assignment: real PSP with webhook idempotency, reservation/expiry or stock-release workflows, refunds/cancellation, multi-currency/price-book versioning, catalogue/admin APIs with audit trail, idempotency retention policy, observability/metrics, and shared-DB transaction/deployment tuning.
