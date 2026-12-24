import {hostWindow} from './hostWindow.js';
import {windowDraftKey} from './tabTransfer.js';
// Workspace, bind lookup, comparison, history, run console, session and script dialogs of the workbench.
import { Suspense } from "react";
import { resolveSetting } from './settingsModel';
import { WorkspaceWorksets } from './WorkspaceWorksets';
import { WorkspaceOpenPopup } from './WorkspaceOpenPopup';
import { projectOptions } from './projectRules';
import { evaluationParameters } from "./quickEval.js";
import { InlineBindZone } from "./InlineBindZone.jsx";
import { trialRowLimit } from "./subqueryTrial.js";
import { loadBindLookups, lookupParameters, lookupRowLimit, saveBindLookup } from "./bindLookup.js";
import { InlineBindStore } from "./inlineBinds.js";
import { isNativeHost, sendNativeCommand } from "./nativeBridge";
import { BindLookupDialog, CompareDialog, ConnectionDiagnosticsDialog, DatabaseToolsDialog, DraftRecoveryDialog, EvaluateDialog, ImportDialog, RelatedFileCreateDialog, RunConsoleDialog, SessionInspectorDialog, SqlScriptDialog, WorkspaceDevelopmentDialog, WorkspaceManager } from './lazyViews.js';

// The schemas a tab has loaded, its own first.
function schemaOwners(session) {
  const own=session?.schemaOwner||'',names=new Set((session?.schemaObjects||[]).map(item=>item.owner).filter(name=>name&&name!=='PUBLIC'));names.delete(own);
  return [...(own?[own]:[]),...[...names].sort()];
}
const isConnected=session=>Boolean(session?.activeConnection&&!session.connectionLost&&!['No connection','Disconnected'].includes(session.activeConnection.id));

