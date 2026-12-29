import test from 'node:test';
import assert from 'node:assert/strict';
import { sharedSchemaObjects } from '../src/sharedSchemaLists.js';

test('tabs with the same connection and list version share one object list',()=>{
  const list=()=>[{owner:'A',name:'T',type:'TABLE'}],first=list();
  assert.equal(sharedSchemaObjects({objects:first,listKey:'a',listVersion:'1'}),first);
  assert.equal(sharedSchemaObjects({objects:list(),listKey:'a',listVersion:'1'}),first);
  const newer=list(),other=list(),unnamed=list();
  assert.equal(sharedSchemaObjects({objects:newer,listKey:'a',listVersion:'2'}),newer);
  assert.equal(sharedSchemaObjects({objects:other,listKey:'b',listVersion:'2'}),other);
  assert.equal(sharedSchemaObjects({objects:unnamed}),unnamed);
  assert.deepEqual(sharedSchemaObjects({}),[]);
});
