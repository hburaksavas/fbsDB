# Java bridge workflow inventory — 2026-12-04

This inventory accounts for all 130 commands in the shared bridge contract. An entry point is not an acceptance result. Use the checkpoint for actual test evidence. The migration remains incomplete; the current WinUI release is unchanged.

| Command | Java host state |
| --- | --- |
| `analysis.begin` | Entry point implemented; workflow acceptance tracked separately |
| `analysis.end` | Entry point implemented; workflow acceptance tracked separately |
| `completion.cancel` | Entry point implemented; workflow acceptance tracked separately |
| `completion.definition` | Entry point implemented; workflow acceptance tracked separately |
| `completion.metadata` | Partial — see coverage boundaries below |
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
| `file.save` | Entry point implemented; workflow acceptance tracked separately |
| `result.cancelExport` | Implemented — live cursor-consumption/cancellation checks |
| `result.children` | Pending — explicit preview refusal |
| `result.columnDefinition` | Pending — explicit preview refusal |
| `result.export` | Implemented — disk/live service checks; native picker acceptance pending |
| `result.exportSql` | Entry point implemented; native picker acceptance pending |
| `result.lookupSql` | Pending — explicit preview refusal |
| `result.openSql` | Entry point implemented; opens a draft without SQL execution |
| `result.openUrl` | Pending — explicit preview refusal |
| `result.primaryKey` | Pending — explicit preview refusal |
| `result.related` | Pending — explicit preview refusal |
| `result.updateDraft` | Pending — explicit preview refusal |
| `schema.cancel` | Entry point implemented; workflow acceptance tracked separately |
| `schema.objectDetails` | Partial — see coverage boundaries below |
| `schema.refresh` | Entry point implemented; workflow acceptance tracked separately |
| `schema.tableDetails` | Partial — see coverage boundaries below |
| `script.execute` | Implemented — live Oracle checks; packaged UI evidence in checkpoint |
| `script.sourceReviewed` | Implemented — live Oracle checks; packaged UI evidence in checkpoint |
| `session.context` | Entry point implemented; workflow acceptance tracked separately |
| `session.nls` | Entry point implemented; workflow acceptance tracked separately |
| `source.review` | Implemented — live Oracle checks; packaged UI evidence in checkpoint |
| `sql.cancel` | Entry point implemented; workflow acceptance tracked separately |
| `sql.closeResult` | Entry point implemented; workflow acceptance tracked separately |
| `sql.execute` | Partial — see coverage boundaries below |
| `sql.explain` | Entry point implemented; workflow acceptance tracked separately |
| `sql.fetchNext` | Entry point implemented; workflow acceptance tracked separately |
| `sql.readLob` | Entry point implemented; workflow acceptance tracked separately |
| `sql.runtimePlan` | Pending — explicit preview refusal |
| `system.locale` | Partial — see coverage boundaries below |
| `tab.close` | Entry point implemented; workflow acceptance tracked separately |
| `tns.add` | Entry point implemented; workflow acceptance tracked separately |
| `transaction.autoCommit` | Entry point implemented; workflow acceptance tracked separately |
| `transaction.commit` | Entry point implemented; workflow acceptance tracked separately |
| `transaction.rollback` | Entry point implemented; workflow acceptance tracked separately |
| `ui.requestAttention` | Pending — currently a no-op |
| `ui.logError` | Entry point implemented; workflow acceptance tracked separately |
| `ui.openLogFolder` | Entry point implemented; workflow acceptance tracked separately |
| `ui.setTaskbarProgress` | Pending — currently a no-op |
| `ui.setTheme` | Pending — currently a no-op |
| `ui.setZoom` | Pending — currently a no-op |
| `workspace.binds.load` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.binds.save` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.children` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.close` | Entry point implemented; workflow acceptance tracked separately |
| `workspace.create` | Partial — see coverage boundaries below |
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
| `sql.evaluate` | Partial — see coverage boundaries below |
| `result.editIdentity` | Partial — see coverage boundaries below |
| `sql.applyDml` | Entry point implemented; workflow acceptance tracked separately |
| `result.constraintInfo` | Pending — explicit preview refusal |
| `sql.stopApplyDml` | Entry point implemented; workflow acceptance tracked separately |
| `sql.rollbackGridBatch` | Entry point implemented; workflow acceptance tracked separately |
| `result.relations` | Pending — explicit preview refusal |
| `window.state` | Partial — see coverage boundaries below |
| `window.moveTab` | Pending — explicit preview refusal |
| `window.focus` | Pending — explicit preview refusal |
| `window.close` | Entry point implemented; workflow acceptance tracked separately |
| `window.closeCancelled` | Pending — explicit preview refusal |
| `debug.objects` | Pending — explicit preview refusal |
| `debug.compile` | Pending — explicit preview refusal |
| `debug.start` | Pending — explicit preview refusal |
| `debug.continue` | Pending — explicit preview refusal |
| `debug.values` | Pending — explicit preview refusal |
| `debug.source` | Pending — explicit preview refusal |
| `debug.stop` | Pending — explicit preview refusal |
| `profile.state` | Pending — explicit preview refusal |
| `profile.createTables` | Pending — explicit preview refusal |
| `profile.start` | Pending — explicit preview refusal |
| `profile.finish` | Pending — explicit preview refusal |
| `profile.source` | Pending — explicit preview refusal |

## Coverage boundaries

- Latest acceptance (2026-12-08) passed 33 scenarios, including hybrid cross-session recycle ownership: an independent HTTP lease opens the file, packaged UI refuses recycling until peer tab closure, then succeeds with recycled-byte verification. Three expected refusals, zero renderer/unexpected workspace errors. Evidence: `.artifacts/java-desktop/ed1eaa987b964d9e8c25ed382afcca14/`. Two-renderer/native-window coverage remains pending; iframe embedding stays prohibited. Detail/refresh test waits allow shared-lock queueing behind the 60-second analysis budget; production deadlines are unchanged and intermittent metadata behavior remains under investigation.
- Latest packaged SWT acceptance passed 32 scenarios. Batch recycling refuses every selected item when a folder contains an open file; successful closed folder/file recycling preserves nested Unicode/BOM bytes, verified through a read-only Shell probe. Two expected request-scoped refusals and no unexpected workspace errors occurred. Evidence: `.artifacts/java-desktop/45d45c55733e49f5a1e5f43852a6bc87/`. Cross-browser recycle refusal and native template dialogs remain pending at the packaged UI level.
- Latest packaged SWT acceptance passed 30 scenarios, including open-file Recycle Bin refusal, cancellation and actual single-file recycling verified through Windows Shell by unique filename/original directory/content. One explicitly asserted expected refusal is retained in the report; no unexpected workspace errors occurred. Evidence: `.artifacts/java-desktop/74e017328a934be8a5d21e0c0d6dc075/`. Batch/folder recycling and cross-browser refusal remain pending at the packaged UI level.
- Latest packaged SWT acceptance passed 28 scenarios, adding three repeated object-metadata refreshes with command/reply and originating-session matching. Evidence: `.artifacts/java-desktop/f9a0e3052bed4d1b87726d1754da34f7/`. Metadata-only outgoing command diagnostics were added. The earlier intermittent schema timeout remains unresolved; an initial-connection timeout during this investigation is also retained in the checkpoint.
- Latest packaged SWT acceptance on 2026-12-07 passed 27 scenarios, adding persisted profile/workset remapping and reopening without SQL, and standalone routine definition save/value omission/reload/explicit Oracle execution. Evidence: `.artifacts/java-desktop/a3a96196372a482e908b10d6d5c9a848/`. Package/function variants and failure paths remain pending. An earlier schema-column timeout is recorded as unresolved in the checkpoint.
- Latest packaged SWT acceptance on 2026-12-07 passed 25 scenarios. Added two-file batch move preserving a dirty open editor and routing its next save to the new path, plus stale replacement refusal preserving external bytes and displaying a warning. Evidence: `.artifacts/java-desktop/269d7c7d6c4f467d825d3a3c10a128b7/`. Persisted profile/workset reference remapping and saved-routine UI flows remain open.
- Packaged SWT acceptance on 2026-12-07 passed 23 scenarios, including selected-file workspace replacement (UTF-8 BOM retained and unchecked file unchanged) and a single-file move through the destination dialog (old path absent and destination contents preserved). Evidence: `.artifacts/java-desktop/63258ade0209411b97d9ed7940697556/`. Batch moves/open-file reference remapping, stale replacement and saved-routine UI flows remain open.
- Workspace templates, worksets, registration management, move/duplicate/recycle/replace and saved routine definitions have host implementations. Disk tests cover templates, worksets, catalog, moves/reference remapping, duplicate refusal, preview replacement/BOM and stale disk bytes, and saved-definition revisions. Real Recycle Bin success, native template dialogs and the remaining packaged UI flows still need dedicated checks. Recycle requests refuse open files across browser sessions.
- Metadata covers object analysis/grants/dependencies/DDL, object draft columns, SQL object fields, package record/collection types and PL/Scope, in addition to the previous completion reads. Rich per-object schema detail panels, permission/failure mapping and broader workflow regressions remain. Analysis has a total 60-second host budget and a 65-second Java renderer deadline.
- Grid Apply has live service coverage for atomic failure/row-count rollback, earlier pending work, ROWID readback, no Commit and auto-commit refusal. Source inference is conservative: a simple SELECT from one table can supply source columns and virtual/identity flags. CTEs, derived tables, synonyms, joins and set operations are not inferred. Unknown provenance keeps editing unavailable. Full temporal cell/bind fidelity remains pending.
- LOB previews/chunks cover CLOB, NCLOB and BLOB, Unicode offsets, binary bytes, tab ownership, Commit lifetime and explicit result cleanup. LONG values remain pending. CSV/CSV.gz stream full LOB values and optionally consume remaining rows; cancellation/failure preserves the target and reports whether the cursor was consumed. XLSX writes supplied loaded rows, optional metadata and precision-safe cells, and rejects cells exceeding Excel limits. Disk and live export checks passed; native file-picker completion is not yet accepted.
- SELECT evaluation supports bounded ROWID rereads; Explain preserves an existing transaction and rolls back its own temporary plan work. Read-only analysis and guarded auto-commit have live Oracle checks. Executed cursor plans remain pending.
- Explicit PL/SQL blocks and CALL support DBMS_OUTPUT and IN/OUT/IN OUT binds. Repeated placeholders share generated block-local variables; literal/comment text is preserved. Output is bounded at a 2 MB Oracle buffer and 10,000 displayed lines. Compare-and-compile and source review now support CREATE procedure/function/package/body/type/body/trigger and ALTER COMPILE diagnostics. Reviews are bound to exact SQL and physical session, expire after 10 minutes, are single-use and reread the server version before compilation. Pending work blocks DDL. Debugger and profiler remain pending.
- Scripts run 1-2000 supplied statements in order with binds, timeouts, stop/continue-on-error, progress and cancellation. CREATE source steps pause for nonce-bound review; explicit Commit/Rollback is allowed while paused. There is no implicit transaction completion. ALTER COMPILE runs with diagnostics without a CREATE review. SAVEPOINT/ROLLBACK TO and unrestricted SQL*Plus commands are not supported by this host.
- Window closure and bounded local UI/uncaught-host diagnostic logging are implemented. Multiple-window ownership/transfer and native theme/zoom/taskbar/attention remain pending. Locale currently supplies only UI language.
- The Java transport streams progress and terminal acknowledgements in framed responses; ordinary JSON-array clients still work except script.execute, which requires streaming (HTTP 406 otherwise). Stream loss is reported without replay; script progress ends with known step counts and conservatively pending work, and export cursor state is invalidated. Packaged UI evidence is recorded in the checkpoint.
- Full SWT process restart has a separate passing recovery check. Hosted CI, versioned distribution/upgrade/rollback, 20-sample performance measurements and a human pilot remain acceptance work. No release/default-download change is authorized by a local test passing.

## Packaged acceptance update (2026-12-12)

All 38 scenarios passed, including Oracle error display and retry for saved procedures and functions, saved numeric and text overloads, Oracle default argument omission and override, stale definition refusal, batch and folder recycling, and open-file protection from an independent HTTP session. Two native windows remain untested. See the [current checkpoint](java-migration-status.md) for the report.

## Completion gates

1. Replace every pending/no-op row and resolve the partial boundaries or obtain an explicit approved scope difference.
2. Attach a service, disk or packaged UI test result to every user workflow; rerun the accepted Windows regressions against Java.
3. Observe hosted CI on the exact reviewed revision and publish a versioned preview only through the established release process.
4. Validate install/upgrade/rollback, collect performance samples and complete the human pilot before switching the default release.
