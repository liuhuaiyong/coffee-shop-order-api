# Coffee Shop — Order & Checkout Backend

A self-contained Spring Boot 2.7 / Java 17 backend for the supplied coffee-shop OpenAPI draft. It stores the menu, prices orders (including combo discounts), handles mock payments atomically against inventory, issues receipts, and exposes the owner's paid-order queue.

The API contract is [docs/openapi.yaml](docs/openapi.yaml), a byte-for-byte copy of the supplied draft. Design and policy decisions are in [docs/DESIGN.md](docs/DESIGN.md) and [docs/ASSUMPTIONS.md](docs/ASSUMPTIONS.md); test evidence is in [docs/TESTING.md](docs/TESTING.md).

## Quick start

Requirements: Java 17+ to run the jar. Maven and a JDK are needed only to rebuild/test. Python 3 is needed only for the optional live smoke test.

### Run the included executable jar

```powershell
java -jar .\dist\coffee-shop-backend.jar
```

```bash
java -jar dist/coffee-shop-backend.jar
```

The service listens on `http://127.0.0.1:8080` and creates its H2 data file under `./data/` on first start. The seed catalogue is inserted automatically and only missing seed rows are restored on later starts; stock and orders are never reset.

Local demo owner for the `GET /api/v1/owner/orders` endpoint is HTTP Basic:

| Username | Password |
|---|---|
| `owner` | `coffee-owner-demo-2026` |

