# Workbench architecture

The React workbench runs in WebView2 inside a Java SWT window. Oracle access and local file operations run in the Java process, behind a loopback HTTP host that only this window can reach. The browser preview uses the same UI with native commands disabled.

## Monaco

Monaco ships inside the application bundle and is never downloaded at runtime. `src/monacoEditor.js` is the only module that imports `@monaco-editor/react`; it passes the bundled `monaco-editor` to the loader, whose default would otherwise fetch the editor from a CDN. The module is loaded lazily to stay out of the startup chunk. `monaco-editor` is pinned to an exact version, so upgrades are deliberate.

The native splash (`Splash`, drawn with SWT) opens before the host and WebView2 start and shows their real progress in the theme saved last. The main window loads hidden behind it. The splash stays up until `ui.ready`, or 20 seconds for a page that never reports. The workbench sends it after `src/editorStartup.js` reports the editor presentable, meaning mounted, with SQL colors and fonts loaded and painted, so the user never sees the editor finish loading. That wait is time-limited and cannot fail, so it can never keep the splash up.

## Documents and sessions

`src/documentSessions.js` owns document order, active document identity, content, path, dirty state, disk version, and external-change notices. Every transition runs through `documentSessionsReducer`. `useDocumentSessions` subscribes through React's `useSyncExternalStore`; active editor fields are derived from this state. Asynchronous callbacks read the same store directly, without copies synchronized after a render.

Opening a document updates its contents and active identity in one transition. Tab switches preserve each document's text. Oracle connection state, pending transactions, and query results remain separate from document state and retain their physical tab-session identity.

`DocumentSaves` tracks saves by request ID and document identity. Saves for different documents can overlap; a document has at most one pending save. A reply advances its disk baseline, but clears the dirty flag and resumes a save-and-close action only when the current content still equals the sent content. Replies for closed or moved documents are ignored. Failed or canceled requests release only their own pending save.

External-change notifications are checked against each document's path and disk baseline. They preserve editor text until the user reloads or explicitly keeps it. Keeping a deleted file converts it to a draft. Recovery snapshots read the document store directly.

## Query and result coordination

`src/queryExecution.js` owns Run, Explain, script execution, cancellation, and paging requests. Its ports provide current document/session/result state, editor access, preferences, history, and UI effects. Each operation captures its tab identity once and sends that identity explicitly, including when another tab becomes active before a response arrives. `useQueryExecution` keeps the actions stable while refreshing their ports on each render.

Query ownership, cancellation requests, script runs, cursor requests, and execution snapshots live in one per-workbench operations object. `App` handles presentation and message-driven UI effects using those operation identities.

`DebugExpressions` computes breakpoint conditions and watches. `DBMS_DEBUG` reads and writes single variables only, so the debugger's own session evaluates an expression over typed copies of the variables it names, with the paused session's NLS formats, and rolls back afterwards. Types come from the source (`debugVariables`); an unknown type is taken from the value.

`src/testWindow.js` holds the test window's logic. A test window is an ordinary SQL document with a `testWindow` field (bind types and the unit it calls), so sessions, drafts, the debugger and the profiler treat it like any SQL tab. Values and results live in the tab's result state and are never written to drafts.

`src/commandWindow.js` interprets command window input without knowing about React or the bridge; `src/useCommandWindow.js` connects it to a tab. Statements go through `executeStatement` with the tab named explicitly, so a script keeps its tab when another one comes to the front. Variables and definitions stay in the window's memory, and a statement that used a hidden `ACCEPT` value, also through a script value or a bind, is left out of query history. `src/oracleHighlighting.js` adapts Monaco's SQL grammar to Oracle; `npm run test:ui` compares its colours with `src/oracleLexer.js`.

`src/resultSessions.js` owns result state independently of React renders. It publishes executions while retaining pinned/script results, appends pages only at the expected cursor offset, invalidates consumed or failed cursors, records render timing once, and releases loaded rows. Closed-tab identities prevent late result updates from recreating removed state. `useResultSessions` subscribes to this store using `useSyncExternalStore`.

