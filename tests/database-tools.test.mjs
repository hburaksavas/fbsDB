import test from 'node:test';
import assert from 'node:assert/strict';
import {filterRows,formatBytes,formatMs,formatSeconds,jobDraft,markMatch,sessionTree,sortRows,storageDraft} from '../src/databaseToolsModel.js';
import {databaseTools} from '../src/databaseToolList.js';

const session=(sid,blocking=null,extra={})=>({inst_id:1,sid,blocking_session:blocking,blocking_instance:blocking&&1,...extra});
test('blocking sessions lead their waiting sessions',()=>{
  const rows=sessionTree([session(1),session(2,5),session(3,2),session(5),session(6,99)]);
  assert.deepEqual(rows.map(row=>[row.sid,row.depth,row.blocks,row.waits]),[[5,0,2,false],[2,1,1,true],[3,2,0,true],[1,0,0,false],[6,0,0,true]]);
});
test('a deadlock is listed once and does not loop',()=>{
  const rows=sessionTree([session(1,2),session(2,1)]);assert.deepEqual(rows.map(row=>row.sid).sort(),[1,2]);
});
test('the same number on another instance is another session',()=>{
  const rows=sessionTree([{...session(7),inst_id:2},session(7),session(8,7)]);assert.equal(rows.find(row=>row.blocks).inst_id,1);
});
test('sizes and durations read naturally',()=>{
  assert.equal(formatBytes(512),'512 B');assert.equal(formatBytes(1536),'1.5 KB');assert.equal(formatBytes(null),'');
  assert.equal(formatMs(3.25),'3.3 ms');assert.equal(formatMs(61000),'1 m 1 s');assert.equal(formatSeconds(3725),'1 h 2 m');
});
test('rows sort as numbers when they are numbers and keep empty values last',()=>{
  const rows=[{n:'10'},{n:null},{n:'9'}];assert.deepEqual(sortRows(rows,'n','asc').map(row=>row.n),['9','10',null]);assert.deepEqual(sortRows(rows,'n','desc').map(row=>row.n),['10','9',null]);
  assert.equal(filterRows([{a:'Hr app',b:1},{a:'x'}],'app hr',['a']).length,1);
});
test('drafts quote names and never run by themselves',()=>{
  assert.match(jobDraft({owner:'HR',name:"O'Job"},'run'),/RUN_JOB\(job_name => '"HR"\."O''Job"'/);assert.throws(()=>jobDraft({},'drop'));
  assert.equal(storageDraft('rebuild','HR',{name:'I'}),'ALTER INDEX "HR"."I" REBUILD;\n');
  assert.deepEqual(markMatch('select Missing_call','missing'),['select ','Missing','_call']);
});
test('every tool has a label and a help text',()=>{assert.equal(new Set(databaseTools.map(tool=>tool.id)).size,databaseTools.length);assert.ok(databaseTools.every(tool=>tool.label&&tool.help))});
