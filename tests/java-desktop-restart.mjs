import assert from 'node:assert/strict';
import {readFile,writeFile} from 'node:fs/promises';
import path from 'node:path';
import {connectNativePage} from './nativeCdp.mjs';

const [endpoint,directory,phase]=process.argv.slice(2);
const cdp=await connectNativePage(endpoint,45000,()=>true,'http://127.0.0.1:');
const editor=`window.monaco?.editor.getEditors().find(e=>document.contains(e.getDomNode()))`;
const content="-- Unsaved restart recovery \u0130stanbul\nSELECT 8675309 FROM dual";
try {
  await cdp.until(`${editor} && window.fbsdbJavaHost`,'Packaged restart workbench',45000);
  const origin=await cdp.evaluate('location.origin');
  if(phase==='close') {
    await cdp.evaluate(`window.fbsdbJavaHost.postMessage(JSON.stringify({type:'command',id:crypto.randomUUID(),tabId:'restart',command:'window.close',payload:{}}));true`).catch(()=>{});
  } else if(phase==='seed') {
    if(await cdp.evaluate(`[...document.querySelectorAll('button')].some(b=>b.textContent.trim()==='Start working')`))await cdp.textClick('button','Start working');
    await cdp.evaluate(`${editor}.setValue(${JSON.stringify(content)})`);
    await cdp.until(`JSON.parse(localStorage.getItem('fbsdb.sqlDrafts')||'{}').files?.some(f=>f.content===${JSON.stringify(content)}&&f.dirty)`,'Unsaved draft persisted before application exit');
    await writeFile(path.join(directory,'restart-seed.json'),JSON.stringify({origin,content}));
    await cdp.evaluate(`window.fbsdbJavaHost.postMessage(JSON.stringify({type:'command',id:crypto.randomUUID(),tabId:document.querySelector('.file-tab.active')?.dataset.editorTab||'restart',command:'window.close',payload:{}}));true`).catch(()=>{});
  } else {
    const saved=JSON.parse(await readFile(path.join(directory,'restart-seed.json'),'utf8'));
    assert.equal(origin,saved.origin,'Persisted origin after full process restart');
    await cdp.until(`document.querySelector('[aria-label="Restore SQL drafts"]')`,'Recovery offered after process restart');
    assert.equal(await cdp.evaluate(`!!document.querySelector('.auth-modal')`),false,'Recovery offer does not connect before user action');
    if(await cdp.evaluate(`document.querySelector('.draft-reconnect input').checked`))await cdp.click('.draft-reconnect input');
    await cdp.textClick('.draft-recovery button','Restore selected drafts');
    await cdp.until(`${editor}?.getValue()===${JSON.stringify(content)}`,'Unsaved Unicode draft restored into Monaco');
    assert.equal(await cdp.evaluate(`!!document.querySelector('.auth-modal')`),false,'No connection on draft restore');
    await writeFile(path.join(directory,'restart-report.json'),JSON.stringify({status:'passed',checks:['full-process-exit','same-origin','recovery-dialog','unsaved-unicode-draft','no-automatic-reconnect']},null,2));
    if(await cdp.evaluate(`[...document.querySelectorAll('button')].some(b=>b.textContent.trim()==='Start working')`))await cdp.textClick('button','Start working');
    await cdp.until(`!document.querySelector('.modal-backdrop')`,'Restored editor ready for work');
    const shot=await cdp.call('Page.captureScreenshot',{format:'png'});await writeFile(path.join(directory,'restored.png'),Buffer.from(shot.data,'base64'));
    console.log('PASS Full SWT process restart preserves origin and recovers unsaved Unicode draft without reconnect');
  }
} finally {cdp.close();}