`SqlTab` in the Java host owns the physical connection, the transaction and the running statement; results are fetched page by page from its cursors.

## Grid editing

Result editing is local until the user applies it. `src/gridEditability.js` decides whether a result can be edited and which columns identify a row; a SELECT is never assumed to be updatable. Rows are found by the primary key when its columns are in the result, otherwise by ROWID: `sql.evaluate` with `withRowIds` reads the executed query again through a wrapper (an inline view with `ROWID` in front), and `src/gridRowIds.js` pairs those ROWIDs with the loaded rows by value. Oracle refuses that read for queries whose rows are not single table rows, and such a result is not editable. `src/gridDrafts.js` holds staged values, where an explicit NULL differs from an empty string. `src/draftStore.js` keeps drafts per tab and source table so they outlive grid remounts; they stay in memory and are never written to disk. `src/dmlPreview.js` builds the parameterized statements sent on Apply. The edit bar (`src/GridEditBar.jsx`) has only Apply, Discard, new row and delete row: cells are changed in the table itself and one Apply sends all of them as a single batch that is rolled back as a whole if any statement fails.

`GridBatch.java` accepts only the three DML shapes the grid generates. It runs them one at a time in the tab's session after a savepoint, stops at the first failure or unexpected row count, and by default rolls back to that savepoint, leaving earlier session work untouched. It never commits and refuses to run while auto commit is on. After a successful Apply the changes wait in the tab's transaction for Commit or Rollback, like any other DML.

## Workbench modules

`src/App.jsx` holds the workbench state, its effects and the functions that act on it. Views that need none of that live in their own modules:

- `SqlResultsView.jsx`, `ConnectionPicker.jsx`, `OracleObjectTree.jsx` and `ResizeHandle.jsx` are ordinary components.
- `workbenchState.js` holds the state whose start value is fixed, in one hook per subject (`useSqlToolState`, `useLayoutState`, …). State that starts from settings or storage stays in `App`.
- `lazyViews.js` declares every view that is loaded on first use.
- `WorkbenchCommandPalette.jsx`, `WorkbenchToolDialogs.jsx`, `WorkbenchEditorDialogs.jsx`, `WorkbenchOverlays.jsx`, `WorkbenchPrompts.jsx`, `WorkbenchEditorWorkspace.jsx` (toolbar, tabs, breadcrumb and the Monaco editor), `WorkbenchResultPanel.jsx` (results, problems and output tabs), `WorkbenchFileMenu.jsx` (the hidden file input and the File, Run and View menus), `WorkbenchActivityRail.jsx` and `WorkbenchFooter.jsx` (the status bar) each export one `render…(ctx)` function. `App` calls it inside its own return and passes the values the markup reads. These are functions, not components, on purpose: they add no component boundary, so state, effects and render order stay exactly as they were when the markup was written inline.
- `WorkbenchNativeMessages.jsx` holds the handler of native host messages. App's mount effect is `useEffect(() => subscribeWorkbenchMessages({ … }), [])`. The object is built when the effect runs, not during the render, because some of the values it passes are declared further down in `App`; it therefore holds exactly the values the effect read when it was written inline.
- `WorkbenchDockPanels.jsx`, `WorkbenchToolbarDefs.jsx` and `WorkbenchManagementContent.jsx` return the values of App's `dockPanels`, `toolbarDefs` and `managementContent` constants, which App builds with them at the same point of its render (`const dockPanels = renderDockPanels({ … })`). Every value they receive is declared above that line.
- `WorkbenchShortcutEffects.js` (window keyboard shortcuts) and `WorkbenchEditorEffects.js` (language providers, diagnostics, the editor context menu and source baseline reviews) hold the bodies of App effects. The effect stays in App with its dependency list, and only its body moves: `useEffect(() => installEditorShortcuts({ … }), [settings.user['editor.shortcuts']])`. As with the message handler, the object is built when the effect runs, so it holds the values the inline body read, and the function's return value is the effect's cleanup.
- `WorkbenchContextActions.js`, `WorkbenchEditorActions.js`, `WorkbenchTabActions.js`, `WorkbenchScriptActions.js` and `WorkbenchResultExports.js` hold the bodies of App functions. App keeps a function of the same name and parameters that passes its values in: `function closeTabs(ids) { return tabActions.closeTabs({ … }, ids); }`. Default values and destructuring stay in App's parameter list, so they are evaluated where they were; the moved body receives the names they bind. The object is built when the function is called, so a function moves only if every `const` it reads is declared before the earliest point the render can call it (calls from effects run after the render). The wrapper of an async function is not async, so it returns the module's promise unchanged.
- `ResultsGridView.jsx` follows the same pattern for `ResultsGrid.jsx`: `renderResultsGridView(ctx)` is the grid's return value.
- `ResultsGridCommands.js` (commands, edits, jumps) and `ResultsGridPointer.js` (keyboard, selection, row and column drags) hold function bodies moved out of `ResultsGrid` with `scripts/refactor/move-functions.mjs --component ResultsGrid`. `ResultsGrid` keeps wrappers of the same name and parameters that pass the grid's values in one `ctx` object.

