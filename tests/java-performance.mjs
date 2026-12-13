import assert from 'node:assert/strict';
import { connectNativePage } from './nativeCdp.mjs';

const [endpoint,start]=process.argv.slice(2);
const cdp=await connectNativePage(endpoint,45000,()=>true,'http://127.0.0.1:');
try {
  await cdp.until("document.querySelector('.monaco-editor textarea') && window.fbsdbJavaHost",'Packaged editor',45000);
  const editorMs=Date.now()-Number(start);
  const credentials={profileId:'jdbc',user:process.env.FBSDB_TEST_USER,password:process.env.FBSDB_TEST_PASSWORD};
  const timings=await cdp.evaluate(`(async auth=>{
    const host=window.fbsdbJavaHost, tabId='benchmark-'+crypto.randomUUID();
    const started=performance.now();
    let schemaMs,ok=false,failed=false;
    host.addEventListener('message',({data})=>{
      if(data.tabId!==tabId)return;
      if(data.type==='schema.loaded'&&data.objects.some(o=>o.name==='FBSJ_UI'))schemaMs=Math.round(performance.now()-started);
      if(data.type==='host.error')failed=true;
      if(data.type==='sql.result')ok=data.rows[0][0]==='42';
    });
    const send=(command,payload)=>host.postMessage(JSON.stringify({type:'command',command,id:crypto.randomUUID(),tabId,payload}));
    await send('connection.connect',auth);
    await send('sql.execute',{sql:'SELECT 42 FROM dual'});
    const connectAndSelectMs=Math.round(performance.now()-started);
    await send('connection.disconnect',{});
    return {schemaMs,connectAndSelectMs,ok:ok&&!failed};
  })(${JSON.stringify(credentials)})`);
  assert.ok(timings.ok&&timings.schemaMs>0,'Expected schema and first SELECT');
  console.log(JSON.stringify({editorMs,...timings}));
  await cdp.evaluate("window.fbsdbJavaHost.postMessage(JSON.stringify({type:'command',id:crypto.randomUUID(),command:'window.close',tabId:'benchmark',payload:{}}));true");
} finally {cdp.close();}
