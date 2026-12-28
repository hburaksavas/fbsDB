import test from 'node:test';
import assert from 'node:assert/strict';
import { emptyTestBlock, nextTestName, normalizeTestWindow, routineTestBlock, testParameters, testTarget, testResults, testVariables } from '../src/testWindow.js';
import { draftSnapshot, parseDraftSnapshot } from '../src/draftRecovery.js';
import { getOracleBindNames } from '../src/oracleBinds.js';
import { getSqlStatements } from '../src/sqlStatements.js';

const storage = { getItem: () => null };
const doc = (content, types = {}) => ({ content, testWindow: { types } });

test('variables follow the binds of the block and keep their type, value and result', () => {
  const sql = "BEGIN OPEN :rc FOR SELECT 1 FROM dual; :n := :n + 1; :label := 'a'; END;";
  const rows = testVariables(doc(sql, { N: 'NUMBER' }), { storage, values: { N: '4' }, results: testResults([{ name: 'n', value: '5' }, { name: 'label', value: null }]) });
  assert.deepEqual(rows.map(row => [row.name, row.type, row.value, row.result, row.ran, row.changed]),
    [['RC', 'REFCURSOR', '', null, false, false], ['N', 'NUMBER', '4', '5', true, true], ['LABEL', 'VARCHAR2', '', null, true, false]]);
  assert.deepEqual(testResults([{ name: 'd', value: { kind: 'temporal', value: '2026-12-27T10:00:00' } }]), { D: '2026-12-27 10:00:00' });
});

test('a block sends scalars in and out, a query only in, and only the binds it uses', () => {
  const rows = [{ name: 'A', type: 'NUMBER', value: '' }, { name: 'D', type: 'DATE', value: '2026-12-27 10:30' }, { name: 'C', type: 'CLOB', value: 'x' }, { name: 'Z', type: 'NUMBER', value: '1' }];
  assert.deepEqual(testParameters('-- run\nBEGIN p(:a, :d, :c); END;', rows), [{ name: 'A', type: 'NUMBER', value: null, direction: 'IN OUT' }, { name: 'D', type: 'DATE', value: '2026-12-27 10:30:00', direction: 'IN OUT' }, { name: 'C', type: 'CLOB', value: 'x', direction: 'IN' }]);
  assert.deepEqual(testParameters('SELECT :a FROM dual', rows).map(item => item.direction), ['IN']);
});

test('a routine becomes one block whose binds carry the parameter types', () => {
  const routine = { name: 'PRICE', returnType: 'NUMBER', parameters: [{ name: 'P_ID', type: 'NUMBER', mode: 'IN' }, { name: 'P_OPT', type: 'DATE', mode: 'IN', optional: true }, { name: 'P_ROWS', type: 'REF CURSOR', mode: 'OUT' }, { name: 'P_FLAG', type: 'PL/SQL BOOLEAN', mode: 'IN/OUT' }] };
  const { sql, testWindow } = routineTestBlock({ owner: 'APP', name: 'SHOP', type: 'PACKAGE' }, routine);
  assert.deepEqual(testWindow.types, { RESULT: 'NUMBER', P_ID: 'NUMBER', P_OPT: 'DATE', P_ROWS: 'REFCURSOR', P_FLAG: 'VARCHAR2' });
  assert.deepEqual(getOracleBindNames(sql).sort(), ['P_FLAG', 'P_ID', 'P_ROWS', 'RESULT']);
  assert.match(sql, /:result := "APP"\."SHOP"\."PRICE"\(\n {6}"P_ID" => :p_id\n {4}, "P_ROWS" => :p_rows\n {4}, "P_FLAG" => v_p4\n {4}-- , "P_OPT" => :p_opt/);
  assert.match(sql, /v_p4 := \(:p_flag = 'TRUE'\);/); assert.match(sql, /:p_flag := CASE WHEN v_p4 THEN 'TRUE'/);
  assert.deepEqual(testTarget({ content: sql, testWindow }), { owner: 'APP', name: 'SHOP', type: 'PACKAGE BODY' });
  assert.equal(testTarget({ content: 'BEGIN other; END;', testWindow }), null); assert.equal(testTarget({ content: sql }), null);
  assert.deepEqual(normalizeTestWindow(testWindow), testWindow);
  assert.equal(getSqlStatements(sql).length, 1); assert.equal(getSqlStatements(emptyTestBlock).length, 1);
});

test('a parameter named like the result keeps its own bind, and unknown types ask for a value', () => {
  const { sql, testWindow } = routineTestBlock({ owner: 'APP', name: 'F', type: 'FUNCTION' }, { name: 'F', returnType: 'VARCHAR2', parameters: [{ name: 'RESULT', type: 'NUMBER', mode: 'IN' }, { name: 'P_REC', type: 'PL/SQL RECORD', mode: 'IN' }] });
  assert.deepEqual(testWindow.types, { RESULT: 'VARCHAR2', P1: 'NUMBER' });
  assert.match(sql, /v_p2 \/\* type of P_REC \*\/; -- PL\/SQL RECORD: set a value before the call/);
  assert.match(routineTestBlock({ owner: 'APP', name: 'P', type: 'PROCEDURE' }, { name: 'P', parameters: [] }).sql, /^BEGIN\n {2}"APP"\."P";\nEND;/);
});

test('commented defaults compile when enabled and locals get a usable type', () => {
  const optional = (name, type) => ({ name, type, mode: 'IN', optional: true });
  const { sql, testWindow } = routineTestBlock({ owner: 'APP', name: 'P', type: 'PROCEDURE' }, { name: 'P', parameters: [optional('P_ON', 'BOOLEAN'), optional('P_REC', 'APP.T_REC'), { name: 'P_RAW', type: 'RAW', mode: 'IN' }, { name: 'P_AT', type: 'TIMESTAMP(6)WITHTIMEZONE', mode: 'OUT' }] });
  assert.match(sql, /"P_ON" => \(:p_on = 'TRUE'\) {3}\(has a default\)/); assert.match(sql, /"P_REC" => \/\* APP\.T_REC \*\//);
  assert.match(sql, /v_p3 RAW\(32767\);/); assert.match(sql, /v_p4 TIMESTAMP WITH TIME ZONE;/); assert.deepEqual(testWindow.types, { P_ON: 'VARCHAR2' });
});

test('recovered drafts stay test windows without their values', () => {
  const tab = { id: 'a', name: 'Test 1', content: 'BEGIN :n := 1; END;', dirty: true, testWindow: { types: { N: 'NUMBER', X: 'EVIL' }, values: { N: 'secret' } } };
  const json = JSON.stringify(draftSnapshot([tab], 'a', null, 1)); assert.ok(!json.includes('secret'));
  assert.deepEqual(parseDraftSnapshot(json).files[0].testWindow, { types: { N: 'NUMBER' } });
  assert.equal(normalizeTestWindow(null), undefined); assert.equal(nextTestName([{ name: 'Test 1' }, { name: 'Test 3' }]), 'Test 2');
});
