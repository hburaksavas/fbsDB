import { replaceLobInRows } from './lobValues.js';
export function createResultSessions() {
  let tabs = {};
  const listeners = new Set(), closed = new Set();
  const store = {
    get tabs() { return tabs; },
    getSnapshot: () => tabs,
    subscribe(listener) { listeners.add(listener); return () => listeners.delete(listener); },
    set(value) {
      let next = typeof value === 'function' ? value(tabs) : value;
      for (const id of closed) if (id in next) { next = { ...next }; delete next[id]; }
      if (next !== tabs) { tabs = next; for (const listener of listeners) listener(); }
    },
    update(owner, key, value) {
      if (closed.has(owner)) return;
      const previous = tabs[owner] || {};
      store.set({ ...tabs, [owner]: { ...previous, [key]: typeof value === 'function' ? value(previous[key]) : value } });
    },
    publish(owner, value, defaults, script) {
      if (closed.has(owner)) return;
      const { cursorSets = [], ...main } = value;
      const publishable = item => ({ ...item, viewIdentity: crypto.randomUUID(), defaultOptions: structuredClone(defaults) });
      const result = publishable(main);
      // The other cursors of a PL/SQL call belong to this run: the next one replaces them unless they are pinned.
      const previous = tabs[owner] || {}, sets = (previous.resultSets || []).filter(item => item.pinned && !item.cursorSet);
      const add = (key, label, item, more = {}) => sets.push({ key, label, pinned: true, ...more, result: item, view: { options: structuredClone(defaults) } });
      const suffix = item => item.cursorName ? ` ${item.cursorName}` : '';
      if (script?.running) add(`script-${script.requestId}-${script.index}`, `Script ${script.index + 1}${suffix(result)}`, result);
      for (const [index, page] of cursorSets.entries()) {
        const item = publishable({ ...main, ...page });
        if (script?.running) add(`script-${script.requestId}-${script.index}-${index + 1}`, `Script ${script.index + 1}${suffix(item)}`, item);
        else add(`cursor-${crypto.randomUUID()}`, item.cursorName, item, { cursorSet: true });
      }
      store.set({ ...tabs, [owner]: { ...previous, resultSets: sets, selectedResultKey: null,
        queryResult: result, queryView: { options: defaults }, resultFilter: '', latestResultName: result.cursorName || null } });
    },
    appendPage(owner, page) {
      const tab = tabs[owner]; if (!tab) return;
      const append = result => result?.resultId === page.resultId && result.rows.length === page.offset
        ? { ...result, rows: [...result.rows, ...page.rows], returnedRows: result.rows.length + page.rows.length,
          hasMore: page.hasMore, fetchMetrics: [...(result.fetchMetrics || []), { offset: page.offset,
            rows: page.rows.length, elapsedMs: page.elapsedMs, bytes: new TextEncoder().encode(JSON.stringify(page.rows)).length }] } : result;
      store.set({ ...tabs, [owner]: { ...tab, queryResult: append(tab.queryResult),
        resultSets: (tab.resultSets || []).map(item => ({ ...item, result: append(item.result) })) } });
    },
    // A large value loaded whole replaces its preview wherever the result is shown.
    replaceLob(lobId, full) {
      let changed = false;
      const next = { ...tabs };
      for (const [owner, tab] of Object.entries(tabs)) {
        const replace = result => { if (!result?.rows) return result; const rows = replaceLobInRows(result.rows, lobId, full); return rows === result.rows ? result : { ...result, rows }; };
        const queryResult = replace(tab.queryResult), resultSets = (tab.resultSets || []).map(item => { const result = replace(item.result); return result === item.result ? item : { ...item, result }; });
        if (queryResult !== tab.queryResult || resultSets.some((item, index) => item !== tab.resultSets[index])) { changed = true; next[owner] = { ...tab, queryResult, resultSets }; }
      }
      if (changed) store.set(next);
    },
    invalidateCursor(owner, resultId) {
      const tab = tabs[owner]; if (!tab) return;
      const invalidate = result => result?.resultId === resultId ? { ...result, hasMore: false, cursorUnavailable: true } : result;
      store.set({ ...tabs, [owner]: { ...tab, queryResult: invalidate(tab.queryResult),
        resultSets: (tab.resultSets || []).map(item => ({ ...item, result: invalidate(item.result) })) } });
    },
    measure({ requestId, renderMs, totalMs }) {
      let changed = false;
      const next = { ...tabs };
      for (const [owner, tab] of Object.entries(tabs)) {
        const update = result => {
          if (result?.renderRequestId !== requestId || result.clientTiming?.totalMs != null) return result;
          changed = true; return { ...result, clientTiming: { ...result.clientTiming, renderMs, totalMs } };
        };
        const queryResult = update(tab.queryResult), resultSets = (tab.resultSets || []).map(item => ({ ...item, result: update(item.result) }));
        if (queryResult !== tab.queryResult || resultSets.some((item, index) => item.result !== tab.resultSets[index].result)) next[owner] = { ...tab, queryResult, resultSets };
      }
      if (changed) store.set(next);
    },
    pin(owner) {
      const tab = tabs[owner] || {}, result = tab.queryResult;
      const selected = (tab.resultSets || []).find(item => item.key === tab.selectedResultKey);
      if (selected?.cursorSet) {
        store.set({ ...tabs, [owner]: { ...tab, resultSets: tab.resultSets.map(item => item === selected ? { ...item, cursorSet: false } : item) } });
      } else if (tab.selectedResultKey) {
        store.set({ ...tabs, [owner]: { ...tab, resultSets: (tab.resultSets || []).filter(item => item.key !== tab.selectedResultKey), selectedResultKey: null } });
      } else if (result?.columns?.length) {
        const key = `pin-${crypto.randomUUID()}`;
        store.set({ ...tabs, [owner]: { ...tab, resultSets: [...(tab.resultSets || []), { key,
          result: { ...result, hasMore: false }, label: tab.latestResultName || (result.executedSql || 'Pinned result').slice(0, 45), view: tab.queryView, pinned: true }], selectedResultKey: key } });
      }
    },
    release(owner, result) {
      const tab = tabs[owner]; if (!tab) return;
      const id = result.resultId;
      const release = value => value && (value === result || id && value.resultId === id)
        ? { ...value, rows: [], returnedRows: 0, hasMore: false, released: true } : value;
      store.set({ ...tabs, [owner]: { ...tab, queryResult: release(tab.queryResult),
        resultSets: (tab.resultSets || []).map(item => ({ ...item, result: release(item.result) })) } });
    },
    // A tab that comes back from another window may use its results again.
    revive(owner, value) {
      closed.delete(owner);
      if (value) store.set({ ...tabs, [owner]: value });
    },
    forget(owner) {
      closed.add(owner);
      const next = { ...tabs }; delete next[owner]; store.set(next);
    },
  };
  return store;
}
