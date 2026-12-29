# fbsDB

**A focused Oracle SQL workspace for Windows.** fbsDB is a Java desktop app, shipped as one JAR, with a Monaco editor, one database session per SQL tab, schema exploration, PL/SQL development tools and a results grid you can investigate and edit.

> In active development. Live SQL features need Windows and a reachable Oracle database; the browser build is a UI preview only.

## Download

Get `fbsdb.jar` from the [latest release](https://github.com/hburaksavas/fbsDB/releases/latest) and run it from the download folder:

```powershell
java -jar fbsdb.jar
```

- Needs Windows x64, 64-bit Java 21 or later and Microsoft Edge WebView2 Runtime. The Oracle JDBC driver is inside the JAR; no Oracle client is required for ordinary TCP connections.
- Compare the file with the attached `.sha256` to check the download.
- Changes are listed in the [changelog](CHANGELOG.md).

### Coming from the .NET app (0.3.0 and earlier)

The Java app reads the saved connection definitions of the .NET app on first use and leaves its settings file unchanged. Passwords must be entered again once. Interface preferences, SQL history and unsaved drafts are kept separately by each app; save open SQL to files before switching.

## What it does

### Connections

- Profiles use host/port/service or SID, a TNS alias, or a custom Oracle Net descriptor. `tnsnames.ora` is found through `TNS_ADMIN`, `ORACLE_HOME\network\admin` and the standard locations; more paths can be added in Settings.
- Saved credentials are encrypted for the current Windows user (DPAPI).
- Each SQL tab has its own session and pending transaction. DEV/TEST/UAT/PROD labels are shown on the editor and its tab.

### SQL editor

- Oracle-aware completion, schema suggestions, snippets, formatting, diagnostics, signature help and hover.
- Bind prompts, execution plans, query cancellation and `DBMS_OUTPUT`.
- REF CURSOR binds (type `REFCURSOR`) and `DBMS_SQL.RETURN_RESULT` results of a PL/SQL block open as result sets. They stay until the tab's next run unless pinned.
- DML waits for an explicit Commit or Rollback. A single top-level DDL asks for confirmation and is refused while a transaction is pending.
- **Ctrl+P** searches open editors, workspace files, loaded Oracle objects, profiles, SQL history, symbols, settings and commands. Most actions described below are palette commands.
- A side editor can show a second document beside the main one, and a tab can be moved into its own window together with its session, fetched rows and pending transaction.
- Files of 524,288 characters or more open in a large-file mode that switches off expensive analysis; the native reader accepts files up to 8 MB.

### PL/SQL development

- **Compare and compile** shows the current server source beside the SQL to compile and requires explicit confirmation. The server revision is checked again just before the DDL.
- **Command window** (**Run → New command window**): type SQL and SQL*Plus style commands, or run a script with `@file` or from the editor above. It runs inside the application, in the tab's session and transaction; `HOST`, `CONNECT` and page layout commands are not available. `CONNECT` ends the input, because what follows it is meant for another session. A spool file is saved through a dialog at `SPOOL OFF` or when the script that started it ends; `SPOOL name APPEND` continues what this window spooled under that name.
- **Test window** (**Run → New test window**, or **Test…** on a procedure, function or package): a PL/SQL block with a table of its variables, their values and their results. Run and Debug use the values in the table, cursors open in Results, and values are never saved. Any SQL tab can be shown as one from Ctrl+P.
- **Debugging** uses `DBMS_DEBUG`: line breakpoints (F9), with a PL/SQL condition if you like (Shift+F9), Continue, Step over/into/out, call stack, watch expressions, and values that can be changed while the call is paused. IN parameters, constants and CLOBs stay read-only. Expressions run in the debugger's own session, so functions in them do not see the paused call's package state. A paused call is aborted after 15 minutes without a step. The account needs `DEBUG CONNECT SESSION`.
- **Profiling** uses `DBMS_PROFILER` and lists unit times and the slowest lines, with marks beside open sources.
- **Run configurations** build a reviewable anonymous block for a procedure or function call, with typed arguments; definitions are saved under `.fbsdb/runs/` without values.
- Package specification and body share one tab (**Alt+O** switches). Outline, breadcrumbs, go to definition, find references, bookmarks and foldable `-- #region` comments work on local source.
- **Call hierarchy**, **structural search** and the **dependency graph** are built from workspace files and open editors. They never query the database and report what they could not analyse, such as dynamic SQL.
- Local refactorings, each previewed and applied as one undoable edit: rename local variable or parameter, change local procedure signature, extract assignments into a procedure, extract subquery into a CTE, move statement up/down and quick fixes for compiler diagnostics.

### Results

- Rows are fetched in pages from the original cursor. Loaded rows can be sorted, filtered, grouped, pivoted, searched and formatted without running SQL again.
- The toolbar shows nine actions by default; the rest are in its overflow menu and in the palette with a `Result: ` prefix.
- Column headers offer copy, format, sort/filter, width, pin/move/hide, statistics and SQL drafts.
- A result can be charted, or compared with a pinned result by its key columns.
- Export to formats including CSV, JSON, SQL INSERT and XLSX, with streaming for large CSV exports.
- CLOB, NCLOB and BLOB values up to 16,384 characters or bytes arrive with the row. Larger ones arrive as a preview and are loaded on demand from the opened cell; Export always writes whole values.

### Editing rows

- The pencil in the result toolbar turns editing on for a single-table result. Rows are identified by primary key, or by ROWID when there is none; if neither is possible the grid says why.
- Change cells directly in the table (double-click, Enter, F2 or typing). Empty text stores NULL.
- Four buttons: **Apply**, **Discard**, new row and delete row. Apply sends every change in one batch; if a statement fails the whole batch is rolled back and the edits stay in the grid.
- Apply never commits. The tab's Commit and Rollback finish the work.

### Database tools

- The **Database** menu holds sessions and locks, top SQL, invalid objects, a search through the data dictionary, scheduler jobs, storage, schema comparison, a schema diagram and DDL files. They use a session of their own. Sessions and top SQL need `SELECT_CATALOG_ROLE`; ending a session needs `ALTER SYSTEM`.
- Only recompiling, cancelling a statement and ending a session act directly, each after a confirmation. Everything else that would change the database opens as a draft.
- **Import CSV or Excel** loads a file into a table inside the tab's open transaction and waits for Commit or Rollback.

### Workspace

- Browse and search SQL and Oracle source files (`.sql`, `.pks`, `.pkb`, `.prc`, `.fnc`, `.trg`). A file remembers its connection profile; opening it never runs its SQL.
- **Project rules** in `.fbsdb/workspace.json` hold extension/type associations, package path pairs, test paths, a default connection, bind definitions and run defaults. No credentials are stored there.
- **Workspace Git** stages, reviews and commits changed workspace files. Nothing is pushed.
- Dockable, resizable panels with layout presets and a layout lock, themes, editor preferences and customizable shortcuts.

Connections and workspaces are stored in `%LOCALAPPDATA%\fbsDB\java\settings.json`. Interface preferences, SQL history and drafts live in the WebView2 profile under `%LOCALAPPDATA%\fbsDB\java-webview2`. The last object list of each connection (names only, no data) is kept in `%LOCALAPPDATA%\fbsDB\java\object-lists`, so that suggestions work before Oracle has sent the current one; the folder can be deleted at any time.

### Error log

Unexpected errors of the app and its interface are written to `%LOCALAPPDATA%\fbsDB\java\logs`, one file per day; **Open log folder** in the command palette shows it. The log stays on the computer and never contains executed SQL, bind values or credentials. Attach the day's file when reporting a problem.

## Tech stack

| Layer | Technology |
| --- | --- |
| Desktop shell | Java 21, SWT, WebView2 |
| Editor and UI | React 19, Vite 6, Monaco |
| Oracle access | Oracle JDBC Thin (`ojdbc11`, `orai18n`) |
| Credential storage | Windows current-user DPAPI |

The UI talks to a private loopback host inside the Java process, through commands and replies defined in `contracts/native-bridge.json`. The host listens on 127.0.0.1 only, under a random path. Monaco and the fonts ship inside the JAR, so the editor needs no network access at runtime.

Closing the window closes its Oracle sessions and rolls back uncommitted work. If the interface stops responding for 120 seconds the host does the same; nothing is replayed. A Commit whose reply is lost is reported as unconfirmed.

## Build from source

You need JDK 21, Node.js and npm. Gradle installs the locked frontend packages, builds the interface and packages everything into one JAR.

```powershell
.\gradlew.bat build
```

```powershell
java -jar build/libs/fbsdb.jar
```

| Option | Effect |
| --- | --- |
| `--desktop-smoke` | Opens the window, waits for the editor and host, closes; non-zero exit on failure |
| `--no-browser` | Runs only the HTTP host and prints its URL |
| `FBSDB_HTTP_PORT` | Overrides the saved local port |
| `FBSDB_JAVA_SETTINGS_PATH` | Uses another settings file, for an isolated run |

`npm run dev` starts a browser preview of the interface; it cannot connect to Oracle. After changing `contracts/native-bridge.json`, run `npm run generate:bridge`.

## Test

| Command | Covers |
| --- | --- |
| `.\gradlew.bat build` | Build plus host, settings, workspace, export and script checks without Oracle |
| `npm test` | JavaScript unit tests |
| `npm run test:ui` | Result grid layout in Edge |
| `npm run test:desktop` | The packaged window with simulated Oracle replies; add suite names to run only those, such as `npm run test:desktop -- review rules` |
| `npm run test:load` | Load scenarios without a database; see [load testing](docs/load-testing.md) |
| `.\scripts\test\test-java-oracle.ps1` | Live Oracle services |
| `.\scripts\test\test-java-oracle.ps1 -Desktop` | The packaged window against live Oracle |
| `.\scripts\test\test-java-oracle.ps1 -DatabaseTools` | The database tools and the import against live Oracle; with `-Desktop` through the interface |
| `.\scripts\test\test-java-oracle.ps1 -Flow` | Editing, debugging, transactions and lost connections through the interface against live Oracle |

The desktop tests open real windows for a few minutes; leave them alone while they run. The Oracle scripts use local SQL*Plus SYSDBA access to create a temporary schema in `FREEPDB1` and drop it afterwards. Reports go to `.artifacts/`.

## Repository map

| Path | Purpose |
| --- | --- |
| `src/` | React workbench, Monaco integration, SQL helpers, results UI |
| `contracts/` | Bridge contract and shared fixtures |
| `java/` | Desktop window, loopback host, Oracle and local services |
| `tests/` | JavaScript, packaged UI and load checks |
| `scripts/` | Test, release and code generation scripts |
| `docs/` | Project documentation |

## Documentation

- [Architecture](docs/architecture.md): document state, workbench modules, the error log, native command handlers and the bridge contract
- [Accepted UI decisions](docs/ui-decisions.md): user-approved product decisions that later changes must keep
- [Product and release](docs/product-and-release.md): product focus, execution acceptance, release gate and publishing
- [CI](docs/ci.md): what runs on pull requests and `master`, and the release workflow
- [Load testing](docs/load-testing.md)
