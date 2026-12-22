# Helper scripts

These helpers target Windows PowerShell 5.1+/PowerShell 7 and are wrapped by `.cmd` files for `cmd.exe`. JDK 17 and Maven must be available on `PATH` (or passed explicitly by parameter for `verify.ps1`/`run-local.ps1`).

| Script | Purpose |
|---|---|
| `build.ps1` / `build.cmd` | `mvn clean package`, then copy the executable jar to `dist/coffee-shop-backend.jar`. `-SkipTests` skips only the test execution. |
| `run-local.ps1` / `run-local.cmd` | Run the built jar. `-Port 8080` sets the port; `-DatabasePath C:\some\dir\coffee` uses an isolated absolute H2 `rwfile:` database; `-Java <path>` selects a Java executable. Default data is `data\coffee.mv.db` under the repository root. |
| `verify.ps1` / `verify.cmd` | Run `mvn test`, package, start the jar on a disposable database at `.task_tmp\verify` on port `18081` by default, wait for `/healthz`, run the smoke test, and stop the process. Parameters: `-Port`, `-Maven`, `-Java`, `-Python`. |
| `smoke_test.py` | Standard-library Python 3 live API smoke test. Defaults to `http://127.0.0.1:8080`; options `--base-url`, `--owner-username`, `--owner-password` (or `COFFEE_OWNER_USERNAME`/`COFFEE_OWNER_PASSWORD`). It creates orders and consumes stock; run against a fresh/disposable database. |

The live smoke script covers seven groups: menu/seed data; create and combo pricing; create idempotency replay and payload conflict; decline, replay, approve, and fresh-key approval no-op; receipt; owner queue/auth; and post-payment stock. It prints `PASS - 7 groups; order ...` on success and exits non-zero on a failed assertion.
