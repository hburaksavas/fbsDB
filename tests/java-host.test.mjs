import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';

async function hostFixture(respond) {
  const calls=[], timers=[], listeners=new Map(), messages=[];
  const window={addEventListener:(name,handler)=>listeners.set(name,handler)};
  const context={window,document:{baseURI:'http://127.0.0.1:1234/private/'},URL,crypto,EventTarget,MessageEvent,TextDecoder,
    setInterval:(callback,interval)=>{timers.push({callback,interval});return 1;},clearInterval:id=>timers.push({cleared:id}),
    fetch:async(url,options)=>{calls.push(options);return respond(options);}};
  vm.runInNewContext(await readFile(new URL('../java/src/main/resources/web/java-host.js',import.meta.url),'utf8'),context);
  window.fbsdbJavaHost.addEventListener('message',event=>messages.push(event.data));
  return {host:window.fbsdbJavaHost,calls,timers,listeners,messages};
}

test('Java host renews its lease and closes without replaying commands',async()=>{
  const fixture=await hostFixture(options=>({ok:true,status:204,json:async()=>options.method==='POST'?[{type:'host.ready'}]:[]}));
  await fixture.host.postMessage(JSON.stringify({type:'ui.ready',tabId:'a'}));
  assert.equal(fixture.messages[0].type,'host.ready');
  assert.equal(fixture.timers[0].interval,15000);
  await fixture.timers[0].callback();
  fixture.listeners.get('pagehide')({persisted:false});
  await new Promise(resolve=>setImmediate(resolve));
  assert.deepEqual(fixture.calls.map(call=>call.method),['PUT','POST','PATCH','DELETE']);
  assert.equal(fixture.calls.at(-1).keepalive,true);
  assert.equal(fixture.timers.at(-1).cleared,1);
});

test('expired Java host cannot silently recreate a session or retry a write',async()=>{
  const fixture=await hostFixture(options=>({ok:options.method==='PUT',status:options.method==='PUT'?204:410}));
  await fixture.timers[0].callback();
  await fixture.host.postMessage(JSON.stringify({id:'write',tabId:'a',command:'transaction.commit'}));
  assert.deepEqual(fixture.calls.map(call=>call.method),['PUT','PATCH']);
  assert.equal(fixture.messages[0].requestId,'write');
  assert.equal(fixture.messages[0].connected,false);
  assert.equal(fixture.messages[0].transactionPending,false);
  assert.match(fixture.messages[0].message,/Reload and reconnect/);
});

test('temporary heartbeat loss does not replay SQL and allows a later heartbeat',async()=>{
  let patches=0;
  const fixture=await hostFixture(options=>{
    if(options.method==='PATCH'&&++patches===1)throw new Error('network lost');
    return {ok:true,status:204,json:async()=>[]};
  });
  await fixture.timers[0].callback();
  await fixture.timers[0].callback();
  assert.deepEqual(fixture.calls.map(call=>call.method),['PUT','PATCH','PATCH']);
  assert.equal(fixture.messages.length,0);
});

test('Java stream delivers progress before completion and decodes split Unicode frames',async()=>{
  let stream;
  const response=new Response(new ReadableStream({start(controller){stream=controller;}}),{headers:{'content-type':'application/x-ndjson'}});
  const fixture=await hostFixture(options=>options.method==='POST'?response:{ok:true});
  const pending=fixture.host.postMessage(JSON.stringify({id:'export',tabId:'a',command:'result.export'}));
  await new Promise(resolve=>setImmediate(resolve));
  const bytes=new TextEncoder().encode(JSON.stringify({data:{type:'result.exportProgress',message:'İstanbul 😀'}})+'\n');
  for(const byte of bytes)stream.enqueue(Uint8Array.of(byte));
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(fixture.messages[0].message,'İstanbul 😀');
  stream.enqueue(new TextEncoder().encode('{"data":{"type":"result.exportComplete","success":true},"end":true}\n'));stream.close();
  await pending;
  assert.deepEqual(fixture.messages.map(item=>item.type),['result.exportProgress','result.exportComplete']);
  assert.equal(fixture.calls.filter(item=>item.method==='POST').length,1);
});

