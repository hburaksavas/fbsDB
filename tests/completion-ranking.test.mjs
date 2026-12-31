import test from 'node:test';
import assert from 'node:assert/strict';
import { oracleLanguageCompletions } from '../src/oracleLanguageService.js';
import { completionMatch, completionsNeedRefresh } from '../src/oracleCompletionContext.js';
import { rankLearnedCandidates } from '../src/suggestionLearning.js';

const table = (owner, name, columns = []) => ({ owner, name, type: 'TABLE', columns: columns.map(name => ({ name, type: 'VARCHAR2(9)' })) });
const columns = ['CUSTOMER_LINE_STATUS', 'ORD_CLS_ID', 'CLS_NAME', 'CLS', 'CREATED_AT', 'MYCLSX'];
const objects = [table('APP', 'CUSTOMER_LINE_STATUS', columns), table('APP', 'CLS_ORDER'), table('CORE', 'CLS'), table('CORE', 'CLS_TYPE')];
const at = (marked, options = {}) => { const { objects: own = objects, ...rest } = options; return oracleLanguageCompletions(marked.replace('|', ''), marked.indexOf('|'), { objects: own, currentSchema: 'APP', automatic: true, ...rest }); };
const labels = (...args) => at(...args).candidates.map(item => item.label);

test('tables that start with the typed text come before initials, and an exact name leads', () => {
  assert.deepEqual(labels('SELECT * FROM cls|'), ['CLS', 'CLS_ORDER', 'CLS_TYPE', 'CUSTOMER_LINE_STATUS']);
});

test('columns that start with the typed text lead, with or without an alias', () => {
  assert.deepEqual(labels('SELECT cls| FROM CUSTOMER_LINE_STATUS').slice(0, 2), ['CLS', 'CLS_NAME']);
  assert.deepEqual(labels('SELECT x.cls| FROM CUSTOMER_LINE_STATUS x'), ['CLS', 'CLS_NAME', 'CUSTOMER_LINE_STATUS']);
  assert.deepEqual(labels('SELECT x.cls| FROM CUSTOMER_LINE_STATUS x', { settings: { matchMode: 'contains' } }), ['CLS', 'CLS_NAME', 'CUSTOMER_LINE_STATUS', 'ORD_CLS_ID', 'MYCLSX']);
  const block = 'DECLARE cls_local VARCHAR2(9); BEGIN SELECT 1 INTO cls_local FROM CUSTOMER_LINE_STATUS WHERE cls_|; END;';
  assert.deepEqual(labels(block).slice(0, 2), ['CLS_NAME', 'cls_local']);
});

test('a better name match beats the kind of suggestion and learned use', () => {
  const found = labels('SELECT ca| FROM CUSTOMER_LINE_STATUS');
  assert.ok(found.indexOf('CASE') < found.indexOf('CREATED_AT') || !found.includes('CASE') && found.indexOf('CAST') < found.indexOf('CREATED_AT'));
  const result = at('SELECT * FROM cls|'), used = result.candidates.find(item => item.label === 'CUSTOMER_LINE_STATUS');
  assert.equal(rankLearnedCandidates(result.candidates, result.context, [{ context: 'relation', key: used.key, count: 1000, last: Date.now() }]).at(-1).label, 'CUSTOMER_LINE_STATUS');
});

test('a list that was cut off, or whose order changes with more text, is asked for again', () => {
  const many = [...objects, ...Array.from({ length: 600 }, (_, index) => table('APP', 'CA_' + index))];
  const cut = at('SELECT * FROM c|', { objects: many });
  assert.equal(cut.truncated, true);
  assert.ok(!cut.candidates.some(item => item.label === 'CLS'));
  assert.equal(labels('SELECT * FROM cls|', { objects: many })[0], 'CLS');
  assert.equal(completionsNeedRefresh([{ label: 'CLS_ORDER' }, { label: 'CLS' }]), true);
  assert.equal(completionsNeedRefresh([{ label: 'CLS' }, { label: 'CLS_ORDER' }]), false);
  assert.equal(completionMatch('ORD_CLS_ID', 'cls'), -1);
});
