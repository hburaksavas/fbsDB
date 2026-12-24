// App's own state whose start value is fixed, grouped by subject. App destructures every value, so a name reads the same there as before.
import { useState } from 'react';

// Workspace panels, dialogs and their scopes.
export function useWorkspaceState() {
  const [showOpenWorkspace, setShowOpenWorkspace] = useState(false);
  const [showWorksets, setShowWorksets] = useState(false);
  const [showWorkspaceManager, setShowWorkspaceManager] = useState(false);
  const [workspaceSearchScope, setWorkspaceSearchScope] = useState(null);
  const [workspaceReplaceScope, setWorkspaceReplaceScope] = useState(null);
  const [workspaceDevMode, setWorkspaceDevMode] = useState(null);
  const [workspaceDev, setWorkspaceDev] = useState({});
  const [showProjectRules, setShowProjectRules] = useState(false);
  const [relatedFileCreate, setRelatedFileCreate] = useState(null);
  const [showLocalHistory, setShowLocalHistory] = useState(false);
  const [filePanelView, setFilePanelView] = useState('files');
  return {
    showOpenWorkspace, setShowOpenWorkspace, showWorksets, setShowWorksets, showWorkspaceManager, setShowWorkspaceManager,
    workspaceSearchScope, setWorkspaceSearchScope, workspaceReplaceScope, setWorkspaceReplaceScope, workspaceDevMode, setWorkspaceDevMode,
    workspaceDev, setWorkspaceDev, showProjectRules, setShowProjectRules, relatedFileCreate, setRelatedFileCreate,
    showLocalHistory, setShowLocalHistory, filePanelView, setFilePanelView
  };
}

// Object explorer filters, open object tabs and object reports.
export function useOracleObjectState() {
  const [objectAnalysis, setObjectAnalysis] = useState(null);
  const [objectMenu, setObjectMenu] = useState(null);
  const [objectTabs, setObjectTabs] = useState([]);
  const [activeObjectTabId, setActiveObjectTabId] = useState(null);
  const [objectTabActive, setObjectTabActive] = useState(false);
  const [schemaStale, setSchemaStale] = useState(false);
  const [objectDefinition, setObjectDefinition] = useState(null);
  const [plscopeReport, setPlscopeReport] = useState(null);
  const [showPackageApi, setShowPackageApi] = useState(false);
  const [activeObject, setActiveObject] = useState("");
  const [definition, setDefinition] = useState(null);
  const [explorerTab, setExplorerTab] = useState("All");
  const [schemaQuery, setSchemaQuery] = useState("");
  const [schemaOwnerFilter, setSchemaOwnerFilter] = useState("All");
  const [objectScope, setObjectScope] = useState("All");
  return {
    objectAnalysis, setObjectAnalysis, objectMenu, setObjectMenu, objectTabs, setObjectTabs, activeObjectTabId, setActiveObjectTabId,
    objectTabActive, setObjectTabActive, schemaStale, setSchemaStale, objectDefinition, setObjectDefinition,
    plscopeReport, setPlscopeReport, showPackageApi, setShowPackageApi, activeObject, setActiveObject, definition, setDefinition,
    explorerTab, setExplorerTab, schemaQuery, setSchemaQuery, schemaOwnerFilter, setSchemaOwnerFilter, objectScope, setObjectScope
  };
}

// Connection list filters, dialogs and pending connection decisions.
export function useConnectionViewState() {
  const [connectionDiagnostics, setConnectionDiagnostics] = useState(null);
  const [showSessionInspector, setShowSessionInspector] = useState(false);
  const [connectionMenu, setConnectionMenu] = useState(null);
  const [profileEditor, setProfileEditor] = useState(null);
  const [showTnsSources, setShowTnsSources] = useState(false);
  const [showPicker, setShowPicker] = useState(false);
  const [authProfile, setAuthProfile] = useState(null);
  const [pendingSwitch, setPendingSwitch] = useState(null);
  const [connectionRename, setConnectionRename] = useState(null);
  const [explorerQuery, setExplorerQuery] = useState("");
  const [groupFilter, setGroupFilter] = useState("All groups");
  const [deleteReview, setDeleteReview] = useState(null);
  const [uncertainCommit, setUncertainCommit] = useState(null);
  return {
    connectionDiagnostics, setConnectionDiagnostics, showSessionInspector, setShowSessionInspector, connectionMenu, setConnectionMenu,
    profileEditor, setProfileEditor, showTnsSources, setShowTnsSources, showPicker, setShowPicker, authProfile, setAuthProfile,
    pendingSwitch, setPendingSwitch, connectionRename, setConnectionRename, explorerQuery, setExplorerQuery, groupFilter, setGroupFilter,
    deleteReview, setDeleteReview, uncertainCommit, setUncertainCommit
  };
}