test('a reply of many chunks is joined into one frame, also when a chunk holds the end of one and the start of the next',async()=>{
  const line=JSON.stringify({data:{type:'schema.loaded',objects:Array.from({length:20000},(_,i)=>'NAME_'+i)}})+'\n'+'{"data":{"type":"schema.loading"}}\n{"end":true}\n';
  const bytes=new TextEncoder().encode(line);
  const response=new Response(new ReadableStream({start(controller){for(let at=0;at<bytes.length;at+=1000)controller.enqueue(bytes.slice(at,at+1000));controller.close();}}),{headers:{'content-type':'application/x-ndjson'}});
  const fixture=await hostFixture(options=>options.method==='POST'?response:{ok:true});
  await fixture.host.postMessage(JSON.stringify({id:'list',tabId:'a',command:'schema.refresh'}));
  assert.deepEqual(fixture.messages.map(item=>item.type),['schema.loaded','schema.loading']);assert.equal(fixture.messages[0].objects.length,20000);
});

test('an interrupted stream reports an unconfirmed outcome without replaying the command',async()=>{
  const response=new Response('{"data":{"type":"sql.stage","stage":"Executing"}}\n',{headers:{'content-type':'application/x-ndjson'}});
  const fixture=await hostFixture(options=>options.method==='POST'?response:{ok:true});
  await fixture.host.postMessage(JSON.stringify({id:'write',tabId:'a',command:'sql.execute'}));
  assert.deepEqual(fixture.messages.map(item=>item.type),['sql.stage','host.error']);
  assert.match(fixture.messages[1].message,/outcome could not be confirmed/);
  assert.equal(fixture.messages[1].requestId,'write');
  assert.equal(fixture.calls.filter(item=>item.method==='POST').length,1);
});

test('an interrupted export invalidates the consumed cursor and ends export progress without retry',async()=>{
  const fixture=await hostFixture(options=>options.method==='POST'?new Response('{"data":{"type":"result.exportProgress"}}\n',{headers:{'content-type':'application/x-ndjson'}}):{ok:true});
  await fixture.host.postMessage(JSON.stringify({id:'export',tabId:'a',command:'result.export',payload:{resultId:'cursor'}}));
  const reply=fixture.messages.at(-1);assert.equal(reply.type,'result.exportComplete');assert.equal(reply.success,false);assert.equal(reply.consumed,true);assert.equal(reply.resultId,'cursor');
  assert.equal(fixture.calls.filter(item=>item.method==='POST').length,1);
});

test('a complete final frame acknowledges the operation without waiting for a transport close',async()=>{
  let reads=0;
  const fixture=await hostFixture(options=>options.method==='POST'?{ok:true,headers:{get:()=> 'application/x-ndjson'},body:{getReader:()=>({read:async()=>{if(++reads>1)throw new Error('connection lost after acknowledgement');return {value:new TextEncoder().encode('{"data":{"type":"result.exportComplete","success":true},"end":true}\n'),done:false};},cancel:async()=>{},releaseLock(){}})}}:{ok:true});
  await fixture.host.postMessage(JSON.stringify({id:'export',tabId:'a',command:'result.export'}));
  assert.equal(reads,1);assert.deepEqual(fixture.messages.map(reply=>reply.type),['result.exportComplete']);assert.equal(fixture.messages[0].success,true);
});

test('interrupted scripts end progress with confirmed step counts and preserve uncertain pending work',async()=>{
  const frames=[{type:'script.step',status:'Succeeded'},{type:'script.step',status:'Failed'},{type:'script.step',status:'Running'}].map(data=>JSON.stringify({data})+'\n').join('');
  const fixture=await hostFixture(options=>options.method==='POST'?new Response(frames,{headers:{'content-type':'application/x-ndjson'}}):{ok:true});
  await fixture.host.postMessage(JSON.stringify({id:'script',tabId:'a',command:'script.execute'}));
  assert.equal(fixture.messages.at(-2).type,'host.error');
  const done=fixture.messages.at(-1);assert.equal(done.type,'script.completed');assert.equal(done.completed,2);assert.equal(done.failed,1);assert.equal(done.cancelled,true);assert.equal(done.transactionPending,true);
  assert.equal(fixture.calls.filter(item=>item.method==='POST').length,1);
});

test('expired script transport ends progress without claiming pending work on a closed session',async()=>{
  const fixture=await hostFixture(options=>({ok:options.method==='PUT',status:options.method==='PUT'?204:410}));
  await fixture.host.postMessage(JSON.stringify({id:'script',tabId:'a',command:'script.execute'}));
  assert.equal(fixture.messages.at(-1).type,'script.completed');assert.equal(fixture.messages.at(-1).transactionPending,false);assert.equal(fixture.messages.at(-2).connected,false);
});
