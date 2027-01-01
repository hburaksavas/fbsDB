# Changelog

## 0.7.4 - 2027-01-02

### Removed

- Five side features: creating related files (test, migration and example drafts) for a package, the reference review before deleting a local procedure or parameter, the completion sound, tab groups, and the export of column metadata as JSON or as an extra XLSX sheet. Find references, the taskbar signal for long queries, selecting several tabs and the exports themselves stay.

## 0.7.3 - 2027-01-01

### Changed

- The first object list of a connection is usable sooner: tables, views, packages and routines appear as soon as they are read, and synonyms, database links and constraints follow. Constraints, the slowest part, are read at the same time in a second short-lived Oracle session. The log file says how long each part took.

## 0.7.2 - 2027-01-01

### Removed

- The notes that the editor changed since the last execution, in the status line, tab preview and results.
- Moving a tab to another window, and with it the second window. The side editor still shows two documents at once. Unsaved SQL that a second window of an earlier version left behind is offered on the next start.

### Changed

- The application gives unused memory back to Windows. The Java part reserved several hundred MB from the start and, after large object lists, kept up to a few GB until it was closed; it now shrinks within about 15 seconds of quiet. Object lists are sent as they are formed, without extra copies. Java options given on the command line still win.
- Code suggestions put the best name match first: a table or column typed in full, then names that start with the typed text, then names whose initials match, then matches inside a name. Typing `cls` offers `CLS` and `CLS_NAME` before `CUSTOMER_LINE_STATUS`. Usage and expected type only order equally good matches. After `FROM`, a schema that starts with the typed text still comes before its tables.

### Fixed

- On large databases a table could be missing from the suggestions after typing on: the first letter matched more names than one list holds, and the editor only narrowed that list down. The list is now asked for again.
- Enter in the connection list was sometimes lost: when it followed the typed text at once, or came before the saved connections had loaded just after the start. The typed connection now opens in both cases, and the list says while it is loading.

## 0.7.1 - 2026-12-30

### New

- The TNS alias of a connection is chosen by typing: the list narrows down by alias, host, service or file name, in any word order, and works with the arrow keys and Enter. The TNS sources list has the same filter.

### Changed

- The object list of a connection is kept for each Oracle user, in memory and on disk. Connecting shows the last known list at once and reads the current one in the background; another tab on the same connection uses a list that is less than five minutes old without reading it again, unless DDL ran in the app since. **Refresh Oracle objects** always reads it. The files hold schema, object and target names only, in `%LOCALAPPDATA%\fbsDB\java\object-lists`, and are deleted with their connection.
- After `INSERT`, `UPDATE`, `DELETE` or `MERGE` the result panel says what happened, for example "3 rows updated in EMPLOYEES", and whether it is not committed, committed or rolled back. The line follows a later Commit or Rollback. A statement that changed no rows is shown as a warning. Oracle still keeps a transaction and a table lock open after it; the notice says so and offers **Roll back** when nothing else is pending.

### Fixed

- Code suggestions did not appear on databases with tens of thousands of objects: each keystroke searched the whole object list once per package, procedure and function. With 80,000 objects in 100 schemas a request now takes well under a tenth of a second.
- The object list of a large or distant database was given up after 12 seconds, which left the editor without table and package names. It may now take up to 100 seconds for each kind of object, is read in a session of its own so that the tab can be used meanwhile, and no longer fails as a whole when only constraints or database links cannot be read.
- The count on the **Results** tab was always 0 after a data change. It now shows the affected rows.
- PL/SQL blocks were summarized as "-1 rows affected" and DDL as "0 rows affected" beside the statement, in the run console, the script window and the query history.

## 0.7.0 - 2026-12-29

### New

- **Command window.** SQL, PL/SQL and SQL*Plus style commands line by line, with a transcript, in the tab's own Oracle session: `@file` and `@@file` with values, `EXEC`, `VARIABLE`/`PRINT` (also for `REFCURSOR`), `DEFINE`/`ACCEPT` and `&name`, `DESCRIBE`, `SHOW ERRORS`, `SPOOL`, `COLUMN` and `WHENEVER SQLERROR`. Open one with **Run → New command window**; `HELP` lists the commands. DDL still asks first and PL/SQL sources keep their review.
- **Test window.** A SQL tab with a lasting table of its variables under the editor: name, type, value and what each one held after the run, with **Run** and **Debug** beside it. Open one with **Run → New test window**, or with **Test…** in the menu of a procedure, function or package, which writes the calling block. The block can be edited; its binds and the table stay in step. Variable values are never saved.
- **REF CURSOR results.** A PL/SQL block can open its cursors in the result grid: choose the type `REFCURSOR` for a bind, or write `OPEN :rc FOR …`, which is recognized by itself. Several cursors get a result set each, with paging and export. Results returned with `DBMS_SQL.RETURN_RESULT` are shown the same way.
- **Debugger:** breakpoints can have a condition (Shift+F9), watch expressions are computed at every pause, and a click on a value changes it in the paused call. Fields of records declared in the unit are listed.
- Run configurations accept `SYS_REFCURSOR` output parameters and function results, and the **Call block** template of a routine returns its cursors as results.

### Changed

- The line under the result table shows only the sum, average, minimum and maximum of one numeric column. The selection count, also in the status bar, and the note about aggregates are gone.
- Numbers in results have no thousands separator unless **Thousands separator** is turned on in the result's appearance menu or in Settings.

### Fixed

- Menus, tooltips, previews and editor suggestions opened away from their place when the interface scale was not 100%.
- The result cell menu opens at the pointer; near the bottom it opens upwards from it. Before, it moved up by a fixed height.
- A tooltip over a wide area appears at the pointer. It no longer opens on a control that only received the focus after a click, or stays after its control is gone.
- SQL colours no longer turn inside out after an apostrophe in a `q'[…]'` literal or a `[`, which large packages were most likely to contain. Lines up to 20,000 characters keep their colours in files over 512 KB, and more Oracle and PL/SQL words are coloured.
- Semantic symbol highlighting works up to 512 KB instead of 100,000 characters. Above 100,000 it colours the source's own names only.
- `WITH FUNCTION …` queries and `CREATE JAVA SOURCE` are no longer split at their inner semicolons.
- Breakpoints stay on their lines after another tab was shown. Before, they moved to the end of the source.
- A Java source that does not compile reports its errors instead of looking created.
- A debugged call is no longer cut off by the statement timeout while it is paused. It ends after 15 minutes without a step.
- A stopped or failed statement that changed nothing is no longer reported as pending work. Before, it blocked the next DDL in a command window and turned auto commit off.
- Monaco's bundled DOMPurify 3.2.7 is replaced with 3.5.2.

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
