import test from 'node:test';
import assert from 'node:assert/strict';
import { languageObjects, oracleLanguageCompletions } from '../src/oracleLanguageService.js';

const kinds=['TABLE','VIEW','PACKAGE','PROCEDURE','FUNCTION','TRIGGER','SEQUENCE','INDEX'];
const objects=Array.from({length:80000},(_,i)=>({owner:'SCHEMA_'+String(i%100).padStart(3,'0'),name:kinds[i%8]+'_CUSTOMER_'+i,type:kinds[i%8],columns:[]}));
const options={objects,metadata:[{...objects[0],columns:[{name:'CUSTOMER_ID',type:'NUMBER'}]}],systemObjects:[],currentSchema:'SCHEMA_000',settings:{},automatic:true};
const complete=source=>oracleLanguageCompletions(source,source.length,options).candidates;

test('80,000 objects in 100 schemas are suggested without a noticeable wait',()=>{
  complete('SEL');
  const started=performance.now();
  assert.ok(complete('SEL').some(item=>item.label==='SELECT'));
  assert.ok(complete('BEGIN PACK').some(item=>item.label.startsWith('PACKAGE_CUSTOMER_')));
  assert.ok(complete('SELECT * FROM TABLE_C').some(item=>item.label==='TABLE_CUSTOMER_0'));
  assert.ok(complete('SELECT * FROM SCHEMA_008.TAB').every(item=>item.object.owner==='SCHEMA_008'));
  const source='SELECT c. FROM TABLE_CUSTOMER_0 c';
  assert.ok(oracleLanguageCompletions(source,9,options).candidates.some(item=>item.label==='CUSTOMER_ID'));
  const elapsed=performance.now()-started;
  // It took minutes when every routine was looked up in the whole list.
  assert.ok(elapsed<3000,`Five requests took ${Math.round(elapsed)} ms`);
});

test('loaded details replace the listed object, add unlisted ones and leave the list itself alone',()=>{
  const listed=[{owner:'A',name:'T',type:'TABLE',columns:[]}],metadata=[{owner:'A',name:'T',type:'TABLE',columns:[{name:'N'}]}],systemObjects=[{owner:'SYS',name:'DBMS_X',type:'PACKAGE'}];
  const merged=languageObjects({objects:listed,metadata,systemObjects});
  assert.deepEqual(merged.map(item=>item.name),['T','DBMS_X']);assert.equal(merged[0].columns.length,1);assert.equal(listed[0].columns.length,0);
  assert.equal(languageObjects({objects:listed,metadata,systemObjects}),merged);
  assert.equal(languageObjects({objects:listed,metadata:[]})[0].columns.length,0);
  assert.deepEqual(languageObjects(),[]);
});
