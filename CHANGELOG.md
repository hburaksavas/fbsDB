# Changelog

## 0.6.0 - 2026-12-26

### New

- **Database** menu, also in Ctrl+P as `Database: …`. Its tools read through a session of their own, apart from the tab's transaction: sessions and locks (with ending a session or cancelling its statement after a confirmation), top SQL with its text and plan, invalid objects and recompiling, search in PL/SQL, views, object and column names, scheduler jobs, storage and statistics.
- **Compare schemas** lists the differences between two schemas, also across two connections, and opens a script for the ones you choose. The script is a draft; statements that drop something are commented out.
- **Schema diagram** draws tables and foreign keys, whole or around one table, and saves as SVG.
- **Write DDL files** writes one file per object into a new folder.
- **Import CSV or Excel** previews the file, matches its columns with a table and loads the rows into the open transaction. Rows that cannot be loaded are listed with their line. A `CREATE TABLE` draft can be made from the file.
- **Chart the result** (bars, lines, area, points) and **Compare with another result** by key columns, in the result toolbar's overflow menu.
- The editor points out UPDATE and DELETE without WHERE, `WHEN OTHERS THEN NULL`, `NOT IN` with a subquery, `LIKE '%…'`, comma joins without a condition and local variables that are never used.

### Changed

- The execution plan shows access and filter predicates, estimated time, temporary space and partitions, notes on costly steps, Oracle's own plan text and the changes since the previous plan of the tab. MERGE can be explained.

### Fixed

- The object window's errors, members and parameters are filled again; they were empty since the move to Java. Column defaults and table statistics are shown too.
- A statement that runs longer than two minutes no longer loses its connection. The connection now waits as long as the statement timeout allows.
- The top of tall dialogs is no longer hidden behind the menu bar.

## 0.5.0 - 2026-12-24

Runs on Windows x64 with 64-bit Java 21 and Microsoft Edge WebView2 Runtime: `java -jar fbsdb.jar`. Settings, connections and saved passwords of 0.4.x stay.

### New and changed

- The startup window with progress steps is back; it was missing since the move to Java. The main window opens maximized when the editor is ready.
- No interface text is smaller than 11 px.
- Open Editors is a tab beside Explorer in the default layout, which leaves more height for connections and objects. A layout you arranged yourself stays; one you never changed is updated once. **Reset panel layout** applies the new default.
- Search Everywhere (Ctrl+P) lists commands before settings.
- **Evaluate the selected expression or subquery** replaces two commands and windows.
- One comparison window covers the clipboard, dropped files and earlier saved versions of the file; it is also wider. **Local history** opens it with the newest version.
- The form definition icon in the bind parameter dialog is easier to see, and two connection buttons have names for screen readers.
- The download is smaller.

### Fixed

- A connection lost during auto commit is reported as an unknown outcome; before, the message said there was no pending transaction.
- The original Oracle error is shown when the connection is lost while a statement runs, not the later "closed connection" error.
- Saving no longer fails when the periodic file check or another program is reading the file at that moment.
- Moving a tab to another window waits for the Git status check instead of refusing the move.
- The PDF preview of a BLOB value opens; the window blocked it.
- Project rules are checked and normalized when they are saved.

### Removed

- Icon themes and icon packs, shortcut hints, the time zone lens, the date format designer, identifier case conversion with the project naming dictionary editor, and pasting column names as multiple cursors.
- The .NET app is no longer in the repository; its last state is the Git tag `winui-final`.

## 0.4.2 - 2026-12-23

- Query results stay reachable in small windows and at higher zoom levels; on narrow panels the inspector opens below the table.
- Better panel and column resizing, drag cancellation and window placement.

## 0.4.1 - 2026-12-22

- Bundles Oracle `orai18n`, which fixes ORA-17056 for additional character sets such as TR8MSWIN1254.

## 0.4.0 - 2026-12-13

fbsDB is now a Java app: one `fbsdb.jar` for Windows x64 with Java 21 and WebView2. The interface is the same. Connection definitions of the .NET app are read on first use; passwords must be entered again.

## 0.3.0 - 2026-12-01

