import assert from 'node:assert/strict';
import {readFile,writeFile} from 'node:fs/promises';
import path from 'node:path';
import {connectNativePage} from './nativeCdp.mjs';

const [endpoint,directory,ownerId]=process.argv.slice(2);
const file=path.join(directory,'files','protected.sql');
const open=id=>connectNativePage(endpoint,45000,url=>new URL(url).searchParams.get('window')===id,'http://127.0.0.1:');
const main=await open('main'),second=await open('second');
const [owner,peer,peerId]=ownerId==='second'?[second,main,'main']:[main,second,'second'];
const editor=`window.monaco?.editor.getEditors().find(e=>document.contains(e.getDomNode()))`;
let sequence=0;
async function command(page,command,payload={},tabId='windows-check'){
  const request={type:'command',id:'windows-'+(++sequence),tabId,command,payload};
  await page.evaluate(`window.fbsdbJavaHost.postMessage(${JSON.stringify(JSON.stringify(request))});true`);
  if(command==='window.close')return;
  const reply=`window.replies.find(r=>r.requestId==='${request.id}')`;
  await page.until(reply,command);
  return page.evaluate(reply);
}
try{
  for(const [id,page] of [['main',main],['second',second]]){
    await page.until(`${editor} && window.fbsdbJavaHost`,'Workbench '+id,45000);
    await page.evaluate(`window.replies=[];window.fbsdbJavaHost.addEventListener('message',e=>window.replies.push(e.data));true`);
    const state=await command(page,'window.state');
    assert.equal(state.current,id);
    assert.deepEqual(state.windows.map(w=>w.id),['main','second']);
  }
  await second.until(`document.querySelector('.desktop-shell[data-window="secondary"]')`,'Secondary layout');
  await main.textClick('button','Start working');
  if(owner===main){
    const row='.workspace-tree-row[aria-label="protected.sql"]';
    await main.until(`document.querySelector('${row}')`,'Workspace file');
    await main.click(row);
  } else {
    assert.equal((await command(second,'file.openPath',{path:file})).type,'file.opened');
  }
  await owner.until(`${editor}?.getValue()==='SELECT 904 FROM dual'`,'Open protected file');
  await owner.until(`window.replies.some(r=>r.type==='file.opened')`,'File opened');
  const active="document.querySelector('.file-tab.active')?.dataset.editorTab";
  const id=await owner.evaluate(active);
  assert.ok(id);
  const draft='-- Taşınan taslak\nSELECT 905 FROM dual';
  await owner.evaluate(`${editor}.setValue(${JSON.stringify(draft)})`);
  await owner.frame();
  const move=async(from,to,label)=>{
    await from.paletteCommand('Window: Move to '+label+' (keeps its session and results)');
    await from.until(`window.replies.some(r=>r.type==='window.moved')`,'Successful transfer');
    await to.until(`${active}===${JSON.stringify(id)} && ${editor}?.getValue()===${JSON.stringify(draft)}`,'Dirty editor transferred');
    await from.until(`![...document.querySelectorAll('.file-tab')].some(t=>t.dataset.editorTab===${JSON.stringify(id)})`,'Source released tab');
  };
  const label=page=>page===main?'Main Window':'Window 2';
  // Hold just this move request so an edit can arrive after the snapshot was taken.
  await owner.evaluate(`(()=>{
    const host=window.fbsdbJavaHost,post=host.postMessage.bind(host);
    host.postMessage=body=>{
      if(JSON.parse(body).command!=='window.moveTab')return post(body);
      host.postMessage=post;window.resumeMove=()=>post(body);
    };
  })()`);
  await owner.paletteCommand('Window: Move to '+label(peer)+' (keeps its session and results)');
  await owner.until('!!window.resumeMove','Transfer captured');
  await owner.evaluate(`${editor}.setValue('SELECT 906 FROM dual')`);
  await owner.frame();
  await owner.evaluate('window.resumeMove();true');
  await owner.until(`window.replies.some(r=>r.type==='window.moveFailed'&&r.message.includes('source tab changed'))`,'Changed source retained');
  assert.equal(await owner.evaluate(`${editor}.getValue()`),'SELECT 906 FROM dual');
  await owner.evaluate(`${editor}.setValue(${JSON.stringify(draft)})`);
  await owner.frame();
  // Simulate a renderer that stopped accepting transfers after its window was listed.
  await peer.evaluate('window.restoreReceiver=window.fbsdbJavaHost.receiveTransfer;window.fbsdbJavaHost.receiveTransfer=()=>false;true');
  await owner.paletteCommand('Window: Move to '+label(peer)+' (keeps its session and results)');
  await owner.until(`window.replies.some(r=>r.type==='window.moveFailed'&&r.message.includes('could not accept'))`,'Destination refused transfer');
  await peer.evaluate('window.fbsdbJavaHost.receiveTransfer=window.restoreReceiver;true');
  assert.equal(await owner.evaluate(active),id);
  assert.equal(await owner.evaluate(`${editor}.getValue()`),draft);
  await move(owner,peer,label(peer));
  const stale=await command(owner,'tab.close',{},id);
  assert.equal(stale.type,'host.error');
  assert.match(stale.message,/moved to another window/);
  const protectedFile=await command(owner,'workspace.recycleEntry',{path:file,confirmed:true});
  assert.equal(protectedFile.type,'workspace.error');
  assert.match(protectedFile.message,/Close all SQL tabs/);
  await move(peer,owner,label(owner));
  console.log('PASS rejected handoff, dirty file round trip and late source command refusal');
  const recycle=()=>command(peer,'workspace.recycleEntry',{path:file,confirmed:true});
  const refused=await recycle();
  assert.equal(refused.type,'workspace.error');
  assert.match(refused.message,/Close all SQL tabs/);
  assert.equal(await readFile(file,'utf8'),'SELECT 904 FROM dual');
  console.log('PASS peer window protects open file');
  await command(owner,'window.close');
  await peer.until(`window.replies.some(r=>r.type==='window.list'&&r.windows.length===1&&r.current==='${peerId}')`,'Surviving renderer notified');
  assert.equal((await recycle()).type,'workspace.changed');
  await assert.rejects(readFile(file),{code:'ENOENT'});
  await peer.evaluate(`${editor}.setValue('SELECT 2 FROM dual')`);
  assert.equal(await peer.evaluate(`${editor}.getValue()`),'SELECT 2 FROM dual');
  console.log(`PASS closing ${ownerId} releases file and leaves ${peerId} usable`);
  await command(peer,'window.close');
  await writeFile(path.join(directory,'report.json'),JSON.stringify({status:'passed',ownerId,checks:['window identities','changed source refusal','rejected handoff','dirty file round trip','late command refusal','peer recycle refusal','owner close','peer recycle success','surviving editor']},null,2));
} finally {main.close();second.close();}
