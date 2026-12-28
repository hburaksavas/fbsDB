import test from 'node:test';
import assert from 'node:assert/strict';
import { cursorOutput, replaceableResultIds, withCursorResults } from '../src/cursorResults.js';
import { cursorBindNames } from '../src/oracleBinds.js';
import { inlineBindParameters } from '../src/inlineBinds.js';
import { projectBindDefinitions } from '../src/bindDefinitions.js';
import { createResultSessions } from '../src/resultSessions.js';

const page = (name, id, more = {}) => ({ name, implicit: false, resultId: id, columns: [{ name: 'N', type: 'NUMBER' }], rows: [['1']], returnedRows: 1, hasMore: true, ...more });
const reply = (...cursorResults) => ({ type: 'sql.result', columns: [], rows: [], rowsAffected: -1, returnedRows: 0, elapsedMs: 9, transactionPending: true, cursorResults });

test('the first readable cursor is the result and unreadable ones are only reported', () => {
  const message = reply({ name: 'A', implicit: false, error: 'The cursor was not opened.' }, page('B', 'b'), page('Result set 1', 'i', { implicit: true, hasMore: false }));
  const shown = withCursorResults(message);
  assert.equal(shown.resultId, 'b'); assert.equal(shown.cursorName, ':B'); assert.equal(shown.rowsAffected, undefined);
  assert.equal(shown.elapsedMs, 9); assert.equal(shown.transactionPending, true); assert.equal(shown.cursorResults, undefined);
  assert.deepEqual(shown.cursorSets.map(item => item.cursorName), ['Result set 1']);
  assert.deepEqual(cursorOutput(message, { B: 'P_ROWS' }), ['A (REFCURSOR): could not be read. The cursor was not opened.', 'P_ROWS (REFCURSOR): 1+ rows, shown in Results', 'Result set 1: 1 rows, shown in Results']);
  const plain = { type: 'sql.result', columns: [], rows: [] }; assert.equal(withCursorResults(plain), plain);
  const failed = reply({ name: 'A', error: 'x' }); assert.equal(withCursorResults(failed), failed);
});

test('cursors of a call are replaced by the next run unless pinned, and page separately', () => {
  const store = createResultSessions(), publish = (value, script) => store.publish('t', withCursorResults(value), {}, script);
  publish(reply(page('A', 'a'), page('B', 'b'), page('C', 'c')));
  assert.equal(store.tabs.t.latestResultName, ':A'); assert.deepEqual(store.tabs.t.resultSets.map(item => item.label), [':B', ':C']);
  store.appendPage('t', { resultId: 'b', offset: 1, rows: [['2']], hasMore: false });
  assert.equal(store.tabs.t.resultSets[0].result.rows.length, 2); assert.equal(store.tabs.t.queryResult.rows.length, 1);
  assert.deepEqual(replaceableResultIds(store.tabs.t), ['b', 'c']);
  store.update('t', 'selectedResultKey', store.tabs.t.resultSets[0].key); store.pin('t');
  assert.deepEqual(replaceableResultIds(store.tabs.t), ['c']);
  publish({ type: 'sql.result', columns: [], rows: [], resultId: 'next' });
  assert.deepEqual(store.tabs.t.resultSets.map(item => item.result.resultId), ['b']); assert.equal(store.tabs.t.latestResultName, null);
  store.update('t', 'selectedResultKey', store.tabs.t.resultSets[0].key); store.pin('t'); assert.equal(store.tabs.t.resultSets.length, 0);
});

test('script steps keep every cursor', () => {
  const store = createResultSessions(), script = { running: true, requestId: 's', index: 1 };
  store.publish('t', withCursorResults(reply(page('A', 'a'), page('B', 'b'))), {}, script);
  store.publish('t', { columns: [], rows: [] }, {}, { ...script, index: 2 });
  assert.deepEqual(store.tabs.t.resultSets.map(item => item.label), ['Script 2 :A', 'Script 2 :B', 'Script 3']);
});

test('binds a block opens itself are cursors without asking; saved types win', () => {
  const sql = "BEGIN OPEN :rc FOR SELECT ':x' FROM t WHERE id = :id; open :Other for v_sql; END;";
  assert.deepEqual(cursorBindNames(sql), ['RC', 'OTHER']); assert.deepEqual(cursorBindNames('SELECT :open FROM dual'), []);
  assert.deepEqual(inlineBindParameters(['RC'], () => ({ type: 'REFCURSOR', value: '' })), { parameters: [{ name: 'RC', type: 'REFCURSOR', value: null }], missing: [] });
  const storage = { getItem: () => JSON.stringify([{ name: 'RC', type: 'NUMBER' }]) }, variables = [{ name: 'RC', type: 'REFCURSOR' }];
  assert.equal(projectBindDefinitions({ getItem: () => null }, null, ['RC'], variables)[0].type, 'REFCURSOR');
  assert.equal(projectBindDefinitions(storage, 'a.sql', ['RC'], variables)[0].type, 'NUMBER');
});