Portable Windows x64 build. Extract the whole ZIP and run `fbsDB.exe`. Needs Microsoft Edge WebView2 Runtime; .NET and the Oracle driver are bundled. The build is not code-signed, so Windows SmartScreen may warn on first launch. Compare the ZIP with the `.sha256` file to check the download.

### PL/SQL development

- Debug a statement with `DBMS_DEBUG`: line breakpoints, Continue, Step over/into/out, call stack and read-only values. Units without debug information are recompiled only after confirmation, never on PROD.
- Profile with `DBMS_PROFILER`: unit times, the slowest lines and time marks beside open sources.
- Call hierarchy, structural search over tables, columns and exception handlers, and an object dependency graph, all built from workspace files and open editors without querying the database.
- Completion ranks values by the type the caret expects, shows real project calls in routine details and names positional arguments. Hovering `EXECUTE IMMEDIATE` previews the joined text; the CASE or analytic function at the caret can be explained with sample rows.

### Results and grid editing

- Cells are edited directly in the table and sent with one **Apply**; a failed batch is rolled back as a whole. Tables without a primary key are edited by ROWID.
- Apply never commits. A Commit whose outcome is unknown is reconciled, and a connection lost during Commit can be recovered.
- A row opens in the vertical view instead of a side panel, and the cell menu can go to a referenced row or show referencing rows. Foreign key values can be picked from the parent table.
- Missing privileges are explained and lock what they do not allow. Zoned values no longer take the session's time zone silently.
- Large LOB values arrive as previews and are loaded in parts on request. Rows copied from another grid can be pasted as new rows.
- The toolbar shows nine actions by default; the others are in its overflow menu and the palette.

### SQL scripts

- A small SQL*Plus subset runs locally and never reaches Oracle: `DEFINE`/`UNDEFINE` with `&name` substitution, `SET DEFINE ON|OFF`, `WHENEVER SQLERROR CONTINUE|EXIT` (the script's continue-on-error default), `DESCRIBE` for tables and views, and `PROMPT`, `REM` and other `SET` lines are skipped. They no longer merge into the next statement.

### Workspace and windows

- A tab can move to its own window together with its session, fetched rows and pending transaction. A side editor shows a second document beside the main one.
- The Git dialog stages, reviews and commits changed workspace SQL files. Nothing is pushed.
- Saved connections can be renamed.

### Reliability

- Unexpected errors of the app and its interface go to a local log under `%LOCALAPPDATA%\fbsDB\logs`, without SQL text, bind values or credentials.
- Grid Apply, user-written checks, grants, triggers and views are tested against a real Oracle database.
- The build resolves the .NET SDK in one place and accepts newer SDK versions.

## 0.2.0 - 2026-11-05

Portable Windows x64 build. Extract the whole ZIP and run `fbsDB.exe`. Needs Microsoft Edge WebView2 Runtime; .NET and the Oracle driver are bundled. The build is not code-signed, so Windows SmartScreen may warn on first launch. Compare the ZIP with the `.sha256` file to check the download.

### Results and grid editing

- Turn row editing on from the result toolbar. Rare tools sit in a pinnable More menu and every edit action is in the command palette.
- The Apply confirmation shows effect, target and a production warning. A running Apply shows what is running, elapsed time and a clear stop.
- Related-record checks before deleting rows, Tab-driven entry, key descriptions, record view and row templates.
- Locale-aware numbers, checkbox columns, value suggestions and date-part edits.
- Unapplied edits kept for another result are announced and can be discarded.

### Editor and workbench

- Editor, results and grid features from the roadmap, plus transaction tools, color previews, a date format designer and a regex workbench.
- Follow-up actions on Oracle failures and guidance in empty result and pending-change states.
- Searchable keyboard shortcut map (`?`), Reset panel layout in the palette and marks on changed settings categories.
- The status bar shows the active connection and the unapplied edit count.

### Accessibility and polish

- Dialog accessibility audit, reduced-motion support and screen-reader announcements for results and edit state.
- A higher-contrast mode, even spacing tokens and delayed loading skeletons.
- Repaired double-encoded Turkish UI strings.

### Reliability

- Monaco and fonts ship inside the app, so the editor needs no network at runtime. The splash stays up until the editor is ready.
- Grid Apply is tested against real Oracle using the statements the grid generates.

## 0.1.0 - 2026-10-31

First tagged version.
