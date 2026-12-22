# Test report and verification

Verified on 2026-12-22 with Java 17.0.2, Maven 3.9.7, Spring Boot 2.7.18, H2 2.2.224, on Windows.

## Automated suite

Command: `mvn test`. Final result: **BUILD SUCCESS — 14 tests run, 0 failures, 0 errors, 0 skipped**.

| Test class | Tests | What is covered |
|---|---:|---|
| `CoffeeShopApiIntegrationTest` (Spring Boot random-port server + real H2) | 5 | Reference order through create, idempotent replay/pay, approve/decline/reapprove/paid-decline, receipt, owner queue and auth; insufficient stock rollback and key reuse after failed approval; concurrent approvals for the last unit; concurrent same-key order creates; semantic/transport validation and error codes |
| `PricingServiceTest` (pure unit tests) | 6 | Seeded combo on the reference order; one bundle per complete pair/unit reuse prohibition; regular price with one side or too few units; exact arithmetic at large quantities; overlapping offers and non-positive savings; inactive offers |
| `PasswordHasherTest` | 3 | Configured demo credential verifies; salted hashes differ and verify; malformed/excessive-cost encodings rejected |

Important assertions in the integration suite:

- Two cappuccinos + one croissant produce subtotal `1250`, discount `100`, total `1150`, with regular-price line snapshots and one applied-offer allocation.
- A repeated create key returns the original order; the same key with a changed payload conflicts; concurrent creates with the same key produce one order and both clients observe a stable successful response.
- Declining leaves the order `PENDING_PAYMENT` and stock untouched. Repeating the decline key returns the stored declined result even after another key approves. A fresh approval key for an already-paid order returns the existing paid snapshot without restocking changes or a second receipt.
- Two concurrent approvals for the last unit allow exactly one settlement; the other reports insufficient stock and does not oversell.
- An approval that fails on a later line restores earlier decrements; the failed key is reusable after stock is available again.
- Receipt for an unpaid order is `409`; paid receipt snapshot contains the expected totals/customer/lines and stable paid time. Owner Basic auth rejects missing/wrong credentials; the paid queue is ordered and excludes pending orders.
- Strict JSON and validation checks include unknown fields, wrong scalar types (e.g. string quantity), malformed bodies, missing/blank idempotency keys, non-UUID IDs, invalid status filter, invalid payment outcome, unsupported item, duplicate items, bounds, unsupported media type, unknown method/route.

## Executable jar and live HTTP smoke test

The final repository build was exercised with [scripts/verify.ps1](../scripts/verify.ps1), which runs Maven tests, packages the executable jar, starts it on port `18082` against an isolated file-backed H2 URL (`rwfile:`), waits for `/healthz`, runs [scripts/smoke_test.py](../scripts/smoke_test.py), and terminates the process.

Final run summary:

```text
Tests run: 14, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
...
BUILD SUCCESS
Built dist\coffee-shop-backend.jar
PASS - 7 groups; order C-1001 (dbb0c57a-510c-474c-8e11-8da414dd56e2) paid 1150 USD cents
Verification passed: tests, executable jar, and live HTTP smoke test.
```

The Python smoke script uses only the standard library and validates seven groups over real HTTP: menu/seed data, create with combo pricing, create idempotency and payload conflict, decline/replay/approve/noop approval semantics, receipt, owner queue/auth, and post-payment stock. It printed `PASS - 7 groups` and reported `C-1001` paid at `1150` USD cents. See [the full verification log](../scripts/README.md) for what the script exercises; logs from the authoring run are not part of the distribution.

### Restart persistence check

A separate manual run against the packaged jar with a disposable absolute Windows path under the custom `rwfile:` provider created two paid orders (`C-1001`, `C-1002`, each total `1150`), stopped the JVM, and started a second JVM on the same database file. The restarted process returned both orders and their receipts with stable timestamps, and the menu showed post-payment stock `cappuccino=6`, `croissant=6`, `cookie=12` (initial 10/8/12 less the two paid orders' usage). This confirms writable file storage on Windows (rather than false read-only detection), restart persistence, durable idempotency/order numbers, and non-reseeding of stock. The smoke-test run above uses a new disposable database and therefore starts again at opening stock and order `C-1001`.

## What was not executed here

- `docker compose build/up` and `docker build` were **not run** because the Docker CLI reported no reachable daemon in this environment (`npipe:////./pipe/dockerDesktopLinuxEngine`). [Dockerfile](../Dockerfile) and [compose.yaml](../compose.yaml) are supplied as standard multi-stage definitions and should be built once in a Docker-enabled environment before publishing an image.
- No real payment provider, browser frontend, load/performance test, or multi-instance deployment is part of this assignment slice; they are intentionally outside scope.
- The test suite does not claim production-grade penetration testing. Security-relevant behavior covered here is input validation, parameterized persistence, credential hashing/verification, uniform auth failures and safe error bodies.

## Reproduce

With JDK 17 and Maven on `PATH`:

```powershell
.\scripts\verify.ps1
```

or individually:

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-17'
mvn test
.\scripts\build.ps1 -SkipTests
.\scripts\run-local.ps1 -Port 8080
# in a second terminal against a disposable server:
python scripts\smoke_test.py --base-url http://127.0.0.1:8080
```

`verify.ps1 -Port <free-port>` changes the verifier port. The verifier leaves its logs/database under `.task_tmp/verify` for inspection; that directory is ignored by git and safe to delete. The smoke script expects the documented demo owner credentials unless `--owner-username`/`--owner-password` (or the matching environment variables) are supplied.
