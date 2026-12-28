// Results that a PL/SQL call opened (REF CURSOR binds and DBMS_SQL.RETURN_RESULT) arrive beside the call's own reply.
const labelOf = item => item.implicit ? item.name : `:${item.name}`;

// The first readable cursor becomes the statement's result; the others follow as cursorSets.
export function withCursorResults(message) {
  const { cursorResults, ...call } = message, items = cursorResults || [];
  const [first, ...rest] = items.filter(item => !item.error).map(({ name, implicit, error, ...page }) => ({ ...page, cursorName: labelOf({ name, implicit }) }));
  if (!first) return message;
  return { ...call, ...first, elapsedMs: message.elapsedMs, transactionPending: message.transactionPending, rowsAffected: undefined, cursorSets: rest };
}

export function cursorOutput(message, labels = {}) {
  return (message.cursorResults || []).map(item => {
    const name = item.implicit ? item.name : `${labels[item.name] || item.name} (REFCURSOR)`;
    if (item.error) return `${name}: could not be read. ${item.error}`;
    return `${name}: ${item.returnedRows ?? 0}${item.hasMore ? '+' : ''} rows, shown in Results`;
  });
}

// Cursors of a finished call that Oracle can close when the tab runs its next statement. Pinned results keep theirs.
export function replaceableResultIds(view) {
  const sets = view.resultSets || [], kept = new Set(sets.filter(item => item.pinned && !item.cursorSet).map(item => item.result.resultId));
  return [...new Set(sets.filter(item => item.cursorSet).map(item => item.result.resultId))].filter(id => id && !kept.has(id));
}