export function renderToolDialogs(ctx) {
  const {
    databaseTool, importTarget, openObjectSqlDraft, setDatabaseTool, setImportTarget, tabs,
    activeConnection, activeTabId, activeTabReadonly, applyWorkspaceReplace, bindStoreVersion, compareSources, completionMetadataRef,
    connectionDiagnostics, documents, editorRef, editorThemeName, executing, fetchingPage, filePath, inlineBindStoreRef, lookupPicker,
    metadataOriginTabId, monaco, newSqlFileNow, openWorkset, openWorkspaceFile, previewWorkspaceReplace, queryResult, queryTimeout, quickEval,
    recovery, refreshWorkspaceGit, relatedFileCreate, restoreDrafts, reviewPausedScript, runConsoleStore, runQuery, scriptDialog,
    setBindStoreVersion, setCompareSources, setConnectionDiagnostics, setLookupPicker, setObjectTabActive, setQueryTimeout, setQuickEval,
    setRecovery, setRelatedFileCreate, setScriptDialog, setShowOpenWorkspace, setShowRunConsole, setShowSessionInspector,
    setShowWorksets, setShowWorkspaceManager, setWorkspaceDev, setWorkspaceDevMode, settings, showOpenWorkspace,
    showRunConsole, showSessionInspector, showWorksets, showWorkspaceManager, sourceCompile, sql, startScript, tabSession,
    tabSessions, transactionPending, visibleConnection, worksetSnapshot, workspace, workspaceDev, workspaceDevMode, workspaceDevRequestsRef,
    workspaceDevelopmentCommand, workspaceReplaceScope
  } = ctx;
  const originSession=tabSessions[metadataOriginTabId]||tabSession,originOwners=schemaOwners(originSession);
  const openDraft=(sqlText,name,tabId=metadataOriginTabId)=>{setDatabaseTool(null);setImportTarget(null);openObjectSqlDraft(sqlText,{name},tabSessions[tabId]?.activeConnection?.id||null)};
  return <>
    {databaseTool&&<Suspense fallback={<div role="status">Loading…</div>}><DatabaseToolsDialog initial={databaseTool} tabId={metadataOriginTabId} connectionName={originSession.activeConnection?.name||''} production={originSession.activeConnection?.environment==='PROD'} owner={originSession.schemaOwner||''} owners={originOwners} tabs={tabs.filter(tab=>isConnected(tabSessions[tab.id])).map(tab=>({id:tab.id,label:`${tabSessions[tab.id].activeConnection.name} · ${tab.name}`,owner:tabSessions[tab.id].schemaOwner||'',owners:schemaOwners(tabSessions[tab.id])}))} onDraft={openDraft} onClose={()=>setDatabaseTool(null)}/></Suspense>}
    {importTarget&&<Suspense fallback={<div role="status">Loading…</div>}><ImportDialog initial={importTarget} tabId={metadataOriginTabId} owner={originSession.schemaOwner||''} owners={originOwners} tables={(originSession.schemaObjects||[]).filter(item=>item.type==='TABLE')} production={originSession.activeConnection?.environment==='PROD'} autoCommit={Boolean(originSession.autoCommit)} onDraft={openDraft} onClose={()=>setImportTarget(null)}/></Suspense>}
    {showOpenWorkspace&&<WorkspaceOpenPopup workspace={workspace} onClose={()=>setShowOpenWorkspace(false)}/>}
    {showWorksets&&workspace.root&&<WorkspaceWorksets root={workspace.root} getSnapshot={worksetSnapshot} onOpened={openWorkset} onClose={()=>setShowWorksets(false)}/>}
    {showWorkspaceManager&&<Suspense fallback={<div role="status">Loading…</div>}><WorkspaceManager workspace={workspace} onClose={()=>setShowWorkspaceManager(false)}/></Suspense>}
    {workspaceDevMode&&<Suspense fallback={<div role="status">Loading…</div>}><WorkspaceDevelopmentDialog mode={workspaceDevMode} scope={workspaceReplaceScope} state={workspaceDev} files={workspace.files} onClose={()=>{setWorkspaceDevMode(null);workspaceDevRequestsRef.current.clear()}} onGitRefresh={refreshWorkspaceGit} onGitDiff={path=>workspaceDevelopmentCommand('workspace.gitDiff',{path})} onGitStage={paths=>workspaceDevelopmentCommand('workspace.gitStage',{paths})} onGitUnstage={paths=>workspaceDevelopmentCommand('workspace.gitUnstage',{paths})} onGitCommit={message=>workspaceDevelopmentCommand('workspace.gitCommit',{message})} onOpenFile={path=>{setWorkspaceDevMode(null);workspaceDevRequestsRef.current.clear();openWorkspaceFile({path})}} onPreview={previewWorkspaceReplace} onApply={applyWorkspaceReplace} onInvalidate={()=>setWorkspaceDev(current=>({...current,preview:null,applied:null}))}/></Suspense> }
    {monaco&&<InlineBindZone editor={editorRef.current} enabled={resolveSetting(settings,'editor.inlineBinds').value} store={inlineBindStoreRef.current??=new InlineBindStore()} refresh={bindStoreVersion} onPick={name=>setLookupPicker({name,state:null,requestId:null})} scopeKey={`${documents.activeId}|${visibleConnection?.id||''}`}/>}
    {lookupPicker&&<Suspense fallback={<div role="status">Loading…</div>}><BindLookupDialog name={lookupPicker.name} initialSql={loadBindLookups(localStorage)[lookupPicker.name]||''} state={lookupPicker.state} onClose={()=>setLookupPicker(null)} onSaveSql={sql=>saveBindLookup(localStorage,lookupPicker.name,sql)} onSearch={(plan,search)=>{const requestId=sendNativeCommand('sql.evaluate',{tabId:documents.activeId,sql:plan.sql,parameters:lookupParameters(plan,search),timeoutSeconds:30,rowLimit:lookupRowLimit});setLookupPicker(current=>({...current,requestId,state:{running:true}}))}} onPick={value=>{inlineBindStoreRef.current??=new InlineBindStore();inlineBindStoreRef.current.set(`${documents.activeId}|${visibleConnection?.id||''}`,lookupPicker.name,{value});setBindStoreVersion(count=>count+1);setLookupPicker(null)}}/></Suspense>}
    {quickEval&&<Suspense fallback={<div role="status">Loading…</div>}><EvaluateDialog plan={quickEval.plan} state={quickEval.state} onClose={()=>setQuickEval(null)} onEvaluate={values=>{const requestId=sendNativeCommand('sql.evaluate',{tabId:documents.activeId,sql:quickEval.plan.sql,parameters:evaluationParameters(quickEval.plan.binds,values),timeoutSeconds:30,...(quickEval.plan.kind==='query'?{rowLimit:trialRowLimit}:{})});setQuickEval(current=>({...current,requestId,state:{running:true}}))}}/></Suspense>}
    {compareSources&&<Suspense fallback={<div role="status">Loading…</div>}><CompareDialog initial={compareSources} path={isNativeHost?filePath:null} editorText={editorRef.current?.getModel()?.getValue()??sql} theme={editorThemeName} onClose={()=>setCompareSources(null)} onRestore={text=>{const editor=editorRef.current,model=editor?.getModel();if(!model||activeTabReadonly)throw Error('The editor is read-only.');editor.pushUndoStop();editor.executeEdits('local-history',[{range:model.getFullModelRange(),text}]);editor.pushUndoStop();setCompareSources(null);editor.focus()}}/></Suspense>}
    {relatedFileCreate&&<Suspense fallback={<div role="status">Loading…</div>}><RelatedFileCreateDialog {...relatedFileCreate} onClose={()=>setRelatedFileCreate(null)} onCreated={entry=>{setRelatedFileCreate(null);openWorkspaceFile({path:entry.path})}} onOpenExisting={proposal=>{const file=workspace.files.find(item=>(item.relativePath||'').replace(/\\/g,'/').toLowerCase()===proposal.path.toLowerCase());setRelatedFileCreate(null);if(file)openWorkspaceFile(file)}}/></Suspense>}
    {showRunConsole&&<Suspense fallback={<div role="status">Loading…</div>}><RunConsoleDialog entries={runConsoleStore.current.list(activeTabId)} retainValues={resolveSetting(settings,'privacy.consoleBindValues').value} onClose={()=>setShowRunConsole(false)} onClear={()=>{runConsoleStore.current.clear(activeTabId);setShowRunConsole(false)}} onLoad={entry=>{setShowRunConsole(false);setObjectTabActive(false);newSqlFileNow(entry.sql)}} onRerun={entry=>{setShowRunConsole(false);setObjectTabActive(false);runQuery(entry.sql)}}/></Suspense>}
    {showSessionInspector&&<Suspense fallback={<div role="status">Loading…</div>}><SessionInspectorDialog tabId={metadataOriginTabId} connection={activeConnection} epoch={completionMetadataRef.current.session(metadataOriginTabId).epoch} initialContext={tabSession.sessionContext} transactionPending={transactionPending} autoCommit={Boolean(tabSession.autoCommit)} executing={executing||fetchingPage} result={queryResult} rowsLoaded={queryResult?.rows?.length||0} generation={tabSession.connectionGeneration} onClose={()=>setShowSessionInspector(false)}/></Suspense>}
    {connectionDiagnostics&&<Suspense fallback={<div role="status">Loading…</div>}><ConnectionDiagnosticsDialog report={connectionDiagnostics} onClose={()=>setConnectionDiagnostics(null)}/></Suspense>}
    {scriptDialog&&!sourceCompile?.scriptRequestId&&<Suspense fallback={<div role="status">Loading…</div>}><SqlScriptDialog projectVariables={projectOptions(workspace.projectRules).variables} defaultContinueOnError={projectOptions(workspace.projectRules).run.continueOnError} key={scriptDialog.tabId} source={scriptDialog.source} run={tabSessions[scriptDialog.tabId]?.scriptRun} timeout={queryTimeout} autoCommit={Boolean(tabSessions[scriptDialog.tabId]?.autoCommit)} onTimeout={setQueryTimeout} onClose={()=>setScriptDialog(null)} onCancel={()=>sendNativeCommand('sql.cancel',{tabId:scriptDialog.tabId})} onReviewSource={()=>reviewPausedScript(scriptDialog.tabId)} onStart={startScript} disabled={!isNativeHost||!tabSessions[scriptDialog.tabId]?.activeConnection||['No connection','Disconnected'].includes(tabSessions[scriptDialog.tabId]?.activeConnection?.id)||tabSessions[scriptDialog.tabId]?.connecting||tabSessions[scriptDialog.tabId]?.executing||tabSessions[scriptDialog.tabId]?.fetchingPage}/></Suspense> }
    {recovery&&<Suspense fallback={<div role="status">Loading…</div>}><DraftRecoveryDialog snapshot={recovery} onDiscard={()=>{try{localStorage.removeItem(windowDraftKey(hostWindow.id,hostWindow.draftGroup))}catch{}setRecovery(null)}} onRestore={restoreDrafts}/></Suspense>}
  </>;
}
