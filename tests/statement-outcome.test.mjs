import test from 'node:test';
import assert from 'node:assert/strict';
import { affectedRows, dmlTarget, endTransaction, outcomeLine, statementNotice } from '../src/statementOutcome.js';

test('the changed table is read from the statement', () => {
  const at = sql => { const found = dmlTarget(sql); return found && `${found.verb} ${found.table}`; };
  assert.equal(at('update employees e set e.a = 1'), 'UPDATE EMPLOYEES');
  assert.equal(at('/* note */ -- delete from x\nUPDATE /*+ parallel */ hr . "Emp Data" SET a=1'), 'UPDATE HR."Emp Data"');
  assert.equal(at('DELETE employees'), 'DELETE EMPLOYEES'); assert.equal(at('delete from only (hr.v) where 1=1'), 'DELETE HR.V');
  assert.equal(at('INSERT INTO t(a) VALUES (1)'), 'INSERT T'); assert.equal(at('MERGE INTO t@prod.link USING s ON (1=1)'), 'MERGE T@PROD.LINK');
  assert.equal(at('INSERT ALL INTO a VALUES (1) INTO b VALUES (2) SELECT * FROM dual'), 'INSERT ');
  assert.equal(at('UPDATE (SELECT * FROM t) SET a=1'), 'UPDATE ');
  for (const sql of ['BEGIN UPDATE t SET a=1; END;', 'CREATE TABLE t(a NUMBER)', 'updates', '', null]) assert.equal(dmlTarget(sql), null);
});
test('only DML has an affected row count', () => {
  assert.equal(affectedRows('DELETE t', 0), 0); assert.equal(affectedRows('BEGIN NULL; END;', -1), null); assert.equal(affectedRows('CREATE TABLE t(a NUMBER)', 0), null);
  assert.equal(outcomeLine({ rowsAffected: 1, elapsedMs: 4 }), '1 row affected · 4 ms'); assert.equal(outcomeLine({ rowsAffected: null, returnedRows: 0, columns: [], elapsedMs: 4 }), 'Completed · 4 ms');
  assert.equal(outcomeLine({ returnedRows: 0, columns: [{}], elapsedMs: 4 }), '0 rows · 4 ms');
});
test('the notice names the change and follows its transaction', () => {
  const result = { executedSql: 'UPDATE employees SET a=1', rowsAffected: 1200, elapsedMs: 5, transactionPending: true };
  assert.deepEqual(statementNotice(result, true), { kind: 'success', title: '1,200 rows updated in EMPLOYEES', metric: 'Not committed', detail: 'Commit or roll back when ready. 5 ms' });
  assert.equal(statementNotice(endTransaction(result, 'committed'), false).metric, 'Committed');
  // A later statement's open transaction does not make an ended one pending again.
  assert.equal(statementNotice(endTransaction(result, 'rolled back'), true).metric, 'Rolled back');
  assert.equal(statementNotice(result, false).metric, undefined, 'An unknown end, such as a disconnect, claims nothing');
  assert.equal(statementNotice({ ...result, transactionPending: false, autoCommit: true }, false).metric, 'Committed');
  const none = statementNotice({ ...result, rowsAffected: 0 }, true);
  assert.equal(none.kind, 'warning'); assert.equal(none.title, 'No rows updated in EMPLOYEES'); assert.match(none.detail, /WHERE.*table lock/); assert.equal(none.canRollBack, false);
  const empty = { ...result, rowsAffected: 0, emptyTransaction: true };
  assert.equal(statementNotice(empty, true).canRollBack, true); assert.equal(statementNotice(empty, false).canRollBack, false);
  const ended = statementNotice(endTransaction(empty, 'rolled back'), true); assert.equal(ended.canRollBack, false); assert.equal(ended.metric, 'Rolled back'); assert.doesNotMatch(ended.detail, /lock/);
  assert.equal(statementNotice({ executedSql: 'CREATE TABLE t(a NUMBER)', rowsAffected: 0, autoCommit: true }).title, 'Statement completed');
  assert.equal(statementNotice({ executedSql: 'BEGIN p; END;', rowsAffected: null, autoCommit: true }).metric, undefined);
});
test('grids and finished transactions keep their result object', () => {
  const grid = { columns: [{}], transactionPending: true }, done = { transactionPending: true, transactionEnded: 'committed' };
  assert.equal(endTransaction(grid, 'committed'), grid); assert.equal(endTransaction(done, 'rolled back'), done); assert.equal(endTransaction(null, 'committed'), null);
});
