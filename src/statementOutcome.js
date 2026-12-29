// What a finished statement did, in words: which rows changed, where, and whether the change is committed.
// Oracle's driver also returns a count for DDL (0) and PL/SQL blocks (-1), where it means nothing.
const comments = /("[^"]*"|'(?:[^']|'')*')|--[^\n]*|\/\*[\s\S]*?\*\//g;
const name = String.raw`((?:"[^"]+"|[\w$#]+)(?:\s*\.\s*(?:"[^"]+"|[\w$#]+))*(?:\s*@\s*[\w$#.]+)?)`;
const forms = {
  INSERT: { done: 'inserted into', bare: 'inserted', target: new RegExp(`^INSERT\\s+INTO\\s+${name}`, 'i') },
  UPDATE: { done: 'updated in', bare: 'updated', target: new RegExp(`^UPDATE\\s+(?:ONLY\\s*\\(\\s*)?${name}`, 'i') },
  DELETE: { done: 'deleted from', bare: 'deleted', target: new RegExp(`^DELETE\\s+(?:FROM\\s+)?(?:ONLY\\s*\\(\\s*)?${name}`, 'i') },
  MERGE: { done: 'merged into', bare: 'merged', target: new RegExp(`^MERGE\\s+INTO\\s+${name}`, 'i') },
};
const sentence = text => text[0].toUpperCase() + text.slice(1);
const written = part => part.startsWith('"') ? part : part.toUpperCase();

export function dmlTarget(sql) {
  const text = String(sql || '').replace(comments, (_, quoted) => quoted || ' ').trim();
  const verb = /^(INSERT|UPDATE|DELETE|MERGE)\b/i.exec(text)?.[1].toUpperCase();
  if (!verb) return null;
  // INSERT ALL and inline views have no single table to name.
  const found = forms[verb].target.exec(text)?.[1];
  return { verb, table: found ? found.match(/"[^"]*"|[^"\s]+/g).map(written).join('') : '' };
}

export const affectedRows = (sql, count) => count != null && count >= 0 && dmlTarget(sql) ? count : null;

export const affectedText = count => `${count.toLocaleString('en-US')} row${count === 1 ? '' : 's'} affected`;

// One line for the query history and the run state.
export function outcomeLine({ rowsAffected, returnedRows, columns, elapsedMs }) {
  const what = rowsAffected != null ? affectedText(rowsAffected) : columns?.length ? `${returnedRows ?? 0} rows` : 'Completed';
  return `${what} · ${elapsedMs ?? 0} ms`;
}

// `transactionEnded` is set on the result when its transaction is committed or rolled back later.
export function statementNotice(result, transactionOpen) {
  const target = dmlTarget(result.executedSql), count = affectedRows(result.executedSql, result.rowsAffected), time = `${result.elapsedMs ?? 0} ms`;
  const waiting = Boolean(result.transactionPending) && !result.transactionEnded && transactionOpen !== false;
  if (target && count === 0) return {
    kind: 'warning', title: `No rows ${target.table ? `${forms[target.verb].done} ${target.table}` : forms[target.verb].bare}`,
    detail: `${{ INSERT: 'The source query returned no rows.', MERGE: 'No rows matched or were added.' }[target.verb] || 'No row matched the statement. Check its WHERE condition.'}${waiting ? ' Oracle keeps the transaction and a table lock open until you commit or roll back.' : ''} ${time}`,
    metric: result.transactionEnded ? sentence(result.transactionEnded) : undefined,
    canRollBack: waiting && Boolean(result.emptyTransaction),
  };
  const ended = result.transactionEnded || (target && result.autoCommit && !result.transactionPending ? 'committed' : '');
  return {
    kind: 'success',
    title: count == null ? 'Statement completed' : `${count.toLocaleString('en-US')} row${count === 1 ? '' : 's'} ${target.table ? `${forms[target.verb].done} ${target.table}` : forms[target.verb].bare}`,
    metric: waiting ? 'Not committed' : ended ? sentence(ended) : undefined,
    detail: `${waiting ? 'Commit or roll back when ready. ' : ''}${time}`,
  };
}

export const endTransaction = (result, state) => result && !result.columns?.length && result.transactionPending && !result.transactionEnded ? { ...result, transactionEnded: state } : result;
