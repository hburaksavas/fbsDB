import assert from 'node:assert/strict';
import {writeFile,readFile} from 'node:fs/promises';
import path from 'node:path';
import {connectNativePage} from './nativeCdp.mjs';

const [endpoint,directory]=process.argv.slice(2);
const target=path.join(directory,'native-export.csv');
const cdp=await connectNativePage(endpoint,45000,()=>true,'http://127.0.0.1:');
try {
  await cdp.until(`window.fbsdbJavaHost&&document.querySelector('.monaco-editor')`,'Packaged export workbench',45000);
  await cdp.evaluate(`window.__exportPicker=[];window.fbsdbJavaHost.addEventListener('message',event=>window.__exportPicker.push(event.data));`);
  const command={type:'command',id:'native-export',tabId:'picker-fixture',command:'result.export',payload:{format:'csv',fileName:'native-export.csv',columns:[{name:'Text',type:'VARCHAR2'},{name:'Exact',type:'NUMBER'}],rows:[['İstanbul, "quoted" 😀','9007199254740993']],hasMore:false}};
  await cdp.evaluate(`window.fbsdbJavaHost.postMessage(${JSON.stringify(JSON.stringify(command))});true`);
  console.log('PICKER_WAITING: '+target);
  await cdp.until(`window.__exportPicker.some(r=>r.type==='result.exportComplete')`,'Complete native save dialog to finish export fixture',180000);
  const replies=await cdp.evaluate(`window.__exportPicker.filter(r=>r.requestId==='native-export')`);
  assert.equal(replies.at(-1).success,true,JSON.stringify(replies));
  assert.deepEqual(replies.map(r=>r.type),['result.exportProgress','result.exportComplete']);
  assert.equal(await readFile(target,'utf8'),'\uFEFF"Text","Exact"\r\n"İstanbul, ""quoted"" 😀","9007199254740993"\r\n');
  await writeFile(path.join(directory,'report.json'),JSON.stringify({status:'passed',checks:['real-swt-save-picker','streamed-progress-before-completion','offline-loaded-rows','unicode-bom-quoting-precision'],replies},null,2));
  console.log('PASS Native SWT export picker, streamed progress and Unicode CSV fixture');
} finally {cdp.close();}
