import test from 'node:test';
import assert from 'node:assert/strict';
import { aliasTarget, filterAliases } from '../src/tnsAliasFilter.js';
const aliases = [
  { id: 'HR_FIN', host: 'a', port: '1521', service: 'x', source: 'C:\\ora\\tnsnames.ora' }, { id: 'FIN_DEV', host: 'ora-dev', port: '1521', service: 'fin', source: 'C:\\ora\\tnsnames.ora' },
  { id: 'CRM', host: 'fin-host', port: '1522', service: 'crm', source: 'D:\\team\\extra.ora' }, { id: 'BROKEN', source: 'D:\\team\\extra.ora' }];
const ids = query => filterAliases(aliases, query).map(alias => alias.id);
test('aliases match by words in any order, names that start with the text first', () => {
  assert.deepEqual(ids('fin'), ['FIN_DEV', 'HR_FIN', 'CRM']); assert.deepEqual(ids('DEV fin'), ['FIN_DEV']); assert.deepEqual(ids('1522/crm'), ['CRM']);
  assert.deepEqual(ids('extra'), ['CRM', 'BROKEN']); assert.deepEqual(ids('team'), [], 'folders are not searched'); assert.deepEqual(ids('nope'), []);
  assert.equal(filterAliases(aliases, '  '), aliases);
});
test('an alias without an address has an empty target', () => { assert.equal(aliasTarget(aliases[3]), ''); assert.equal(aliasTarget(aliases[1]), 'ora-dev:1521/fin'); });
