# Continuous integration

`.github/workflows/ci.yml` runs on pull requests, pushes to `master`, by hand, and as the first job of a release. It uses Java 21 and Node.js 24 and needs no Oracle database.

| Step | Windows | Linux |
| --- | --- | --- |
| `gradlew build`: web bundle, `fbsdb.jar`, and the host, settings, workspace, export and script checks | yes | yes |
| Stale generated files, bridge and domain types, undefined names | yes | |
| `npm test` | yes | yes |
| Load smoke scenarios with budgets enforced | yes | |
| `npm run test:ui`: result layout in Edge | yes | |

Linux checks the build and the loopback host, not the desktop window. The Windows job uploads `fbsdb.jar` with its SHA-256 file; both jobs upload `build/reports/`. Permissions are read-only, actions are pinned by commit, and an older run for the same pull request is cancelled.

## Release workflow

`.github/workflows/release.yml` runs when a `vX.Y.Z` tag is pushed. It reruns the checks above, rejects a tag that differs from the `package.json` version or has no `CHANGELOG.md` section, builds the JAR and publishes it with its `.sha256` file as a GitHub release. Only this job has write access to the repository. The steps are in [Product and release](product-and-release.md#publishing-a-release).

## Checks that stay local

Hosted runs never open the desktop window or connect to Oracle. Run these on Windows with Java 21 and WebView2; the Oracle ones also need a local `FREEPDB1` and create and drop their own schema.

| Command | Covers |
| --- | --- |
| `npm run test:desktop` | Interface suites against the packaged JAR with simulated Oracle replies |
| `scripts/test/test-java-oracle.ps1 -Desktop` | The packaged window against live Oracle. `-CommandWindow` runs only the command window actions: editor text, Stop, the spool dialog and stored Java. `-RuntimePlan` adds executed plans, profiler and debugger |
| `scripts/test/test-java-oracle.ps1 -WindowTransfer` | Moving tabs with open transactions between windows |
| `scripts/test/test-java-oracle.ps1 -DatabaseTools` | Database tools and import. `-Desktop` runs them through the interface, including the script of a schema comparison |
| `scripts/test/test-java-oracle.ps1 -Flow` | Editing, debugging, transactions and a connection lost during Commit and Rollback, through the interface |
| `scripts/test/test-java-desktop-restart.ps1` | Closing and reopening the app with an unsaved draft. `-MultiWindowCrash` kills its own test process instead |
| `scripts/test/test-java-windows.ps1` | Two windows and their closing order |
| `scripts/test/test-java-templates.ps1` | Workspace templates with the real Windows dialogs |
| `scripts/test/test-java-export-picker.ps1 -Manual` | The real Save dialog; a person has to answer it |

Reports go to `.artifacts/`.