`scripts/refactor/` holds the tools that made these moves and verify them (see its README): they list which functions can move, write the wrapper and module, and check that putting the moved text back gives the original file byte for byte.

A `render…` function must not call hooks and must not assign to a value it receives. To move more markup out, pass every `App` value the moved lines read and nothing else; a name that is missing from `ctx` is an unresolved identifier, which `tsc --allowJs --checkJs` reports as "Cannot find name". `npm run check:names` runs that check on `App.jsx` and the `Workbench*` modules and fails on any such report; CI runs it.

`SqlResultsView` takes its callbacks in one `actions` prop (`actions={{ onRun, onCancel, … }}`); every other prop is passed as before.

## Error log

`DiagnosticLog` in the Java host appends to one file per day in `%LOCALAPPDATA%\fbsDB\java\logs` (`FBSDB_LOG_PATH` overrides the folder; the desktop tests use it). A file stops taking entries at 2 MB and the ten newest files are kept. Nothing is sent anywhere, and writing never throws.

What is recorded:

- The application start line with the app, Windows and Java versions.
- Exceptions no code caught, on any thread of the Java process.
- A command that fails with a programming error such as `NullPointerException`. Failures that are part of normal work (a refused action, a missing file, an Oracle error) are not logged, because their text can name the user's objects and files.
- Interface errors: `src/errorReporting.js` listens for `error` and `unhandledrejection`, and the error boundary in `main.jsx` reports render failures, through the `ui.logError` command. A session sends at most 25 distinct entries. Chromium's ResizeObserver notice and Monaco's cancelled delays are ignored.

Executed SQL, bind values and credentials are never passed to the log. **Open log folder** in the command palette (`ui.openLogFolder`) shows the folder in Explorer.

## Java host

`Main` starts the HTTP host on 127.0.0.1 under a random path and opens the window. `java-host.js` gives the page `window.fbsdbJavaHost`, which posts commands and streams replies; a heartbeat every 15 seconds keeps the page's session alive, and 120 seconds without one closes it and rolls back uncommitted work.

`BrowserSession` belongs to one loaded page. It validates every command, routes file commands to `SourceFiles`, workspace commands to `Workspace`, connection definitions to `ConnectionStore` and the native dialogs to `WindowsDesktop`. Everything else goes to the `SqlTab` of the sending tab, which owns that tab's connection, transaction, cursors and running statement. Commands of one tab run one at a time; cancel commands skip that queue.

`DatabaseTools` answers the `db.*` commands of a tab through a second connection, opened on first use and closed with the dialog. `BrowserSession` handles them before the tab's queue, so a running statement does not hold them up. `SchemaSnapshot` reads a schema's structure once for the comparison and the diagram; `src/schemaCompare.js` and `src/schemaDiagram.js` do the rest without Oracle. `TableImport` is the exception: it uses the tab's own connection, because the rows belong to its transaction. It works after a savepoint, never commits, and `ImportFile` reads CSV and XLSX row by row.

