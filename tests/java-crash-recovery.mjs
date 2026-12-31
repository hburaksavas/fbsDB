// A killed application offers its unsaved SQL again, together with what a second window of fbsDB 0.7.1 or older left behind.
import assert from 'node:assert/strict';
import {readFile,writeFile} from 'node:fs/promises';
import path from 'node:path';
import {connectNativePage} from './nativeCdp.mjs';

const [endpoint,directory,phase]=process.argv.slice(2);
const cdp=await connectNativePage(endpoint);
const editor=`window.monaco?.editor.getEditors().find(e=>document.contains(e.getDomNode()))`;
const drafts=['-- İstanbul\nSELECT 2701 FROM dual','-- İkinci pencere 🗂️\nSELECT 2702 FROM dual'];
const seed=path.join(directory,'restart-seed.json'),key='fbsdb.sqlDrafts',oldKey=key+'.earlier-launch.window-2';
async function offered(){
  await cdp.until(`document.querySelector('.draft-recovery')`,'Recovery offered',45000);
  assert.equal(await cdp.evaluate("document.querySelectorAll('.draft-recovery nav button').length"),2);
  const seen=[];
  for(const index of [1,2]){
    await cdp.click(`.draft-recovery nav label:nth-child(${index}) button`);
    seen.push(await cdp.evaluate("document.querySelector('.draft-recovery pre').textContent"));
  }
  assert.deepEqual(seen.sort(),[...drafts].sort());
  assert.equal(await cdp.evaluate("!!document.querySelector('.auth-modal')"),false);
}
try{
  await cdp.until(`${editor} && window.fbsdbJavaHost`,'Desktop ready',45000);
  const origin=await cdp.evaluate('location.origin');
  if(phase==='seed'){
    await cdp.textClick('button','Start working');
    await cdp.evaluate(`${editor}.setValue(${JSON.stringify(drafts[0])})`);
    await cdp.until(`JSON.parse(localStorage.getItem('${key}')||'{}').files?.some(f=>f.dirty&&f.content===${JSON.stringify(drafts[0])})`,'Persisted draft');
    const left={version:1,savedAt:Date.now(),activeTabId:'moved',files:[{id:'moved',name:'Query 2',path:null,content:drafts[1],dirty:true}]};
    await cdp.evaluate(`localStorage.setItem('${oldKey}',${JSON.stringify(JSON.stringify(left))});true`);
    await writeFile(seed,JSON.stringify({origin}));
    // Browser storage reaches the disk a moment after it is written; the process is killed next.
    await new Promise(done=>setTimeout(done,3000));
    console.log('PASS drafts of the window and of an earlier second window saved');
  }else if(phase==='pending'){
    await offered();
    await new Promise(done=>setTimeout(done,3000));
    console.log('PASS both drafts offered before a second forced exit without confirmation');
  }else{
    assert.equal(origin,JSON.parse(await readFile(seed,'utf8')).origin);
    await offered();
    if(await cdp.evaluate("document.querySelector('.draft-reconnect input').checked"))await cdp.click('.draft-reconnect input');
    await cdp.textClick('.draft-recovery button','Restore selected drafts');
    await cdp.until("document.querySelectorAll('.file-tab').length===2",'Both drafts restored');
    const restored=[];
    for(const id of await cdp.evaluate("[...document.querySelectorAll('.file-tab')].map(t=>t.dataset.editorTab)")){
      await cdp.click(`[data-editor-tab="${id}"] [role="tab"]`);
      await cdp.until(`document.querySelector('.file-tab.active')?.dataset.editorTab===${JSON.stringify(id)}`,'Tab shown');
      await cdp.frame();
      restored.push(await cdp.evaluate(`${editor}.getValue()`));
    }
    assert.deepEqual(restored.sort(),[...drafts].sort());
    assert.equal(await cdp.evaluate(`localStorage.getItem('${oldKey}')`),null);
    await cdp.until(`JSON.parse(localStorage.getItem('${key}')).files.every(f=>f.id.startsWith('recovered-'))`,'Recovered tabs saved');
    await writeFile(path.join(directory,'restart-report.json'),JSON.stringify({status:'passed',checks:['forced exit','second exit before confirmation','same origin','two Unicode drafts','no reconnect','old key removed']},null,2));
    console.log('PASS both drafts restored after forced process exit');
  }
}finally{cdp.close();}
