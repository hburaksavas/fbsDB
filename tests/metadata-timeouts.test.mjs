import test from 'node:test';
import assert from 'node:assert/strict';
import {OracleMetadataBroker} from '../src/oracleMetadataBroker.js';

test('slow source navigation has its own deadline while completion stays bounded',async t=>{
  t.mock.timers.enable({apis:['setTimeout']});
  let sequence=0;const sent=[];
  const broker=new OracleMetadataBroker((command,payload)=>{const id=String(++sequence);sent.push({id,command,payload});return id;},()=>{},{definitionTimeoutMs:65000});
  const target={owner:'APP',name:'ORDERS',type:'TABLE'};
  const completion=broker.load('a',target,null);
  const definition=broker.load('a',target,null,'definition');
  const analysis=broker.load('a',target,null,'objectAnalysis');
  t.mock.timers.tick(14000);
  assert.equal(await completion,null);
  assert.equal(broker.pending.size,2);
  assert.equal(sent.filter(s=>s.command==='completion.cancel').length,1);
  t.mock.timers.tick(51000);
  assert.equal(await definition,null);
  assert.equal(await analysis,null);
  assert.equal(broker.pending.size,0);
  assert.equal(sent.filter(s=>s.command==='completion.cancel').length,3);
  broker.dispose();
});
