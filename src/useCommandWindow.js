import { useEffect, useRef } from 'react';
import { appendTranscript, createCommandSession } from './commandWindow.js';
import { sendNativeCommand, subscribeNativeMessages } from './nativeBridge';
import { compilationProblemItems } from './plsqlDiagnostics';
import { prepareSourceCompilation } from './sourceCompilation';

const finished = new Set(['sql.result', 'sql.compilation', 'sql.timeout', 'host.error', 'file.script', 'file.textSaved']);

// Keeps one command session for each tab and connects it to the tab's Oracle session. Its commands, variables and
// definitions live in this window's memory; the transcript is part of the tab's results.
export function useCommandWindow(ports) {
  const ref = useRef(ports), sessions = useRef(new Map()), waiting = useRef(new Map());
  ref.current = ports;

  useEffect(() => subscribeNativeMessages(message => {
    if (finished.has(message.type)) { const wait = waiting.current.get(message.requestId); if (wait) { waiting.current.delete(message.requestId); wait.resolve(message); } return; }
    if (message.type === 'sql.cancelled' && message.complete) for (const [id, wait] of waiting.current) if (wait.owner === message.tabId) { waiting.current.delete(id); wait.resolve(message); }
  }), []);
  useEffect(() => { // A closed or moved tab ends its command session.
    for (const [id, entry] of sessions.current) if (!ports.documents.tabs.some(tab => tab.id === id)) { entry.stop(); sessions.current.delete(id); }
  }, [ports.documents.tabs]);

  const reply = (owner, id) => new Promise(resolve => { if (id) waiting.current.set(id, { owner, resolve }); else resolve(null); });

  function sessionOf(owner) {
    if (sessions.current.has(owner)) return sessions.current.get(owner);
    const entry = { answer: null, queue: [], pending: false, connection: null };
    const update = (key, value) => ref.current.updateTabResult(key, value, owner);
    const flush = () => { const items = entry.queue; entry.queue = []; if (items.length) update('commandLines', current => appendTranscript(current, items)); };
    const question = value => new Promise(resolve => { entry.answer = result => { entry.answer = null; update('commandQuestion', null); resolve(result); }; update('commandQuestion', value); });
    const connection = () => { const session = ref.current.sessionsRef.current[owner]; return session?.activeConnection && !session.connectionLost && !['No connection', 'Disconnected'].includes(session.activeConnection.id) ? `${session.activeConnection.id}|${session.connectionGeneration ?? 0}` : null; };

    const sourceOf = sql => prepareSourceCompilation({ name: 'script.sql', content: sql }, ref.current.projectRules);
    // PL/SQL sources keep their review against the server before they are compiled.
    function review(sql, prepared) {
      const p = ref.current;
      if (p.documents.activeId !== owner) p.activateTab(owner);
      const tab = p.documents.tabs.find(item => item.id === owner), content = p.documents.activeId === owner ? p.documents.text : tab.content;
      return new Promise(resolve => p.setSourceCompile({ document: { ...tab, content }, prepared, statementOffset: null, tabId: owner, profileId: p.sessionsRef.current[owner].activeConnection.id, commandWindow: true, onSettled: resolve }));
    }
    async function execute(sql, parameters, { secret }) {
      const p = ref.current, session = p.sessionsRef.current[owner];
      if (p.closedTabsRef.current.has(owner) || !session) return { stopped: true };
      if (!connection()) return { error: 'Not connected. Choose a connection for this tab.' };
      if (connection() !== entry.connection) return { error: 'The connection of this tab changed. The remaining input was not run.', stopped: true };
      if (session.fetchingPage || p.operations.pages.has(owner)) return { error: 'Wait for the rows that are still loading in Results.' };
      const prepared = sourceOf(sql), source = !prepared.error;
      if (entry.ddl(sql) && entry.pending) return { error: 'Commit or roll back the pending changes before running DDL. DDL commits automatically.' };
      const id = source ? await review(sql, prepared) : p.executeStatement(sql, parameters, { owner, commandWindow: true, ddlConfirmed: true, transactionPending: entry.pending, secret });
      if (!id) return { error: source ? 'The source was not compiled.' : 'The statement could not be started.' };
      const message = await reply(owner, id);
      if (typeof message.transactionPending === 'boolean') entry.pending = message.transactionPending;
      if (message.type === 'sql.cancelled') return { stopped: true };
      if (message.type === 'host.error') return { error: message.message || 'The statement failed.' };
      if (message.type === 'sql.timeout') return { error: message.message || 'Query timed out.' };
      if (message.type === 'sql.compilation') return { ...message, problems: compilationProblemItems(message.compilation, {}, owner).map(item => ({ severity: item.severity, line: item.oracleLine, column: item.oracleColumn, message: item.message })) };
      return message;
    }
    entry.session = createCommandSession({
      print: (kind, text) => { if (!entry.queue.length) queueMicrotask(flush); entry.queue.push({ kind, text }); },
      clear: () => { entry.queue = []; update('commandLines', []); },
      ask: (text, hidden) => question({ kind: 'value', text, hidden }).then(value => value ?? ''),
      confirmDdl: async sql => !sourceOf(sql).error ? 'review' : question({ kind: 'ddl', text: sql }).then(Boolean),
      execute,
      async readScript(path, base) {
        const message = await reply(owner, sendNativeCommand('file.readScript', { tabId: owner, path, base: base || null, folder: ref.current.workspaceRoot || null }));
        if (!message || message.error || message.type === 'host.error') throw new Error(message?.error || message?.message || 'The script could not be read.');
        return message;
      },
      async saveSpool(name, text) { const message = await reply(owner, sendNativeCommand('file.saveText', { tabId: owner, fileName: name, content: text })); return message?.type === 'file.textSaved' ? message.path || null : null; },
    });
    entry.ddl = ref.current.isDdl;
    entry.run = async work => {
      const p = ref.current, session = p.sessionsRef.current[owner] || {};
      if (entry.session.running || session.executing || session.scriptRun?.running || p.results.tabs[owner]?.streamState?.busy) return;
      entry.connection = connection(); entry.pending = Boolean(session.transactionPending);
      p.updateTabSession('commandRunning', true, owner);
      try { await work(entry.session); }
      finally { flush(); update('commandPrompt', entry.session.prompt()); ref.current.updateTabSession('commandRunning', false, owner); }
    };
    entry.stop = () => { if (!entry.session.running) return; entry.session.stop(); entry.answer?.(null); if (!ref.current.closedTabsRef.current.has(owner)) ref.current.cancelQuery(owner); };
    sessions.current.set(owner, entry); return entry;
  }
  return {
    submit: (owner, text) => sessionOf(owner).run(session => session.submit(text)),
    runText: (owner, text, label, path) => sessionOf(owner).run(session => session.runText(text, label, path)),
    answer: (owner, value) => sessionOf(owner).answer?.(value),
    stop: owner => sessionOf(owner).stop(),
    clear: owner => ports.updateTabResult('commandLines', [], owner),
  };
}