`SqlTab.patient` raises the socket limit to the statement timeout plus 30 seconds while a statement runs, and restores it afterwards.

## Bridge contract

`contracts/native-bridge.json` defines command names, payload fields, handler ownership, session-resume policy, reply discriminators, and shared data shapes. Additional domain fields are allowed for compatibility; the contract validates the declared fields rather than replacing service-level checks such as path containment, permissions, transaction guards, or SQL classification.

`scripts/generate/generate-bridge-contract.mjs` produces:

- JavaScript runtime schema data in `src/bridge/contract.generated.js`.
- TypeScript payload maps and discriminated reply types in `src/bridge/contract.generated.d.ts`.

The JavaScript bridge validates outgoing commands and incoming replies. The Java host validates commands against the same contract, which is packaged in the JAR.

`src/nativeBridge.d.ts` exposes the typed API to TypeScript callers. `tests/bridge-types.test.ts` verifies valid calls, required payloads, rejected command names, nested bind fields, and reply narrowing. The application remains JavaScript/JSX; this check covers the bridge API rather than claiming to typecheck the entire workbench.

After editing the contract, run `npm run generate:bridge`. `npm run check:bridge` detects stale generated files and runs before the production build. Commit the source contract and generated files together.

## Verification

`npm test` runs JavaScript unit and integration fixtures, including document transitions and saves across tab switches, Save As, closing, external changes, and recovery. `npm run typecheck:bridge` checks the TypeScript API. The Gradle build runs the acceptance and rejection cases of `contracts/bridge-fixtures.json` against the Java validator, and `npm test` runs them against the JavaScript one.

The interface scale is a CSS zoom on the root element. Popups are placed only through `src/popupPosition.js`, which converts screen pixels to style pixels; `scripts/build/monaco-interface-zoom.mjs` does the same inside Monaco during the build and stops it when a Monaco update changes that code. The `popups` suite checks both at three scales.

`npm run test:desktop` runs the interface suites against the packaged JAR. Every suite starts its own application with its own settings file, WebView2 profile and debugger port, three at a time, and the runner stops only the processes it started. The windows are visible, because a hidden window gets almost no animation frames. Reports stay under `.artifacts/desktop-regression/`. `npm run test:desktop -- theme` is a separate contrast audit of the interface colors.

The suite uses real Monaco, UI shortcuts/controls, the native bridge, and native disk persistence. A document-start fixture supplies predetermined picker selections inside the test directory and can delay genuine save replies. It does not fabricate file replies or file writes. Oracle execution/connection commands and file paths outside the test directory are blocked. Native Windows picker interaction is explicitly excluded from the coverage report. Recovery is tested across renderer reloads.

`tests/nativeCdp.mjs` provides bounded debugger calls and browser-error-aware waits. The suite waits for the initial native navigation to commit before reloading with its fixture; a newly advertised debugger URL alone does not establish that a document has loaded. Every run writes scenario results and bounded metadata-only command/reply diagnostics to `report.json` under its artifact directory.

## Review follow-up boundaries

`connectionLifecycle.js` owns connection/authentication/switch/disconnect/transaction actions through current ports; `useConnectionLifecycle` keeps callbacks stable without retaining stale tab state. `QueryHistoryDialog` owns history presentation, `queryHistory.js` owns retention and profile exclusions, and `localPersistence.js` reports local write failures including draft recovery. The native message subscription remains in App; this is an incremental extraction, not a complete rewrite of the application.

`npm run typecheck:domain` checks history retention and query outcome helpers using strict JavaScript/JSDoc types in addition to the generated bridge API. It does not claim full React or coordinator type coverage.

`HostMemory` lets the JVM shrink its heap while it runs, since a JAR cannot carry JVM options: lower free-heap ratios and a periodic collection. There is deliberately no upper limit, so a large export is not cut short. Replies are written to the stream as JSON is formed (`Contract.write`); do not turn a whole reply into a string first.