These are **demo credentials**; override both values for any shared deployment (see [Configuration](#configuration)).

### Build and test from source

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-17'
.\scripts\build.ps1          # clean package, tests, copy jar to dist\
.\scripts\run-local.ps1      # run dist\coffee-shop-backend.jar on :8080
```

```bash
mvn clean package
java -jar target/coffee-shop-backend.jar
```

`build.ps1` runs tests by default; pass `-SkipTests` only when packaging an already-tested tree. Direct Maven equivalents (`mvn test`, `mvn package`) work as usual; this repository does not include a Maven wrapper.

To run tests, build, and exercise the real HTTP API end to end:

```powershell
.\scripts\verify.ps1         # uses :18081 and an isolated database in .task_tmp\verify
```

The verifier runs Maven tests, packages the jar, starts it on a disposable database, runs [scripts/smoke_test.py](scripts/smoke_test.py), and stops the process. The smoke test also works against a manually started, **disposable** server: `python scripts/smoke_test.py --base-url http://127.0.0.1:8080`. It consumes demo stock and writes orders.

## API at a glance

| Method | Path | Auth | Purpose |
|---|---|---|---|
| `GET` | `/healthz` | none | Liveness check: `{"status":"ok"}` (operational extension, not in the draft contract) |
| `GET` | `/api/v1/menu` | none | Categories, active menu items with current stock, active combo offers |
| `POST` | `/api/v1/orders` | `Idempotency-Key` | Create a `PENDING_PAYMENT` order and price snapshot |
| `GET` | `/api/v1/orders/{orderId}` | none | Read the current order state |
| `POST` | `/api/v1/orders/{orderId}/payments/mock` | `Idempotency-Key` | Simulate `APPROVE` or `DECLINE` |
| `GET` | `/api/v1/orders/{orderId}/receipt` | none | Immutable receipt for a paid order |
| `GET` | `/api/v1/owner/orders?status=PAID` | HTTP Basic | Paid-order queue ordered by `paidAt`, then `orderNumber` |

All monetary amounts are integer minor units (`long`, USD cents in the seed data); the service never uses floating point for money. Timestamps are ISO-8601 UTC strings with microsecond precision.

### Reference flow

Create a `PENDING_PAYMENT` order. One combo (`cappuccino` + `croissant`, normally `450 + 350 = 800`) bundles for `700`; two cappuccinos and one croissant therefore cost `900 + 350 - 100 = 1150`.

```bash
curl -sS -X POST http://127.0.0.1:8080/api/v1/orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: create-alex-0001' \
  -d '{"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":2},{"itemId":"croissant","quantity":1}]}'
```

The response is `201 Created`:

```json
{
  "id": "7d1a8a89-4daf-4e4e-ae7f-b88fba8a8f01",
  "orderNumber": "C-1001",
  "customerName": "Alex",
  "status": "PENDING_PAYMENT",
  "currency": "USD",
  "lines": [
    {"itemId":"cappuccino","name":"Cappuccino","unitPriceMinor":450,"quantity":2,"lineTotalMinor":900},
    {"itemId":"croissant","name":"Croissant","unitPriceMinor":350,"quantity":1,"lineTotalMinor":350}
  ],
  "subtotalMinor": 1250,
  "discountMinor": 100,
  "totalMinor": 1150,
  "createdAt": "2026-01-15T10:00:00.123456Z",
  "paidAt": null
}
```

Use the returned `id` as `ORDER_ID`:

```bash
# Approve payment; a DECLINE would leave this order PENDING_PAYMENT.
curl -sS -X POST "http://127.0.0.1:8080/api/v1/orders/$ORDER_ID/payments/mock" \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: pay-alex-0001' \
  -d '{"outcome":"APPROVE"}'

# 200 payment result: {"outcome":"APPROVED","order":{... "status":"PAID","paidAt":"..."}}

curl -sS "http://127.0.0.1:8080/api/v1/orders/$ORDER_ID/receipt"

# Owner queue (all query parameters optional; status may only be PAID)
curl -sS -u owner:coffee-owner-demo-2026 \
  'http://127.0.0.1:8080/api/v1/owner/orders?status=PAID'
```

Repeat either POST with the same `Idempotency-Key` and equivalent payload to get the stored result without repeating side effects. Reusing a key with a different payload is `409 IDEMPOTENCY_KEY_REUSED`. A fresh approval key against an already-paid order is an idempotent no-op (`200 APPROVED`, same `paidAt`), not a second charge or stock decrement.

## Seed data

| Category | Item | Unit price | Opening stock |
|---|---|---:|---:|
| `beverages` / Beverages | `cappuccino` / Cappuccino | 450 | 10 |
| `bakery` / Bakery | `croissant` / Croissant | 350 | 8 |
| `bakery` / Bakery | `cookie` / Cookie | 250 | 12 |

| Offer | Items | Bundle price | Saving per pair |
|---|---|---:|---:|
| `coffee-pastry` / Coffee and pastry | one `cappuccino` + one `croissant` | 700 | 100 |

Currency: `USD`. Stock changes only when a mock payment is approved. See [docs/ASSUMPTIONS.md](docs/ASSUMPTIONS.md) for interpretation of ambiguous edge cases.

## Configuration

Spring Boot relaxed environment binding is used; no secrets are stored in the database in plaintext. Defaults live in `src/main/resources/application.yml`.

| Environment variable | Default | Notes |
|---|---|---|
| `PORT` | `8080` | HTTP port |
| `SPRING_DATASOURCE_URL` | `jdbc:h2:rwfile:./data/coffee;MODE=MySQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=15000;DB_CLOSE_ON_EXIT=FALSE` | File-backed H2, relative to process working directory. **Keep the `rwfile:` scheme**: it selects the app's writable-file H2 provider, which avoids false read-only detection on some Windows configurations (see design notes). |
| `COFFEE_OWNER_USERNAME` | `owner` | Config-managed owner account name |
| `COFFEE_OWNER_PASSWORD_HASH` | Demo PBKDF2 hash in `application.yml` | Format `pbkdf2-sha256$iterations$base64(salt)$base64(derivedKey)`; never configure a plaintext password |

At startup the owner row is upserted from the configured username and hash. Changing either value replaces the local demo owner on the next start. To change the password, generate a PBKDF2-HMAC-SHA256 hash with a random salt (210000 iterations, 256-bit key, 16-byte salt) in the format above and set `COFFEE_OWNER_PASSWORD_HASH`.

## Container image

The repository includes a multi-stage [Dockerfile](Dockerfile) (Maven build, non-root JRE runtime, persistent `/app/data`) and [compose.yaml](compose.yaml):

```bash
docker compose up --build -d
docker compose logs -f coffee-shop
curl http://127.0.0.1:8080/healthz
docker compose down       # keep data volume
docker compose down -v    # also remove demo data
```

Compose publishes `${HOST_PORT:-8080}` and persists H2 data in the `coffee-data` named volume. Without further configuration the container uses the application demo owner defaults. To override them, copy `.env.example` to `.env` (optional `env_file` in Compose) and replace the hash; the file is not baked into the image. This optional `env_file` syntax requires Docker Compose 2.24 or newer. The container definitions were not executed in the authoring environment because no Docker daemon was available; the executable jar and its live HTTP flows were verified directly. See [docs/TESTING.md](docs/TESTING.md).

## Project layout

| Path | Contents |
|---|---|
| `src/main/java/com/coffeeshop` | Application code by capability: `catalog`, `pricing`, `order`, `payment`, `receipt`, `owner`, plus `common` and `config` |
| `src/main/resources/db/schema.sql` | H2 DDL: catalogue, orders, receipts, idempotency records, constraints/indexes |
| `src/main/resources/application.yml` | Datasource, JSON strictness, demo owner and server defaults |
| `src/test/java` | Integration and pure unit tests |
| `docs/` | Contract copy, design, assumptions, test report |
| `scripts/` | Build/run/verify PowerShell helpers with `.cmd` wrappers, plus the stdlib Python smoke test |
| `dist/coffee-shop-backend.jar` | Prebuilt executable Spring Boot jar |

## Error shape and operational notes

Errors are JSON with `code`, `message`, and optional `details`; validation failures put per-field messages under `details.fields`, and stock conflicts include `itemId`, `requestedQuantity`, and `availableStock`. Codes distinguish malformed requests (`400`), conflicts (`409`), semantic validation (`422`), missing orders (`404`), unsupported media types (`415`), and invalid owner credentials (`401`). See [docs/DESIGN.md](docs/DESIGN.md#error-model).

The service is a single-node modular monolith: one instance owns its H2 file and uses database row locks/conditional updates for concurrency. For multi-instance production deployment, replace H2 with a shared SQL database and replace the mock payment adapter and demo Basic auth accordingly; the service and persistence boundaries were chosen to keep those changes local.
