import assert from 'node:assert/strict';
import {writeFile,readFile,readdir} from 'node:fs/promises';
import {execFileSync} from 'node:child_process';
import {gunzipSync} from 'node:zlib';
import path from 'node:path';
import {connectNativePage} from './nativeCdp.mjs';

const [endpoint,directory,driver='manual']=process.argv.slice(2);
const manual=driver==='manual';
const cdp=await connectNativePage(endpoint,45000,()=>true,'http://127.0.0.1:');
const checks=[];
const expectedCsv='\uFEFF"Text","Exact"\r\n"İstanbul, ""quoted"" 😀","9007199254740993"\r\n';
const editor='window.monaco?.editor.getEditors().find(e=>document.contains(e.getDomNode()))';
const pass=name=>{checks.push(name);console.log('PASS '+name)};
function picker(file,action,title,suggestion){
  if(manual){console.log('PICKER_WAITING: '+path.join(directory,file));return}
  execFileSync('java',['-cp','build/libs/fbsdb.jar;build/classes/java/test','fbsdb.PackagedSavePicker',driver,directory,file,action,title,suggestion],{timeout:20000});
}
async function command(id,command,payload,terminal,file,action,title,suggestion){
  const request={type:'command',id,tabId:'picker-fixture',command,payload};
  await cdp.evaluate(`window.fbsdbJavaHost.postMessage(${JSON.stringify(JSON.stringify(request))});true`);
  picker(file,action,title,suggestion);
  const messages=`window.__exportPicker.filter(r=>r.requestId===${JSON.stringify(id)})`;
  await cdp.until(`${messages}.some(r=>r.type===${JSON.stringify(terminal)}||r.type==='host.error')`,id,manual?180000:15000);
  const replies=await cdp.evaluate(messages);
  assert.equal(replies.at(-1).type,terminal,JSON.stringify(replies));
  return replies;
}
try {
  await cdp.until(`window.fbsdbJavaHost&&${editor}`,'Packaged export workbench',45000);
  if(await cdp.evaluate("!!document.querySelector('.welcome-template-grid')"))await cdp.textClick('button','Start working');
  await cdp.evaluate("window.__exportPicker=[];window.fbsdbJavaHost.addEventListener('message',({data:r})=>{if(/^(result\\.|file\\.|host\\.error|sql\\.|connection\\.connected)/.test(r.type))window.__exportPicker.push(r)});true");
  const data={columns:[{name:'Text',type:'VARCHAR2'},{name:'Exact',type:'NUMBER'}],rows:[['İstanbul, "quoted" 😀','9007199254740993']],hasMore:false};
  for(const format of manual?['csv']:['csv','csv.gz','xlsx']){
    const file=manual?'native-export.csv':'İstanbul.'+format;
    const payload={...data,format,fileName:manual?file:'native-export'};
    const send=action=>command(action+'-'+format,'result.export',payload,'result.exportComplete',file,action,'Export result','native-export.'+format);
    const target=path.join(directory,file);
    if(!manual){
      const cancelled=await send('cancel');
      assert.equal(cancelled.length,1);
      assert.equal(cancelled[0].cancelled,true);
      assert.equal(cancelled[0].consumed,false);
      assert.equal(cancelled[0].success,false);
      await assert.rejects(readFile(target),{code:'ENOENT'});
    }
    const replies=await send('save');
    assert.equal(replies.at(-1).success,true,JSON.stringify(replies));
    assert.deepEqual(replies.map(r=>r.type),['result.exportProgress','result.exportComplete']);
    const bytes=await readFile(target);
    assert.equal(replies.at(-1).bytesWritten,bytes.length);
    if(format==='xlsx')picker(file,'verify-xlsx','','');
    else assert.equal((format==='csv.gz'?gunzipSync(bytes):bytes).toString('utf8'),expectedCsv);
    pass(format+' native '+(manual?'':'cancel and ')+'save, progress and content');
  }
  if(!manual){
    const title='Save Oracle source',sql="SELECT 'Çalışma 😀' FROM dual";
    const generated='oluşturulan.sql';
    for(const action of ['cancel','save']){
      const [reply]=await command('generated-'+action,'result.exportSql',{sql},'result.sqlExported',generated,action,title,'merge-draft.sql');
      assert.equal(reply.cancelled,action==='cancel');
      if(action==='cancel')await assert.rejects(readFile(path.join(directory,generated)),{code:'ENOENT'});
    }
    assert.equal(await readFile(path.join(directory,generated),'utf8'),sql);
    pass('Generated SQL cancellation and UTF-8 save');
    const name='sorgu-İ.sql',target=path.join(directory,name);
    await cdp.evaluate(`${editor}.setValue(${JSON.stringify(sql)})`);
    await cdp.frame();
    for(const action of ['cancel','save']){
      await cdp.paletteCommand('Save SQL file');
      picker(name,action,title,'Query 1.sql');
      const type=action==='cancel'?'file.saveCancelled':'file.saved';
      await cdp.until(`window.__exportPicker.some(r=>r.type==='${type}')`,type);
      assert.equal(await cdp.evaluate(`${editor}.getValue()`),sql);
      if(action==='cancel')await assert.rejects(readFile(target),{code:'ENOENT'});
    }
    assert.equal(await readFile(target,'utf8'),sql);
    const updated=sql+'\n-- Güncel';
    await cdp.evaluate(`${editor}.setValue(${JSON.stringify(updated)})`);
    await cdp.frame();
    await cdp.key('s',2);
    await cdp.until("window.__exportPicker.filter(r=>r.type==='file.saved').length===2",'Save to selected path');
    assert.equal(await readFile(target,'utf8'),updated);
    assert.deepEqual(await cdp.evaluate("window.__exportPicker.filter(r=>r.type==='file.saved').map(r=>r.path)"),[target,target]);
    assert.deepEqual(await cdp.evaluate("window.__exportPicker.filter(r=>r.type.startsWith('sql.')||r.type==='connection.connected'||r.type==='host.error').map(r=>r.type)"),[]);
    assert.deepEqual((await readdir(directory)).filter(f=>f.endsWith('.partial')),[]);
    pass('Editor cancel, retry and subsequent Ctrl+S without execution');
  }
  await writeFile(path.join(directory,'report.json'),JSON.stringify({status:'passed',manual,checks},null,2));
} finally {cdp.close();}
