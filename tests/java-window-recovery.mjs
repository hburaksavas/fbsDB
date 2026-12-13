import assert from 'node:assert/strict';
import {readFile,writeFile} from 'node:fs/promises';
import path from 'node:path';
import {connectNativePage} from './nativeCdp.mjs';

const [endpoint,directory,phase]=process.argv.slice(2);
const open=id=>connectNativePage(endpoint,45000,url=>new URL(url).searchParams.get('window')===id,'http://127.0.0.1:');
const main=await open('main'),secondary=await open('second');
const editor=`window.monaco?.editor.getEditors().find(e=>document.contains(e.getDomNode()))`;
const drafts=['-- İstanbul\nSELECT 2701 FROM dual','-- İkinci pencere 🗂️\nSELECT 2702 FROM dual'];
const seed=path.join(directory,'restart-seed.json');
const dialog='.draft-recovery';
const mainKey='fbsdb.sqlDrafts';
const ready=page=>page.until(`${editor} && window.fbsdbJavaHost?.draftGroup`,'Desktop ready',45000);
const persisted=(page,key,sql)=>page.until(`JSON.parse(localStorage.getItem(${JSON.stringify(key)})||'{}').files?.some(f=>f.dirty&&f.content===${JSON.stringify(sql)})`,'Persisted draft');
async function restore(expected,confirm=true){
  await main.until(`document.querySelector('${dialog}')`,'Recovery offered',45000);
  assert.equal(await main.evaluate("document.querySelectorAll('.draft-recovery nav button').length"),expected.length);
  assert.equal(await main.evaluate("!!document.querySelector('.auth-modal')"),false);
  for(const [index,sql] of expected.entries()){
    await main.click(`.draft-recovery nav label:nth-child(${index+1}) button`);
    assert.equal(await main.evaluate("document.querySelector('.draft-recovery pre').textContent"),sql);
  }
  if(!confirm)return;
  if(await main.evaluate("document.querySelector('.draft-reconnect input').checked"))await main.click('.draft-reconnect input');
  await main.textClick('.draft-recovery button','Restore selected drafts');
  await main.until(`${editor}?.getValue()===${JSON.stringify(expected[0])}`,'Active draft restored');
  assert.equal(await main.evaluate("document.querySelectorAll('.file-tab').length"),expected.length);
  assert.equal(await main.evaluate("!!document.querySelector('.auth-modal')"),false);
}
try{
  await ready(main);await ready(secondary);
  const origin=await main.evaluate('location.origin');
  const group=await main.evaluate('window.fbsdbJavaHost.draftGroup');
  assert.equal(await secondary.evaluate('window.fbsdbJavaHost.draftGroup'),group);
  const key=mainKey+'.'+group+'.second';
  if(phase==='seed'){
    await main.textClick('button','Start working');
    for(const [i,page] of [main,secondary].entries()){
      await page.evaluate(`${editor}.setValue(${JSON.stringify(drafts[i])})`);
      await persisted(page,i?key:mainKey,drafts[i]);
    }
    await main.call('Page.reload',{ignoreCache:true});
    await restore([drafts[0]]);
    await persisted(main,key,drafts[1]);
    assert.equal(await secondary.evaluate(`${editor}.getValue()`),drafts[1]);
    await main.until(`JSON.parse(localStorage.getItem('fbsdb.sqlDrafts')).files.some(f=>f.id.startsWith('recovered-')&&f.dirty)`,'Restored tab persisted');
    await writeFile(seed,JSON.stringify({origin,group,key}));
    console.log('PASS main reload leaves live secondary draft intact');
  }else if(phase==='pending'){
    await restore(drafts,false);
    await secondary.until(`localStorage.getItem(${JSON.stringify(key)})!==null`,'New blank secondary snapshot saved');
    console.log('PASS both drafts offered before a second forced exit without confirmation');
  }else{
    const old=JSON.parse(await readFile(seed,'utf8'));
    assert.equal(origin,old.origin);
    assert.notEqual(group,old.group);
    assert.equal(await secondary.evaluate("!!document.querySelector('.draft-recovery')"),false);
    await restore(drafts);
    const ids=await main.evaluate("[...document.querySelectorAll('.file-tab')].map(t=>t.dataset.editorTab)");
    assert.equal(new Set(ids).size,2);
    for(const [i,id] of ids.entries()){
      await main.click(`[data-editor-tab="${id}"] [role="tab"]`);
      await main.until(`${editor}?.getValue()===${JSON.stringify(drafts[i])}`,'Restored editor '+i);
    }
    assert.equal(await main.evaluate(`localStorage.getItem(${JSON.stringify(old.key)})`),null);
    await main.until("JSON.parse(localStorage.getItem('fbsdb.sqlDrafts')).files.every(f=>f.id.startsWith('recovered-'))",'Recovered IDs persisted');
    await writeFile(path.join(directory,'restart-report.json'),JSON.stringify({status:'passed',checks:['live reload isolation','forced Java process exit','second exit before confirmation','same origin','two Unicode drafts','no duplicates','no reconnect','old key removed']},null,2));
    console.log('PASS both persisted drafts restored after forced process exit');
  }
}finally{main.close();secondary.close();}