// Command palette, history, text search and snippets.
export function useSearchViewState() {
  const [paletteMode, setPaletteMode] = useState(null);
  const [showHistory, setShowHistory] = useState(false);
  const [historyFilter, setHistoryFilter] = useState("");
  const [showSearch, setShowSearch] = useState(false);
  const [searchQuery, setSearchQuery] = useState("");
  const [searchMatches, setSearchMatches] = useState([]);
  const [searching, setSearching] = useState(false);
  const [searchTruncated, setSearchTruncated] = useState(false);
  const [showSnippets, setShowSnippets] = useState(false);
  const [snippetFilter, setSnippetFilter] = useState("");
  const [selectedSnippetTrigger, setSelectedSnippetTrigger] = useState("sel");
  const [snippetFormOpen, setSnippetFormOpen] = useState(false);
  return {
    paletteMode, setPaletteMode, showHistory, setShowHistory, historyFilter, setHistoryFilter, showSearch, setShowSearch,
    searchQuery, setSearchQuery, searchMatches, setSearchMatches, searching, setSearching, searchTruncated, setSearchTruncated,
    showSnippets, setShowSnippets, snippetFilter, setSnippetFilter, selectedSnippetTrigger, setSelectedSnippetTrigger,
    snippetFormOpen, setSnippetFormOpen
  };
}

// SQL and PL/SQL tool dialogs; each holds its input while open and null when closed.
export function useSqlToolState() {
  const [pendingDdl, setPendingDdl] = useState(null);
  const [pendingBindSql, setPendingBindSql] = useState(null);
  const [bindStoreVersion, setBindStoreVersion] = useState(0);
  const [lookupPicker, setLookupPicker] = useState(null);
  const [scriptDialog, setScriptDialog] = useState(null);
  const [showRunConsole, setShowRunConsole] = useState(false);
  const [runConfigurations, setRunConfigurations] = useState(null);
  const [sourceCompile, setSourceCompile] = useState(null);
  const [compareSources, setCompareSources] = useState(null);
  const [quickEval, setQuickEval] = useState(null);
  const [subqueryTrial, setSubqueryTrial] = useState(null);
  const [expressionExplanation, setExpressionExplanation] = useState(null);
  const [relatedSources, setRelatedSources] = useState(null);
  const [callHierarchy, setCallHierarchy] = useState(null);
  const [structuralSearch, setStructuralSearch] = useState(null);
  const [dependencyGraph, setDependencyGraph] = useState(null);
  const [identifierCase, setIdentifierCase] = useState(null);
  const [localRename, setLocalRename] = useState(null);
  const [changeSignature, setChangeSignature] = useState(null);
  const [extractProcedure, setExtractProcedure] = useState(null);
  const [embeddedSql, setEmbeddedSql] = useState(null);
  const [quickFix, setQuickFix] = useState(null);
  const [surroundMenu, setSurroundMenu] = useState(null);
  const [codeCell, setCodeCell] = useState(null);
  return {
    pendingDdl, setPendingDdl, pendingBindSql, setPendingBindSql, bindStoreVersion, setBindStoreVersion, lookupPicker, setLookupPicker,
    scriptDialog, setScriptDialog, showRunConsole, setShowRunConsole, runConfigurations, setRunConfigurations,
    sourceCompile, setSourceCompile, compareSources, setCompareSources, quickEval, setQuickEval, subqueryTrial, setSubqueryTrial,
    expressionExplanation, setExpressionExplanation, relatedSources, setRelatedSources, callHierarchy, setCallHierarchy,
    structuralSearch, setStructuralSearch, dependencyGraph, setDependencyGraph, identifierCase, setIdentifierCase,
    localRename, setLocalRename, changeSignature, setChangeSignature, extractProcedure, setExtractProcedure, embeddedSql, setEmbeddedSql,
    quickFix, setQuickFix, surroundMenu, setSurroundMenu, codeCell, setCodeCell
  };
}

