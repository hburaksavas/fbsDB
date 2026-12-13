# Java bridge workflow inventory — 2026-12-13

This inventory accounts for all 130 commands in the shared bridge contract. An entry point is not an acceptance result. Use the checkpoint for actual test evidence. The migration remains incomplete; the current WinUI release is unchanged.

| Command | Java host state |
| --- | --- |
| `analysis.begin` | Entry point implemented; workflow acceptance tracked separately |
| `analysis.end` | Entry point implemented; workflow acceptance tracked separately |
| `completion.cancel` | Entry point implemented; workflow acceptance tracked separately |
| `completion.definition` | Entry point implemented; workflow acceptance tracked separately |
| `completion.metadata` | Live column, type and package metadata passed |
| `completion.objectAnalysis` | Entry point implemented; workflow acceptance tracked separately |
| `completion.objectDraftMetadata` | Entry point implemented; workflow acceptance tracked separately |
| `completion.plscope` | Entry point implemented; workflow acceptance tracked separately |
| `completion.systemObjects` | Entry point implemented; workflow acceptance tracked separately |
| `completion.vocabulary` | Entry point implemented; workflow acceptance tracked separately |
| `connection.connect` | Entry point implemented; workflow acceptance tracked separately |
| `connection.rename` | Entry point implemented; workflow acceptance tracked separately |
| `connection.delete` | Entry point implemented; workflow acceptance tracked separately |
| `connection.disconnect` | Entry point implemented; workflow acceptance tracked separately |
| `connection.list` | Entry point implemented; workflow acceptance tracked separately |
| `connection.nls.save` | Entry point implemented; workflow acceptance tracked separately |
| `connection.nls.test` | Entry point implemented; workflow acceptance tracked separately |
| `connection.organization` | Entry point implemented; workflow acceptance tracked separately |
| `connection.save` | Entry point implemented; workflow acceptance tracked separately |
| `connection.setGroup` | Entry point implemented; workflow acceptance tracked separately |
| `connection.test` | Entry point implemented; workflow acceptance tracked separately |
| `file.activate` | Entry point implemented; workflow acceptance tracked separately |
| `file.bindConnection` | Entry point implemented; workflow acceptance tracked separately |
| `file.history.list` | Entry point implemented; workflow acceptance tracked separately |
| `file.history.read` | Entry point implemented; workflow acceptance tracked separately |
| `file.new` | Entry point implemented; workflow acceptance tracked separately |
| `file.open` | Entry point implemented; workflow acceptance tracked separately |
| `file.openPath` | Entry point implemented; workflow acceptance tracked separately |
| `file.poll` | Entry point implemented; workflow acceptance tracked separately |
| `file.save` | Native cancel, retry and subsequent Ctrl+S passed |
| `result.cancelExport` | Implemented — live cursor-consumption/cancellation checks |
| `result.children` | Live Oracle service passed for child lookup and incomplete key |
| `result.columnDefinition` | Live Oracle service passed for aliased and missing columns |
| `result.export` | Disk, live service and packaged grid export with native picker passed |
| `result.exportSql` | Native picker cancel and save passed via the packaged bridge |
| `result.lookupSql` | Live Oracle service passed for quoted text and numeric input validation |
| `result.openSql` | Entry point implemented; opens a draft without SQL execution |
| `result.openUrl` | URI validation passed, desktop launch untested |
| `result.primaryKey` | Live Oracle service passed for composite key and absent key |
| `result.related` | Live Oracle service passed for parent lookup and null key part |
| `result.updateDraft` | Live Oracle service passed for multi-row drafts, refusal cases and no execution |
| `schema.cancel` | Entry point implemented; workflow acceptance tracked separately |
| `schema.objectDetails` | Live type and package properties passed |
| `schema.refresh` | Entry point implemented; workflow acceptance tracked separately |
| `schema.tableDetails` | Live table and index properties passed |
| `script.execute` | Implemented — live Oracle checks; packaged UI evidence in checkpoint |
| `script.sourceReviewed` | Implemented — live Oracle checks; packaged UI evidence in checkpoint |
| `session.context` | Entry point implemented; workflow acceptance tracked separately |
| `session.nls` | Entry point implemented; workflow acceptance tracked separately |
| `source.review` | Implemented — live Oracle checks; packaged UI evidence in checkpoint |
| `sql.cancel` | Entry point implemented; workflow acceptance tracked separately |
| `sql.closeResult` | Entry point implemented; workflow acceptance tracked separately |
| `sql.execute` | Oracle and packaged SQL tests passed, see boundaries below |
| `sql.explain` | Entry point implemented; workflow acceptance tracked separately |
| `sql.fetchNext` | Entry point implemented; workflow acceptance tracked separately |
| `sql.readLob` | Entry point implemented; workflow acceptance tracked separately |
| `sql.runtimePlan` | Live Oracle plan and peer refusal passed |
| `system.locale` | Language, region, date pattern and numeric separators |
| `tab.close` | Entry point implemented; workflow acceptance tracked separately |
| `tns.add` | Entry point implemented; workflow acceptance tracked separately |
| `transaction.autoCommit` | Entry point implemented; workflow acceptance tracked separately |
| `transaction.commit` | Entry point implemented; workflow acceptance tracked separately |
| `transaction.rollback` | Entry point implemented; workflow acceptance tracked separately |
| `ui.requestAttention` | Windows FlashWindowEx, visual confirmation pending |
| `ui.logError` | Entry point implemented; workflow acceptance tracked separately |
| `ui.openLogFolder` | Entry point implemented; workflow acceptance tracked separately |
| `ui.setTaskbarProgress` | Packaged state requests passed, visual confirmation pending |
| `ui.setTheme` | Shared palette and native window colors, packaged reply passed |
| `ui.setZoom` | Renderer scale passed in WebView2 |
| `workspace.binds.load` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.binds.save` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.children` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.close` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.create` | Packaged native templates passed |
| `workspace.createEntry` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.createFile` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.duplicateEntry` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.forget` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.git` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.gitDiff` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.gitStage` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.gitUnstage` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.gitCommit` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.moveEntries` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.moveEntry` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.open` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.openRecent` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.pickLocation` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.projectRules` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.projectRules.save` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.recycleEntries` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.recycleEntry` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.refresh` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.relocate` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.replaceApply` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.replacePreview` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.reveal` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.runs.list` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.runs.save` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.search` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.sources` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.update` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.worksetDelete` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.worksetOpen` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.worksetSave` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.worksets` | Entry point implemented; workflow acceptance tracked separately |
| `sql.evaluate` | Live bounded evaluation and ROWID reread |
| `result.editIdentity` | Live PK and owner privileges passed |
| `sql.applyDml` | Entry point implemented; workflow acceptance tracked separately |
| `result.constraintInfo` | Live Oracle service passed for foreign key, CHECK and missing constraint |
| `sql.stopApplyDml` | Entry point implemented; workflow acceptance tracked separately |
| `sql.rollbackGridBatch` | Entry point implemented; workflow acceptance tracked separately |
| `result.relations` | Live Oracle service passed for bidirectional pairs and delete rule |
| `window.state` | Multiple windows and session transfer passed |
| `window.moveTab` | Existing and new targets, rejected moves and secondary close handoff verified |
| `window.focus` | Implemented for registered windows. Visual acceptance pending |
| `window.close` | Entry point implemented; workflow acceptance tracked separately |
| `window.closeCancelled` | Native close stays vetoed until the renderer confirms success. Cancellation leaves the window open |
| `debug.objects` | Live Oracle service passed, packaged UI pending |
| `debug.compile` | Live Oracle service passed, packaged UI pending |
| `debug.start` | Live Oracle and packaged UI passed |
| `debug.continue` | Live step over and packaged continue passed |
| `debug.values` | Live parameter read passed |
| `debug.source` | Live paused procedure source passed |
| `debug.stop` | Live abort with remaining DML skipped |
| `profile.state` | Live Oracle service passed, packaged UI pending |
| `profile.createTables` | Live Oracle service passed, packaged UI pending |
| `profile.start` | Live Oracle service passed, packaged UI pending |
| `profile.finish` | Live Oracle service passed, packaged UI pending |
| `profile.source` | Live Oracle service passed, packaged UI pending |

## Coverage boundaries

- Latest acceptance (2026-12-08) passed 33 scenarios, including hybrid cross-session recycle ownership: an independent HTTP lease opens the file, packaged UI refuses recycling until peer tab closure, then succeeds with recycled-byte verification. Three expected refusals, zero renderer/unexpected workspace errors. Evidence: `.artifacts/java-desktop/ed1eaa987b964d9e8c25ed382afcca14/`. Two-renderer/native-window coverage remains pending; iframe embedding stays prohibited. Detail/refresh test waits allow shared-lock queueing behind the 60-second analysis budget; production deadlines are unchanged and intermittent metadata behavior remains under investigation.
- Latest packaged SWT acceptance passed 32 scenarios. Batch recycling refuses every selected item when a folder contains an open file; successful closed folder/file recycling preserves nested Unicode/BOM bytes, verified through a read-only Shell probe. Two expected request-scoped refusals and no unexpected workspace errors occurred. Evidence: `.artifacts/java-desktop/45d45c55733e49f5a1e5f43852a6bc87/`. Cross-browser recycle refusal and native template dialogs remain pending at the packaged UI level.
- Latest packaged SWT acceptance passed 30 scenarios, including open-file Recycle Bin refusal, cancellation and actual single-file recycling verified through Windows Shell by unique filename/original directory/content. One explicitly asserted expected refusal is retained in the report; no unexpected workspace errors occurred. Evidence: `.artifacts/java-desktop/74e017328a934be8a5d21e0c0d6dc075/`. Batch/folder recycling and cross-browser refusal remain pending at the packaged UI level.
- Latest packaged SWT acceptance passed 28 scenarios, adding three repeated object-metadata refreshes with command/reply and originating-session matching. Evidence: `.artifacts/java-desktop/f9a0e3052bed4d1b87726d1754da34f7/`. Metadata-only outgoing command diagnostics were added. The earlier intermittent schema timeout remains unresolved; an initial-connection timeout during this investigation is also retained in the checkpoint.
- Latest packaged SWT acceptance on 2026-12-07 passed 27 scenarios, adding persisted profile/workset remapping and reopening without SQL, and standalone routine definition save/value omission/reload/explicit Oracle execution. Evidence: `.artifacts/java-desktop/a3a96196372a482e908b10d6d5c9a848/`. Package/function variants and failure paths remain pending. An earlier schema-column timeout is recorded as unresolved in the checkpoint.
- Latest packaged SWT acceptance on 2026-12-07 passed 25 scenarios. Added two-file batch move preserving a dirty open editor and routing its next save to the new path, plus stale replacement refusal preserving external bytes and displaying a warning. Evidence: `.artifacts/java-desktop/269d7c7d6c4f467d825d3a3c10a128b7/`. Persisted profile/workset reference remapping and saved-routine UI flows remain open.
- Packaged SWT acceptance on 2026-12-07 passed 23 scenarios, including selected-file workspace replacement (UTF-8 BOM retained and unchecked file unchanged) and a single-file move through the destination dialog (old path absent and destination contents preserved). Evidence: `.artifacts/java-desktop/63258ade0209411b97d9ed7940697556/`. Batch moves/open-file reference remapping, stale replacement and saved-routine UI flows remain open.
- Workspace templates, worksets, registration management, move/duplicate/recycle/replace and saved routine definitions have host implementations. Disk tests cover templates, worksets, catalog, moves/reference remapping, duplicate refusal, preview replacement/BOM and stale disk bytes, and saved-definition revisions. Real Recycle Bin success, native template dialogs and the remaining packaged UI flows still need dedicated checks. Recycle requests refuse open files across browser sessions.
- Metadata covers object analysis/grants/dependencies/DDL, object draft columns, SQL object fields, package record/collection types and PL/Scope, in addition to the previous completion reads. The schema panel reads object-specific dictionary properties and reports inaccessible optional detail views. Analysis has a total 60-second host budget and a 65-second Java renderer deadline.
- Grid Apply has live service coverage for atomic failure/row-count rollback, earlier pending work, ROWID readback, no Commit and auto-commit refusal. Direct projections can resolve through local synonyms, common table expressions, derived tables and joins. Ambiguous expressions and set operations remain read-only. Live tests cover temporal precision, time zone offsets, region and session metadata.
- LOB previews/chunks cover CLOB, NCLOB and BLOB, Unicode offsets, binary bytes, tab ownership, Commit lifetime and explicit result cleanup. LONG and LONG RAW use temporary locators. CSV/CSV.gz stream full LOB values and optionally consume remaining rows; cancellation/failure preserves the target and reports whether the cursor was consumed. XLSX writes supplied loaded rows, optional metadata and precision-safe cells, and rejects cells exceeding Excel limits. Disk, live service and packaged picker checks passed.
- SELECT evaluation supports bounded ROWID rereads; Explain preserves an existing transaction and rolls back its own temporary plan work. Read-only analysis and guarded auto-commit have live Oracle checks. Executed cursor plans passed live service checks with the optional -RuntimePlan fixture.
- Explicit PL/SQL blocks and CALL support DBMS_OUTPUT and IN/OUT/IN OUT binds. Repeated placeholders share generated block-local variables; literal/comment text is preserved. Output is bounded at a 2 MB Oracle buffer and 10,000 displayed lines. Compare-and-compile and source review now support CREATE procedure/function/package/body/type/body/trigger and ALTER COMPILE diagnostics. Reviews are bound to exact SQL and physical session, expire after 10 minutes, are single-use and reread the server version before compilation. Pending work blocks DDL. Live Oracle checks cover profiler runs and debug preparation. Live interactive debugging and packaged pause/continue passed.
- Scripts run 1-2000 supplied statements in order with binds, timeouts, stop/continue-on-error, progress and cancellation. CREATE source steps pause for nonce-bound review; explicit Commit/Rollback is allowed while paused. There is no implicit transaction completion. ALTER COMPILE runs with diagnostics without a CREATE review. SAVEPOINT/ROLLBACK TO and unrestricted SQL*Plus commands are not supported by this host.
- Window closure and bounded local UI/uncaught-host diagnostic logging are implemented. Theme, zoom, taskbar and locale handling are implemented. Human visual checks remain.
- The Java transport streams progress and terminal acknowledgements in framed responses; ordinary JSON-array clients still work except script.execute, which requires streaming (HTTP 406 otherwise). Stream loss is reported without replay; script progress ends with known step counts and conservatively pending work, and export cursor state is invalidated. Packaged UI evidence is recorded in the checkpoint.
- Full SWT process restart has a separate passing recovery check. Hosted CI, versioned distribution/upgrade/rollback, 20-sample performance measurements and a human pilot remain acceptance work. No release/default-download change is authorized by a local test passing.

## Windows save dialogs (2026-12-12)

Native save dialogs passed in the packaged Java application. The offline test drove CSV, CSV.gz, XLSX and generated SQL through the bridge and saved an untitled editor via the command palette. It verified cancellation, retry, Unicode paths, output bytes, progress, Excel precision and a subsequent Ctrl+S to the chosen file. The Oracle grid test used the rendered export menu. Cancel kept an existing file intact, both CSV formats contained the first 100 rows, the remaining five rows were still available, and XLSX retained Unicode and a 16-digit number. The inserted row remained pending until explicit Rollback. These targeted runs used isolated settings and the Oracle schema was removed. Reports: `.artifacts/java-export-picker/0dfcc1dcbc8f44bd954e090c42ac1b35/report.json` and `.artifacts/java-desktop/9f36790429de49e0b44bac67f99baf2c/report.json`.

## Multi-window draft recovery (2026-12-12)

Java secondary draft keys now include a launch identifier. Reloading the main page leaves live sibling drafts alone. On restart the latest saved copy of a moved tab wins and secondary records are removed only after writing the merged snapshot. A quota error preserves the originals and still offers recovery in memory. The packaged two-window test restored two Unicode drafts exactly once after two forced exits of the isolated Java process, including an exit with the recovery dialog still open. It checks persisted editor text with reconnection deselected. Edits within the 700 ms save delay, database sessions and uncommitted Oracle work are outside this guarantee. Report: `.artifacts/java-restart/3556033a7aef4abdbf992019b1cac4a1/restart-report.json`.

## On-demand windows and native close (2026-12-12)

Move to New Window now opens a secondary SWT window from a normal single-window launch. A native close request on a secondary window returns its tabs to the main window if the main window is still open. Rejection leaves the source open. The isolated two-draft test passed three consecutive runs after guarding delayed tab activation against intervening user selection. Earlier testing saw one timeout on switching to the returned file. Latest report: `.artifacts/java-windows/b7d9b521d3314874a911249b751a5dee/report.json`. The targeted Oracle test also verified the same SID, uncommitted row and successful Rollback after native close returned the tab from a newly created third window.

## Existing window transfers (2026-12-12)

Existing-window moves transfer the Java SqlTab and active file ownership after the target accepts the documents. The packaged Oracle test checked a rejected transfer, unchanged Oracle SID and uncommitted row on both legs, rendered results before re-execution, refusal of a late Rollback from the former owner, and successful Rollback after returning to the source. Report: `.artifacts/java-desktop/b457a355746c4210a87df5280e152bde/report.json`. The isolated schema was removed. This targeted run is separate from the earlier 38-scenario regression.

## Windows template dialogs (2026-12-12)

The separate `workspaceDialogChecks` task passed six Windows picker cases through the workspace host, including both cancellation points, three templates and duplicate protection. The packaged welcome hub passed all three templates twice with the real Windows directory picker and SWT name dialog. The dialog displays the selected parent before creation. The test verifies files, the rendered workspace name and path, and persisted active and recent paths. Run `./scripts/test/test-java-templates.ps1`. Latest report: `.artifacts/java-templates/f112026b7b8e4a0f8c5dea944d7f4c77/report.json`.

## Packaged acceptance update (2026-12-12)

All 38 scenarios passed, including Oracle error display and retry for saved procedures and functions, saved numeric and text overloads, Oracle default argument omission and override, stale definition refusal, batch and folder recycling, and open-file protection from an independent HTTP session. The separate two-window test passed both closure orders with open-file recycle protection. See the [current checkpoint](java-migration-status.md) for the report.

## December 13 update

See the [checkpoint](java-migration-status.md) for the 38-scenario regression, seven additional packaged checks, upgrade and rollback, and 20-launch performance run. Earlier dated notes describe the state at the time of each test.

## Completion gates

1. Replace every pending/no-op row and resolve the partial boundaries or obtain an explicit approved scope difference.
2. Attach a service, disk or packaged UI test result to every user workflow; rerun the accepted Windows regressions against Java.
3. Observe hosted CI on the exact reviewed revision and publish a versioned preview only through the established release process.
4. Validate install/upgrade/rollback, collect performance samples and complete the human pilot before switching the default release.
