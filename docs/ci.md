# Windows continuous integration

`.github/workflows/windows-ci.yml` runs on pull requests, pushes to the repository's `master` branch, merge-queue events, and manual workflow dispatch. The `Windows validation` job uses `windows-2025`, Node.js 24, and the .NET SDK selected by `global.json`.

The job performs these checks in order:

1. Install JavaScript dependencies with `npm ci`.
2. Reject stale generated bridge files, then typecheck the TypeScript bridge API and the history and query outcome helpers, then check that App.jsx and the Workbench modules use no undefined name (`npm run check:names`).
3. Build the web bundle and reject generated theme-file drift.
4. Run JavaScript tests with console and JUnit reports.
5. Run the load smoke scenarios with budgets enforced.
6. Run the eleven database-independent native smoke projects listed explicitly in `scripts/test/test-native.ps1`.
7. Run the large TNS smoke, `tests/ScaleLoad` with 1,000 aliases and no database.
8. Sync the editor bundle and build the unpackaged Windows x64 application in Release configuration.

The workflow uses read-only repository permissions, does not persist checkout credentials, and pins actions by commit SHA. npm's download cache is keyed by `package-lock.json`. Older in-progress runs for the same PR/ref are canceled. The job has a 30-minute limit.

Reports under `.artifacts/ci/` are uploaded even when a check fails and retained for 14 days. They include JavaScript JUnit output, the load and TNS smoke reports, individual native-project logs, the native JSON summary, and the Windows MSBuild binary log when that build step was reached. They are diagnostics, not a signed application release.

## Local verification

From a Windows checkout with Node.js 24. The scripts find a .NET SDK through `scripts/build/resolve-dotnet.ps1`: the system SDK when it satisfies `global.json` (its version or any newer one), otherwise a workspace-local copy under `.tools/dotnet/` that is downloaded on first use. The two bare `dotnet` commands below need an SDK on `PATH`; without one, use the path that script prints.

```powershell
npm ci
npm run check:bridge
npm run typecheck:bridge
npm run typecheck:domain
npm run check:names
npm run build
npm test
npm run test:load -- --profile smoke --enforce-budgets
.\scripts\test\test-native.ps1
dotnet run --project tests/ScaleLoad/ScaleLoad.csproj -c Release -- tns 1000 1 .artifacts/ci/tns-load.json
node scripts/build/sync-webcontent.mjs
dotnet build native/FbsDb/FbsDb.csproj -c Release -r win-x64 -p:Platform=x64 -p:WindowsPackageType=None
```

The native runner accepts `-DotnetExe <absolute-path>` for a workspace-local SDK and `-ReportDirectory <path>` for an alternate report location. It returns a failure if any allowlisted project fails or the suite does not finish. JavaScript reporter flags can be passed through `npm test -- ...`.

## Release workflow

`.github/workflows/release.yml` runs when a `vX.Y.Z` tag is pushed. It reruns the validation job, rejects a tag that differs from the `package.json` version or has no `CHANGELOG.md` section, builds the portable package and publishes it with its `.sha256` file as a GitHub release. Only this job has write access to the repository. The steps are in [Product and release](product-and-release.md#publishing-a-release).

## Separate integration checks

Hosted validation does not launch the WinUI/WebView2 workbench or connect to Oracle. `npm run test:desktop` remains the isolated desktop integration command. Its interface tests use a simulated bridge; `scripts/test/test-desktop.ps1 -OracleFlowTest` runs the same application against a local, non-production Oracle profile with saved credentials, with nothing faked, and loses the connection through a local relay during Commit and Rollback. `scripts/dev/setup-fbsqa-fixtures.ps1` prepares the local test database for the checks that need grants from another owner, identity columns, triggers and views; those checks report themselves as skipped without it, and `-Remove` undoes it. `OracleLiveRegression` and `OracleLoad` require a configured live database and are intentionally absent from the native CI allowlist; the Oracle mode of `ScaleLoad` does too and is not run by the workflow. No Oracle secret is required by the workflow.

Whether a hosted runner can run the desktop regression is not known yet: the `windows-2025` image readme lists Microsoft Edge and WinAppDriver but not the WebView2 runtime, and says nothing about an interactive desktop. `.github/workflows/desktop-experiment.yml` tries it. It runs only when started by hand (Actions → Desktop experiment → Run workflow), reports the WebView2 version and session, runs `npm run test:desktop` and uploads `.artifacts/desktop-regression/`. Nothing depends on it. If it passes reliably, its steps can move into a job of Windows CI; if it does not, this paragraph should name the reason it found.

To require the workflow before merging, a repository administrator can add `Windows validation` as a required check in the repository's branch rules.

Action and runner references: [setup-node](https://github.com/actions/setup-node), [setup-dotnet](https://github.com/actions/setup-dotnet), [Windows runner image](https://github.com/actions/runner-images/blob/main/images/windows/Windows2025-Readme.md).

## Java JAR validation

`.github/workflows/java-ci.yml` builds the Windows x64 executable JAR on Windows and Linux with Java 21 and Node 24. It runs the shared bridge fixtures, real HTTP host lifecycle checks, JDBC failure checks, profile/TNS/NLS/settings tests, actual disk file/workspace checks and the JavaScript suite. The DPAPI round-trip check runs only on Windows. The Windows job uploads `fbsdb.jar` and its SHA256 file. Linux checks the HTTP host and build, not an SWT desktop window. This workflow has been added locally; a hosted run has not been observed yet.

Live Java Oracle checks remain local: `scripts/test/test-java-oracle.ps1` runs service tests and its `-Desktop` switch drives the actual packaged SWT workbench with an isolated WebView2 profile. They provision and remove a temporary FREEPDB1 schema; neither is run in hosted CI or given production credentials.

### Java full-process restart recovery

Run `./scripts/test/test-java-desktop-restart.ps1` on Windows with Java 21 and WebView2. It builds the JAR, uses isolated settings/WebView2 data, persists an unsaved Unicode draft, requests normal SWT closure, relaunches the process and verifies the same origin and explicit draft recovery without connecting or executing SQL. Use `-SkipBuild` only after a successful current build. Reports and screenshots are under `.artifacts/java-restart/`. This test needs no Oracle account.

### Java export validation

`./gradlew.bat exportChecks` runs database-independent actual CSV/gzip/encoding/cancellation and XLSX ZIP/XML/precision checks. It is included in `build` on both Java CI platforms. `./scripts/test/test-java-oracle.ps1` also checks full CLOB/BLOB export, cursor consumption, cancellation, no Commit, loaded-only XLSX paging and large supplementary-Unicode CLOB input.

`./scripts/test/test-java-export-picker.ps1 -Manual` is an optional interactive fixture: it starts an isolated visible app and prints a `PICKER_WAITING` destination for the real SWT Save dialog. This is not unattended CI and has not yet passed locally; hidden-process dialogs could not be targeted by the available desktop automation surface. Without `-Manual` the process remains hidden.

### Java source review and scripts

`./gradlew.bat sourceScriptChecks` checks source identity, Oracle quoting/comments, statement terminators, single-unit review refusal and late approval without a database; `build` includes it. HTTP lifecycle checks reject nonstreamed script requests before execution. The live Oracle suite covers source review ownership/expiry/single use/stale server/pending-work guards, compiler diagnostics/package/type/trigger, script order/binds/error policies, explicit transaction statements, review nonces, paused Rollback/cancellation and browser expiry. Java host transport tests check interrupted-script completion counts and uncertain pending state without replay. Packaged UI results and their coverage boundary are in [the checkpoint](java-migration-status.md).
