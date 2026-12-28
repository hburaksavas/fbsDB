import React, { useLayoutEffect } from "react";
import { recordStartupMilestone } from "./startupPerformance.js";
import { createRoot } from "react-dom/client";
import { App } from "./App.jsx";
import { sendNativeCommand } from "./nativeBridge.js";
import { createErrorReporter, installErrorReporting } from "./errorReporting.js";
import "@fontsource/dm-mono/400.css";
import "@fontsource/dm-mono/500.css";
import "@fontsource/dm-sans/400.css";
import "@fontsource/dm-sans/500.css";
import "@fontsource/dm-sans/600.css";
import "@fontsource/dm-sans/700.css";
import "./styles.css";
import "./sqlFormatterSettings.css";
import "./editorSettings.css";
import "./docking.css";
import "./connectionControl.css";
import "./editorTabs.css";
import "./themeConsistency.css";
import './dialogContent.css';
import './workbenchUx.css';
import './resultColumnActions.css';
import './themeTokens.css';
import './themeSurfaces.css';
import './connectionLibrary.css';
import './connectionContextMenu.css';
import './workspaceManagement.css';
import './formControls.css';
import './explorerIcons.css';
import './connectionPassword.css';
import './resultStatus.css';
import './feedback.css';
import {FeedbackHost} from './Feedback';
import {applyDocumentTheme} from './themeModel';
import {loadSettings,resolveSetting} from './settingsModel';
applyDocumentTheme(resolveSetting(loadSettings(localStorage),'ui.theme').value);

// Keep the embedded workbench free of the browser's default right-click menu.
// Feature-specific menus, such as the Results grid menu, still receive the event.
document.addEventListener("contextmenu", (event) => event.preventDefault(), { capture: true });

// Unexpected interface errors go to the local log file kept by the desktop host.
const reportUiError = createErrorReporter(sendNativeCommand);
installErrorReporting(window, reportUiError);

class ApplicationErrorBoundary extends React.Component {
  state = { error: null };

  static getDerivedStateFromError(error) {
    return { error };
  }

  componentDidCatch(error, details) {
    document.getElementById('startup')?.remove();
    console.error("fbsDB application render failed", error, details.componentStack);
    reportUiError("render", error, details.componentStack);
  }

  render() {
    if (!this.state.error) return this.props.children;

    return (
      <main className="desktop-shell application-error theme-scope" data-theme={document.documentElement.dataset.theme||'default'}>
        <h1>fbsDB arayüzü görüntülenemedi</h1>
        <p>Arayüz hatasının ayrıntıları aşağıdadır. İnceledikten sonra uygulamayı yeniden yükleyebilirsiniz.</p>
        <pre>{String(this.state.error?.stack || this.state.error)}</pre>
        <button className="button-secondary" onClick={() => window.location.reload()}>Uygulamayı yeniden yükle</button>
      </main>
    );
  }
}

function MeasuredApp() {
  useLayoutEffect(() => { recordStartupMilestone('shell-ready'); }, []);
  return <App />;
}

createRoot(document.getElementById("root")).render(
  <React.StrictMode>
    <ApplicationErrorBoundary><MeasuredApp /><FeedbackHost /></ApplicationErrorBoundary>
  </React.StrictMode>,
);

import './oracleSourceHeader.css';
import './runConsole.css';
import './relatedFiles.css';
import './compare.css';
import './databaseTools.css';
import './testVariables.css';
import './commandWindow.css';
import './resultInsights.css';
import './keyTips.css';
import './toolbarSettings.css';
import './serverSources.css';
import './quickEval.css';
import './inlineBinds.css';
import './gridEdit.css';
import './spacing.css';
import './contrast.css';
import './motion.css';

import "./executionContext.css";