// Editor surface, its menus and unanswered close prompts.
export function useEditorViewState() {
  const [monaco, setMonaco] = useState(null);
  const [editorThemeName, setEditorThemeName] = useState("vs-dark");
  const [documentOutline, setDocumentOutline] = useState([]);
  const [editorContext, setEditorContext] = useState(null);
  const [sideEditor, setSideEditor] = useState(null);
  const [statusMenu, setStatusMenu] = useState(null);
  const [cursorLine, setCursorLine] = useState(0);
  const [previewTabId, setPreviewTabId] = useState(null);
  const [largeFileOverrides, setLargeFileOverrides] = useState({});
  const [showBookmarks, setShowBookmarks] = useState(false);
  const [tabSessions, setTabSessions] = useState({});
  const [pendingFileAction, setPendingFileAction] = useState(null);
  const [pendingTabClose, setPendingTabClose] = useState(null);
  const [batchClose, setBatchClose] = useState(null);
  return {
    monaco, setMonaco, editorThemeName, setEditorThemeName, documentOutline, setDocumentOutline, editorContext, setEditorContext,
    sideEditor, setSideEditor, statusMenu, setStatusMenu, cursorLine, setCursorLine, previewTabId, setPreviewTabId,
    largeFileOverrides, setLargeFileOverrides, showBookmarks, setShowBookmarks, tabSessions, setTabSessions,
    pendingFileAction, setPendingFileAction, pendingTabClose, setPendingTabClose, batchClose, setBatchClose
  };
}

// Result tabs, search, key lookup and presentation.
export function useResultViewState() {
  const [draftGuard, setDraftGuard] = useState(null);
  const [dateFormatDesigner, setDateFormatDesigner] = useState(null);
  const [resultSetSearch, setResultSetSearch] = useState('');
  const [renameResult, setRenameResult] = useState(null);
  const [newResultName, setNewResultName] = useState('');
  const [relatedAutoRun, setRelatedAutoRun] = useState(null);
  const [keyLookup, setKeyLookup] = useState(null);
  const [keyValues, setKeyValues] = useState({});
  const [resultSearchOpen, setResultSearchOpen] = useState(false);
  const [copiedResults, setCopiedResults] = useState(false);
  const [resultLiveAppearance, setResultLiveAppearance] = useState(null);
  const [linkedProjectionColumn, setLinkedProjectionColumn] = useState(null);
  return {
    draftGuard, setDraftGuard, dateFormatDesigner, setDateFormatDesigner, resultSetSearch, setResultSetSearch,
    renameResult, setRenameResult, newResultName, setNewResultName, relatedAutoRun, setRelatedAutoRun, keyLookup, setKeyLookup,
    keyValues, setKeyValues, resultSearchOpen, setResultSearchOpen, copiedResults, setCopiedResults,
    resultLiveAppearance, setResultLiveAppearance, linkedProjectionColumn, setLinkedProjectionColumn
  };
}

// Window layout, appearance settings and shortcut list.
export function useLayoutState() {
  const [settingsFocus, setSettingsFocus] = useState(null);
  const [showAppearance, setShowAppearance] = useState(false);
  const [focusMode, setFocusMode] = useState(false);
  const [maximizedPanel, setMaximizedPanel] = useState(null);
  const [commandBarWidth, setCommandBarWidth] = useState(1200);
  const [shortcutMap, setShortcutMap] = useState(null);
  return {
    settingsFocus, setSettingsFocus, showAppearance, setShowAppearance, focusMode, setFocusMode, maximizedPanel, setMaximizedPanel,
    commandBarWidth, setCommandBarWidth, shortcutMap, setShortcutMap
  };
}
