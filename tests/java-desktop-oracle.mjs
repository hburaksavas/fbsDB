import assert from 'node:assert/strict';
import { mkdir, writeFile, readFile, readdir } from 'node:fs/promises';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { gunzipSync } from 'node:zlib';
import { connectNativePage } from './nativeCdp.mjs';

const [endpoint, directory] = process.argv.slice(2);
assert.ok(process.env.FBSDB_TEST_USER && process.env.FBSDB_TEST_PASSWORD,'Dedicated test credentials required');
const transferMode=process.argv[4]==='True';
let cdp = await connectNativePage(endpoint,45000,url=>!transferMode||new URL(url).searchParams.get('window')==='main','http://127.0.0.1:');
const editor = `window.monaco?.editor.getEditors().find(e=>document.contains(e.getDomNode()))`;
const checks=[];
const expectedWorkspaceErrors=new Set();
let status='failed',liveQueryTab;
async function check(name,fn) {
  await fn();
  assert.deepEqual(await cdp.evaluate('window.__javaQa.errors'),[],'No renderer errors');
  const workspaceErrors=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='workspace.error')`);
  assert.deepEqual(workspaceErrors.filter(r=>!expectedWorkspaceErrors.has(r.requestId)).map(r=>r.message),[],'No unexpected workspace failures');
  checks.push(name); console.log('PASS '+name);
}
async function fill(selector,value) {
  await cdp.click(selector);
  const target=await cdp.call('Runtime.evaluate',{expression:`document.querySelector(${JSON.stringify(selector)})`});
  await cdp.call('Runtime.callFunctionOn',{objectId:target.result.objectId,
    functionDeclaration:`function(value){if(this.readOnly)return;Object.getOwnPropertyDescriptor(this.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype,'value').set.call(this,value);this.dispatchEvent(new Event('input',{bubbles:true}));}`,
    arguments:[{value}]});
  await cdp.frame();
}
async function connect() {
  if (!await cdp.evaluate(`!!document.querySelector('.auth-modal')`)) {
    await cdp.key('o',2);
    await cdp.until(`document.querySelector('.connection-modal')`,'Connection picker');
    await cdp.until(`[...document.querySelectorAll('.connection-modal button')].some(b=>b.textContent.trim()==='Connect'&&!b.disabled)`,'Connection profile loaded');
    await cdp.textClick('.connection-modal button','Connect');
  }
  await cdp.until(`document.querySelector('.auth-modal')`,'Oracle authentication');
  await fill('.auth-modal input[autocomplete="username"]',process.env.FBSDB_TEST_USER);
  await fill('.auth-modal input[type="password"]',process.env.FBSDB_TEST_PASSWORD);
  await cdp.until(`[...document.querySelectorAll('.auth-modal button')].some(b=>b.textContent.trim()==='Connect'&&!b.disabled)`,'Credentials accepted by form');
  const before=await count('connection.connected');
  await cdp.textClick('.auth-modal button','Connect');
  await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='connection.connected').length>${before}`,'Real Oracle connection');
  await cdp.until(`!document.querySelector('.auth-modal')`,'Authentication closed');
}
async function count(type) { return cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type===${JSON.stringify(type)}).length`); }
function recycledBytes(original,relative='') {
  const probe=spawnSync('powershell',['-NoProfile','-Command',`
    $ErrorActionPreference='Stop'
    $original=$env:FBSDB_QA_TRASH_ORIGINAL
    $leaf=[IO.Path]::GetFileName($original)
    $parent=[IO.Path]::GetDirectoryName($original)
    $shell=New-Object -ComObject Shell.Application
    $trash=$shell.NameSpace(10)
    $matches=@($trash.Items() | Where-Object { $_.ExtendedProperty('System.Recycle.DeletedFrom') -eq $parent -and ($_.Name -eq $leaf -or $_.Name -eq [IO.Path]::GetFileNameWithoutExtension($leaf)) })
    if($matches.Count -ne 1){throw 'Expected exactly one isolated fixture in Recycle Bin.'}
    $target=$matches[0].Path
    if($env:FBSDB_QA_TRASH_RELATIVE){$target=Join-Path $target $env:FBSDB_QA_TRASH_RELATIVE}
    [Convert]::ToBase64String([IO.File]::ReadAllBytes($target))
  `],{encoding:'utf8',timeout:20000,windowsHide:true,env:{...process.env,FBSDB_QA_TRASH_ORIGINAL:original,FBSDB_QA_TRASH_RELATIVE:relative}});
  assert.equal(probe.status,0,'Recycle Bin probe: '+probe.stderr);
  return Buffer.from(probe.stdout.trim(),'base64');
}
async function query(sql) {
  const before=await count('sql.result');
  await cdp.evaluate(`(()=>{const e=${editor};e.setValue(${JSON.stringify(sql)});e.setPosition({lineNumber:1,column:1});e.focus()})()`);
  await cdp.key('Enter',2);
  // A queued metadata read can take 12 seconds before the 60-second statement starts.
  await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.result').length>${before}`,'Query result',80000);
  return cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='sql.result').at(-1)`);
}
async function transaction(action) {
  const before=await count('transaction.state');
  await cdp.click(`[aria-label="${action}"]`);
  await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='transaction.state').length>${before}`,'Transaction '+action);
  assert.equal((await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='transaction.state').at(-1)`)).pending,false);
}
async function setSql(sql) {
  await cdp.evaluate(`(()=>{const e=${editor};e.setValue(${JSON.stringify(sql)});e.setPosition({lineNumber:1,column:1});e.focus()})()`);
  await cdp.frame();
}
async function selectValue(selector,value) {
  await cdp.evaluate(`(()=>{const e=document.querySelector(${JSON.stringify(selector)});e.value=${JSON.stringify(value)};e.dispatchEvent(new Event('change',{bubbles:true}));})()`);
  await cdp.frame();
}
const activeId=`document.querySelector('.file-tab.active')?.dataset.editorTab`;
async function activate(id) { await cdp.click(`[data-editor-tab="${id}"] [role="tab"]`); }
async function observeReplies() {
  // Only metadata identities are recorded; connection/SQL payloads can contain secrets.
  await cdp.evaluate(`(()=>{window.__javaQa.metadataCommands=[];const host=window.fbsdbJavaHost,post=host.postMessage.bind(host);host.postMessage=body=>{const r=JSON.parse(body);if(r.command?.startsWith('schema.')||r.command?.startsWith('completion.'))window.__javaQa.metadataCommands.push({command:r.command,id:r.id,tabId:r.tabId,owner:r.payload?.owner,name:r.payload?.name,requestId:r.payload?.requestId,sentAt:Date.now()});return post(body)}})()`);
  await cdp.evaluate(`window.fbsdbJavaHost.addEventListener('message',e=>{const r=e.data;if(r.profiles)window.__javaQa.profiles=r.profiles.map(p=>({id:p.id,name:p.name,env:p.env,hasSavedCredentials:p.hasSavedCredentials}));window.__javaQa.replies.push({receivedAt:Date.now(),error:r.error,type:r.type,tabId:r.tabId,pending:r.pending,transactionPending:r.transactionPending,rows:r.rows,hasMore:r.hasMore,offset:r.offset,complete:r.complete,unconfirmed:r.unconfirmed,connected:r.connected,requestId:r.requestId,message:r.message,profileId:r.profileId,output:r.output,outParameters:r.outParameters,outcomes:r.outcomes,operation:r.operation,success:r.success,compilationErrors:r.compilation?.errors,completed:r.completed,failed:r.failed,columnCount:r.item?.columns?.length,report:r.report});})`);
}
async function commandWindowActions() {
  await check('Command window runs editor text, stops a long statement, saves its spool and compiles Java',async()=>{
    const previous=await cdp.evaluate(activeId),input='#command-input',log=`(document.querySelector('.command-window-lines')?.innerText||'')`,ready=`document.querySelector('${input}')&&!document.querySelector('${input}').readOnly`;
    const shown=(text,label,timeout=30000)=>cdp.until(`${log}.includes(${JSON.stringify(text)})`,label,timeout).catch(async error=>{throw new Error(error.message+' | '+await cdp.evaluate(`${log}.slice(-1200)`))});
    const type=async(text,expected,label)=>{await cdp.until(ready,'Ready for '+label,30000);await fill(input,text);await cdp.key('Enter');if(expected)await shown(expected,label)};
    const button=text=>cdp.textClick('.command-window-bar button',text);
    await cdp.paletteCommand('New command window: SQL and SQL*Plus commands line by line');
    await cdp.until(`document.querySelector('.auth-modal')||${ready}&&document.querySelector('.command-window-bar span').textContent.startsWith('Type HELP')`,'Command window opened',40000);
    if(await cdp.evaluate(`!!document.querySelector('.auth-modal')`))await connect();
    await cdp.until(`${ready}&&document.querySelector('.command-window-bar span').textContent.startsWith('Type HELP')`,'Command window connected',40000);
    const commandTab=await cdp.evaluate(activeId);
    await setSql("PROMPT editor başladı\nVARIABLE total NUMBER\nBEGIN\n  :total := 40 + 2;\nEND;\n/\nPRINT total\nSELECT 'editörden' AS source\nFROM dual;\n");
    await button('Run editor text');
    await shown('1 row selected.','Editor text ran');await shown('42','Editor text variables');await cdp.until(ready,'Editor text finished');
    // Stop ends the running statement and the rest of the input; the session stays usable.
    await setSql("PROMPT waiting\nBEGIN DBMS_SESSION.SLEEP(50); END;\n/\nPROMPT must not appear\n");
    await button('Run editor text');await shown('waiting','Long statement started');
    await new Promise(resolve=>setTimeout(resolve,2000));
    assert.equal(await cdp.evaluate(`Boolean(${ready})`),false,'The statement is still running');
    const stopped=Date.now();await button('Stop');await cdp.until(ready,'Stop releases the window',20000);
    console.log('Stop took '+(Date.now()-stopped)+' ms');
    assert.equal(await cdp.evaluate(`${log}.includes('must not appear')`),false,'Stop skips the remaining input');
    await type("SELECT 'still ' || 'alive' AS s FROM dual;",'still alive','Session after Stop');
    // The native save dialog receives the spool; cancelling writes nothing.
    const pick=(name,action,suggestion)=>{const result=spawnSync('java',['-cp','build/libs/fbsdb.jar;build/classes/java/test','fbsdb.PackagedSavePicker',process.argv[5],directory,name,action,'Save Oracle source',suggestion],{timeout:20000,encoding:'utf8'});assert.equal(result.status,0,result.stderr)};
    await type("SPOOL rapor.lst\nSELECT 'şığ' || 'ü' AS t FROM dual;\nSPOOL OFF");pick('rapor.lst','cancel','rapor.lst');
    await shown('The spool file was not saved.','Cancelled spool');await assert.rejects(readFile(path.join(directory,'rapor.lst')),{code:'ENOENT'});
    await type("SPOOL rapor.lst\nSELECT 'şığ' || 'ü' AS t FROM dual;\nSPOOL OFF");pick('rapor.lst','save','rapor.lst');
    await shown('Saved ','Saved spool');
    const spooled=await readFile(path.join(directory,'rapor.lst'),'utf8');assert.ok(spooled.includes('şığü')&&spooled.includes('1 row selected.'),spooled);
    // Java keeps its semicolons, quotes and comments up to the slash line.
    await type(`CREATE OR REPLACE AND COMPILE JAVA SOURCE NAMED "FbsjHello" AS\npublic class FbsjHello {\n  // it's one comment; still Java\n  public static String hello(String n) { String s = "Merhaba; "; return s + n; }\n}\n/\nCREATE OR REPLACE FUNCTION FBSJ_HELLO(n VARCHAR2) RETURN VARCHAR2 AS LANGUAGE JAVA NAME 'FbsjHello.hello(java.lang.String) return java.lang.String';\n/`);
    for(let step=0;step<4&&!await cdp.evaluate(`Boolean(${ready})`);step++){
      await cdp.until(`${ready}||document.querySelector('.command-window-question')||document.querySelector('.source-compile-dialog input[type="checkbox"]')`,'Java approval or end',60000);
      if(await cdp.evaluate(`!!document.querySelector('.command-window-question')`))await cdp.textClick('.command-window-question button','Run DDL');
      else if(await cdp.evaluate(`!!document.querySelector('.source-compile-dialog')`)){await cdp.click('.source-compile-dialog input[type="checkbox"]');await cdp.textClick('.source-compile-dialog button','Compile reviewed source');await cdp.until(`!document.querySelector('.source-compile-dialog')`,'Review closed',60000)}
      await new Promise(resolve=>setTimeout(resolve,500));
    }
    await type("SELECT FBSJ_HELLO('Oracle') AS h FROM dual;",'Merhaba; Oracle','Stored Java runs');
    await writeFile(path.join(directory,'command-window-actions.png'),Buffer.from((await cdp.call('Page.captureScreenshot')).data,'base64'));
    await activate(previous);
    assert.ok(commandTab);
  });
}
try {
  await cdp.until(`document.readyState==='complete' && document.querySelector('#root')?.children.length>0`,'Initial workbench navigation',45000);
  await cdp.call('Page.addScriptToEvaluateOnNewDocument',{source:`window.__javaQa={errors:[],replies:[]};addEventListener('error',e=>window.__javaQa.errors.push(e.message));addEventListener('unhandledrejection',e=>window.__javaQa.errors.push(String(e.reason)));`});
  await cdp.call('Page.reload',{ignoreCache:true});
  await cdp.until(`${editor} && window.fbsdbJavaHost`,'Packaged SWT Monaco',45000);
  await observeReplies();
  if(await cdp.evaluate(`!![...document.querySelectorAll('button')].find(b=>b.textContent.trim()==='Start working')`)) await cdp.textClick('button','Start working');
  await check('SWT packaged workbench startup',async()=>assert.ok(await cdp.evaluate(`!!document.querySelector('.monaco-editor')`)));
  await check('Oracle connection through authentication UI',connect);
  if(process.argv[8]==='True')await commandWindowActions();
  else if(process.argv[7]==='True'){
    const tabId=await cdp.evaluate(activeId);
    async function send(command,payload={}) {
      const id='qa-'+crypto.randomUUID();
      const body=JSON.stringify({type:'command',command,tabId,id,payload});
      await cdp.evaluate(`window.fbsdbJavaHost.postMessage(${JSON.stringify(body)}).then(()=>true)`);
      const reply=await cdp.evaluate(`window.__javaQa.replies.findLast(r=>r.requestId===${JSON.stringify(id)})`);
      assert.notEqual(reply?.type,'host.error',reply?.message);
      return reply;
    }
    await check('Desktop locale, palette and scale',async()=>{
      assert.equal((await send('system.locale')).type,'system.locale');
      for(const theme of ['light','default'])assert.equal((await send('ui.setTheme',{theme})).error,undefined);
      for(const factor of [1.25,1]){
        await send('ui.setZoom',{factor});
        assert.equal(await cdp.evaluate('Number(document.documentElement.style.zoom)'),factor);
      }
      for(const state of ['indeterminate','error','none'])await send('ui.setTaskbarProgress',{state});
    });
    await check('Executed Oracle cursor plan in Explain',async()=>{
      await query('SELECT /*+ gather_plan_statistics */ n FROM FBSJ_UI');
      await cdp.paletteCommand('Show executed cursor plan / statistics');
      await cdp.until("document.body.innerText.includes('Plan hash value')",'Rendered cursor plan',30000);
    });
    await check('Packaged bridge reads keys and constraints and returns matching SQL drafts',async()=>{
      // Read draft replies before the renderer opens a new tab or requests credentials.
      async function request(command,payload){
        const body=JSON.stringify({type:'command',id:crypto.randomUUID(),command,tabId,payload});
        const reply=await cdp.evaluate(`(async()=>{
          const url=performance.getEntriesByType('resource').findLast(e=>e.name.includes('/bridge/')).name;
          const response=await fetch(url,{method:'POST',headers:{'Content-Type':'application/json'},body:${JSON.stringify(body)}});
          return (await response.json()).at(-1);
        })()`);
        assert.equal(reply.tabId,tabId);
        assert.notEqual(reply.type,'host.error',reply.message);
        return reply;
      }
      const schema=process.env.FBSDB_TEST_USER,table='FBSJ_PARENT',target={schema,table};
      const grid=await request('sql.execute',{sql:'SELECT id,note FROM FBSJ_PARENT'});
      assert.equal(grid.rows[0][1],'fixture');
      const column=grid.columns[0];
      assert.equal((await request('result.columnDefinition',{column})).definition.name,'ID');
      assert.equal((await request('result.primaryKey',target)).columns[0].name,'ID');
      assert.equal((await request('result.constraintInfo',{owner:schema,name:'FBSJ_FK'})).columns[0],'PID');
      assert.equal((await request('result.relations',target)).children[0].constraint,'FBSJ_FK');
      const child=(await request('result.children',{column,rowValues:{ID:'7'}})).links[0];
      assert.match(child.sql,/FBSJ_CHILD/);
      const related=await request('result.related',{column:{sourceSchema:schema,sourceTable:'FBSJ_CHILD',sourceColumn:'PID'},value:'7'});
      assert.equal(related.sql,(await request('result.lookupSql',{...target,values:{ID:'7'}})).sql);
      const draft=await request('result.updateDraft',{columns:grid.columns,rows:[['7','edited']]});
      assert.match(draft.sql,/SET "NOTE" = 'edited'/);
      assert.equal((await request('sql.execute',{sql:'SELECT note FROM FBSJ_PARENT'})).rows[0][0],'fixture');
    });
    await check('Profile a stored procedure from the command palette',async()=>{
      const compiled=await send('debug.compile',{objects:[{name:'FBSJ_TEST_P',type:'PROCEDURE'}]});
      assert.equal(compiled.success,true,compiled.message);
      await setSql('BEGIN FBSJ_TEST_P(42); END;');
      await cdp.paletteCommand('Profile: Profile statement at the caret (line times with DBMS_PROFILER)');
      await cdp.until(`document.querySelector('[aria-label="Create profiler tables"] .button-primary')`,'Profiler setup');
      await cdp.click('[aria-label="Create profiler tables"] .button-primary');
      await cdp.until("document.querySelector('.profile-panel')?.innerText.includes('FBSJ_TEST_P')",'Rendered profiler report',30000);
      await cdp.paletteCommand('Profile: Close profile results');
    });
    await check('Interactive PL/SQL pause and continue through the debugger panel',async()=>{
      await setSql('BEGIN FBSJ_TEST_P(42); END;');
      await cdp.paletteCommand('Debug: Debug statement at the caret (pauses at breakpoints)');
      await cdp.until(`document.querySelector('.debug-panel [aria-label="Continue (F8)"]:enabled')`,'Debug pause',30000);
      await cdp.click('.debug-panel [aria-label="Continue (F8)"]');
      await cdp.until("!document.querySelector('.debug-panel')&&window.__javaQa.replies.some(r=>r.type==='debug.ended')",'Debugger ended',30000);
      await activate(tabId);
      assert.equal((await query('SELECT 42 FROM dual')).rows[0][0],'42');
    });
  }else if(process.argv[6]==='True'){
    const pick=(name,action,format)=>{
      const result=spawnSync('java',['-cp','build/libs/fbsdb.jar;build/classes/java/test','fbsdb.PackagedSavePicker',
        process.argv[5],directory,name,action,'Export result','Query 1-results.'+format],{timeout:20000,encoding:'utf8'});
      assert.equal(result.status,0,result.stderr);
    };
    async function exportLoaded(format,action,name){
      const previous=await count('result.exportComplete');
      if(!await cdp.evaluate("!!document.querySelector('.result-export-quick')"))
        await cdp.click('.results-toolbar [aria-label="Export results"]');
      await cdp.until("document.querySelector('.result-export-quick')",'Quick export menu');
      await cdp.textClick('.result-export-quick button',format.toUpperCase());
      pick(name,action,format);
      await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='result.exportComplete').length>${previous}`,'Native export finished');
      const reply=await cdp.evaluate("window.__javaQa.replies.filter(r=>r.type==='result.exportComplete').at(-1)");
      assert.equal(reply.success,action==='save',reply.message);
      assert.equal(reply.tabId,await cdp.evaluate(activeId));
      await cdp.key('Escape');
    }
    await check('Grid export cancel preserves existing bytes and loaded CSV exports leave paging available',async()=>{
      if(!await cdp.evaluate(`!!document.querySelector('select[aria-label="Rows per result page"]')`))await cdp.click('[aria-label="More editor actions"]');
      await selectValue('select[aria-label="Rows per result page"]','100');
      await cdp.key('Escape');
      assert.equal((await query('INSERT INTO FBSJ_UI VALUES (808)')).transactionPending,true);
      const page=await query('SELECT level AS PAGE_MARKER FROM dual CONNECT BY level <= 105');
      assert.equal(page.rows.length,100);assert.equal(page.hasMore,true);
      const existing=path.join(directory,'preserve.csv');
      await writeFile(existing,'preserve me');
      await exportLoaded('csv','cancel','preserve.csv');
      assert.equal(await readFile(existing,'utf8'),'preserve me');
      for(const format of ['csv','csv.gz']){
        const name='Yüklü.'+format;
        await exportLoaded(format,'save',name);
        const bytes=await readFile(path.join(directory,name));
        const lines=(format==='csv'?bytes:gunzipSync(bytes)).toString('utf8').trim().split(/\r?\n/).map(line=>line.replaceAll('"',''));
        assert.deepEqual(lines,['PAGE_MARKER',...page.rows.map(row=>row[0])]);
      }
      await cdp.click('[aria-label="Next result page"]');
      await cdp.until("window.__javaQa.replies.some(r=>r.type==='sql.page'&&r.offset===100&&r.rows.length===5)",'Remaining rows available');
    });
    await check('Grid XLSX preserves Unicode and precision and export does not commit Oracle work',async()=>{
      await query(`SELECT 'İstanbul, "quoted" 😀' AS "Text", 9007199254740993 AS "Exact" FROM dual`);
      await exportLoaded('xlsx','save','Sonuç.xlsx');
      pick('Sonuç.xlsx','verify-xlsx','xlsx');
      const pending=await query('SELECT COUNT(*) FROM FBSJ_UI WHERE n=808');
      assert.equal(pending.rows[0][0],'1');
      assert.equal(pending.transactionPending,true);
      await transaction('Rollback');
      assert.equal((await query('SELECT COUNT(*) FROM FBSJ_UI WHERE n=808')).rows[0][0],'0');
    });
  } else if(transferMode){
    const main=cdp;
    const second=await connectNativePage(endpoint,45000,url=>new URL(url).searchParams.get('window')==='second','http://127.0.0.1:');
    try {
      await second.until(`${editor} && window.fbsdbJavaHost?.receiveTransfer`,'Destination ready',45000);
      await second.evaluate('window.__javaQa={errors:[],replies:[]};true');
      cdp=second;await observeReplies();cdp=main;
      const id=await main.evaluate(activeId);
      const sql="SELECT SYS_CONTEXT('USERENV','SID'), COUNT(*), 'MOVE_704' AS marker FROM FBSJ_UI WHERE n=704";
      const move=async(target,page)=>{
        const before=await count('window.moved'),failed=await count('window.moveFailed');
        await cdp.paletteCommand('Window: Move to '+target+' (keeps its session and results)');
        await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='window.moved').length>${before}||window.__javaQa.replies.filter(r=>r.type==='window.moveFailed').length>${failed}`,'Transfer acknowledgement');
        assert.equal(await count('window.moved'),before+1);
        await page.until(`${activeId}===${JSON.stringify(id)} && ${editor}?.getValue()===${JSON.stringify(sql)}`,'Destination editor');
        await page.until(`document.querySelector('.result-presentation-layout')?.textContent.includes('MOVE_704')`,'Transferred result rendered before re-execution');
        await cdp.until(`![...document.querySelectorAll('.file-tab')].some(t=>t.dataset.editorTab===${JSON.stringify(id)})`,'Source detached');
        cdp=page;
      };
      await check('Pending Oracle transaction follows the tab to Window 2 and back',async()=>{
        assert.equal((await query('INSERT INTO FBSJ_UI VALUES (704)')).transactionPending,true);
        const initial=await query(sql);
        assert.equal(initial.rows[0][1],'1');
        await second.evaluate('window.originalReceiver=window.fbsdbJavaHost.receiveTransfer;window.fbsdbJavaHost.receiveTransfer=()=>false;true');
        await main.paletteCommand('Window: Move to Window 2 (keeps its session and results)');
        await main.until(`window.__javaQa.replies.some(r=>r.type==='window.moveFailed'&&r.message.includes('could not accept'))`,'Pending call transfer refused');
        await second.evaluate('window.fbsdbJavaHost.receiveTransfer=window.originalReceiver;true');
        assert.deepEqual((await query(sql)).rows,initial.rows,'Source retains transaction after rejection');
        await move('Window 2',second);
        const stale={type:'command',id:'late-rollback',tabId:id,command:'transaction.rollback',payload:{}};
        await main.evaluate(`window.fbsdbJavaHost.postMessage(${JSON.stringify(JSON.stringify(stale))});true`);
        await main.until(`window.__javaQa.replies.some(r=>r.requestId==='late-rollback'&&r.type==='host.error'&&r.message.includes('moved to another window'))`,'Late Rollback refused');
        const after=await query(sql);
        assert.deepEqual(after.rows,initial.rows);
        assert.equal(after.transactionPending,true);
        await move('Main Window',main);
        assert.deepEqual((await query(sql)).rows,initial.rows);
        await transaction('Rollback');
        assert.deepEqual((await query(sql)).rows,[[initial.rows[0][0],'0','MOVE_704']]);
      });
      await check('New native window returns pending Oracle work on close',async()=>{
        assert.equal((await query('INSERT INTO FBSJ_UI VALUES (704)')).transactionPending,true);
        const initial=await query(sql);
        const before=await count('window.moved'),failed=await count('window.moveFailed');
        await main.paletteCommand('Window: Move to New Window (keeps its session and results)');
        await main.until(`window.__javaQa.replies.filter(r=>r.type==='window.moved').length>${before}||window.__javaQa.replies.filter(r=>r.type==='window.moveFailed').length>${failed}`,'New window acknowledgement',45000);
        assert.equal(await count('window.moved'),before+1);
        const child=await connectNativePage(endpoint,45000,url=>new URL(url).searchParams.get('window')==='window-3','http://127.0.0.1:');
        try {
          await child.until(`${activeId}===${JSON.stringify(id)} && document.querySelector('.result-presentation-layout')?.textContent.includes('MOVE_704')`,'Result in new window');
          await child.evaluate('window.__javaQa={errors:[],replies:[]};true');
          cdp=child;await observeReplies();
          // The moved result can be painted a moment before the editor is mounted.
          await child.until(`!!(${editor})`,'Editor in new window',5000);
          const moved=await query(sql);
          assert.deepEqual(moved.rows,initial.rows);
          assert.equal(moved.transactionPending,true);
          cdp=main;
          const close=spawnSync('java',['-cp','build/libs/fbsdb.jar;build/classes/java/test','fbsdb.CloseTestWindow',process.argv[5],'3'],{timeout:20000,encoding:'utf8'});
          assert.equal(close.status,0,close.stderr);
          await main.until(`${activeId}===${JSON.stringify(id)} && ${editor}?.getValue()===${JSON.stringify(sql)}`,'Native close returns active SQL');
          const returned=await query(sql);
          assert.deepEqual(returned.rows,initial.rows);
          assert.equal(returned.transactionPending,true);
          await transaction('Rollback');
          assert.deepEqual((await query(sql)).rows,[[initial.rows[0][0],'0','MOVE_704']]);
        } finally {cdp=main;child.close();}
      });
    } finally {cdp=main;second.close();}
  } else {
  await check('Schema tree and real column metadata',async()=>{
    const sqlTab=await cdp.evaluate(activeId);
    await fill('input[placeholder^="Search objects"]','FBSJ_UI');
    await cdp.until(`document.querySelector('[data-object-key$=".TABLE.FBSJ_UI"]')`,'Real schema table');
    await cdp.evaluate(`document.querySelector('[data-object-key$=".TABLE.FBSJ_UI"]').dispatchEvent(new MouseEvent('dblclick',{bubbles:true}))`);
    // Object analysis can acquire the shared JDBC lock first (60-second host budget).
    // This acceptance wait includes that queue; it does not change production deadlines.
    await cdp.until(`window.__javaQa.replies.some(r=>['schema.table','schema.object'].includes(r.type)&&r.columnCount===1)`,'Real schema columns',80000);
    await activate(sqlTab);
    await fill('input[placeholder^="Search objects"]','');
  });
  await check('Repeated object metadata refresh replies belong to the requested session',async()=>{
    const sqlTab=await cdp.evaluate(activeId);
    await fill('input[placeholder^="Search objects"]','FBSJ_UI');
    await cdp.until(`document.querySelector('[data-object-key$=".TABLE.FBSJ_UI"]')`,'Refresh table available');
    for(let attempt=0;attempt<3;attempt++){
      const before=await count('schema.object');
      await cdp.evaluate(`document.querySelector('[data-object-key$=".TABLE.FBSJ_UI"]').dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:160,clientY:700}))`);
      await cdp.textClick('[role="menuitem"]','Refresh metadata');
      await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='schema.object').length>${before}`,'Refreshed Oracle columns '+attempt,80000);
      const reply=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='schema.object').at(-1)`);
      assert.equal(reply.tabId,sqlTab);assert.equal(reply.columnCount,1);
      const command=await cdp.evaluate(`window.__javaQa.metadataCommands.find(r=>r.id===${JSON.stringify(reply.requestId)})`);
      assert.equal(command?.command,'schema.objectDetails');assert.equal(command.tabId,sqlTab);
    }
    await fill('input[placeholder^="Search objects"]','');
  });
  await check('SELECT renders real Oracle rows',async()=>{
    const result=await query('SELECT 42 AS UI_MARKER FROM dual');assert.equal(result.rows[0][0],'42');
    await cdp.until(`document.querySelector('.result-presentation-layout')?.textContent.includes('42')`,'Rendered result cell');
  });
  await check('DML and Rollback through toolbar',async()=>{
    const notice=(...parts)=>cdp.until(`(()=>{const text=document.querySelector('.result-notice')?.textContent||'';return ${JSON.stringify(parts)}.every(part=>text.includes(part))})()`,'Notice: '+parts.join(', '));
    const badge=()=>cdp.evaluate(`[...document.querySelectorAll('.result-tabs button')].find(b=>b.textContent.trim().startsWith('Results')).querySelector('.result-tab-count')?.textContent??null`);
    const result=await query('INSERT INTO FBSJ_UI VALUES (11)');assert.equal(result.transactionPending,true);
    await notice('1 row inserted into FBSJ_UI','Not committed');assert.equal(await badge(),'1');
    await writeFile(path.join(directory,'dml-notice.png'),Buffer.from((await cdp.call('Page.captureScreenshot')).data,'base64'));
    await transaction('Rollback');await notice('1 row inserted into FBSJ_UI','Rolled back');
    assert.equal((await query('SELECT COUNT(*) FROM FBSJ_UI')).rows[0][0],'0');
    await query('UPDATE FBSJ_UI SET N=N WHERE 1=0');await notice('No rows updated in FBSJ_UI','WHERE');
    assert.equal(await cdp.evaluate(`document.querySelector('.result-notice').dataset.kind`),'warning');assert.equal(await badge(),'0');
    await writeFile(path.join(directory,'dml-no-rows.png'),Buffer.from((await cdp.call('Page.captureScreenshot')).data,'base64'));
    await cdp.textClick('.result-notice button','Roll back');await notice('No rows updated in FBSJ_UI','Rolled back');
    await cdp.until(`document.querySelector('[aria-label="Commit"]')?.disabled===true&&!document.querySelector('.result-notice button')`,'Empty transaction closed');
    await query('INSERT INTO FBSJ_UI VALUES (12)');await query('UPDATE FBSJ_UI SET N=N WHERE 1=0');await notice('No rows updated in FBSJ_UI','table lock');
    assert.equal(await cdp.evaluate(`!!document.querySelector('.result-notice button')`),false,'Earlier work is not offered for rollback');await transaction('Rollback');
    await query('BEGIN NULL; END;');await cdp.until(`document.querySelector('.sql-exec-summary')?.textContent.includes('done')`,'A block has no row count');assert.equal(await badge(),null);
  });
  await check('DML and Commit through toolbar',async()=>{
    await query('INSERT INTO FBSJ_UI VALUES (22)');await transaction('Commit');
    await cdp.until(`document.querySelector('.result-notice')?.textContent.includes('Committed')`,'Committed notice');
    assert.equal((await query('SELECT COUNT(*) FROM FBSJ_UI')).rows[0][0],'1');
  });
  await check('Bind form executes against Oracle',async()=>{
    const before=await count('sql.result');
    await setSql('SELECT :UI_N + 1 AS BIND_MARKER FROM dual');await cdp.key('Enter',2);
    await cdp.until(`document.querySelector('.bind-modal')`,'Bind form');
    await fill('.bind-modal .bind-input input','40');
    await selectValue('.bind-modal select','NUMBER');
    await cdp.textClick('.bind-modal button','Run statement');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.result').length>${before}`,'Bind result');
    assert.equal((await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='sql.result').at(-1)`)).rows[0][0],'41');
  });
  await check('Result paging through grid controls',async()=>{
    if(!await cdp.evaluate(`!!document.querySelector('select[aria-label="Rows per result page"]')`))await cdp.click('[aria-label="More editor actions"]');
    await selectValue('select[aria-label="Rows per result page"]','100');
    await cdp.key('Escape');
    const first=await query('SELECT level AS PAGE_MARKER FROM dual CONNECT BY level <= 205');
    assert.equal(first.rows.length,100);assert.equal(first.hasMore,true);
    for(const [offset,size] of [[100,100],[200,5]]) {
      const before=await count('sql.page');
      await cdp.click('[aria-label="Next result page"]');
      await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.page').length>${before}`,'Fetched page');
      const page=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='sql.page').at(-1)`);
      assert.equal(page.offset,offset);assert.equal(page.rows.length,size);
    }
  });
  const firstId=await cdp.evaluate(activeId);
  let secondId;
  await check('Independent tab transactions',async()=>{
    await query('INSERT INTO FBSJ_UI VALUES (33)');
    await cdp.click('.editor-tabs [aria-label="New SQL file"]');
    await cdp.until(`${activeId}!==${JSON.stringify(firstId)}`,'Second SQL tab');
    secondId=await cdp.evaluate(activeId);
    await connect();
    assert.equal((await query('SELECT COUNT(*) FROM FBSJ_UI WHERE n=33')).rows[0][0],'0');
    await activate(firstId);await transaction('Commit');
    await activate(secondId);
    assert.equal((await query('SELECT COUNT(*) FROM FBSJ_UI WHERE n=33')).rows[0][0],'1');
  });
  await check('Cancel blocked Oracle statement while another tab stays usable',async()=>{
    await activate(firstId);await query('UPDATE FBSJ_UI SET n=23 WHERE n=22');
    await activate(secondId);await setSql('UPDATE FBSJ_UI SET n=24 WHERE n=22');
    const before=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='sql.cancelled'&&r.complete).length`);
    await cdp.key('Enter',2);
    await cdp.until(`document.querySelector('[aria-label="Cancel current SQL statement"]')`,'Blocked statement running');
    await activate(firstId);
    assert.equal((await query('SELECT n FROM FBSJ_UI WHERE n=23')).rows[0][0],'23');
    await activate(secondId);await cdp.click('[aria-label="Cancel current SQL statement"]');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.cancelled'&&r.complete).length>${before}`,'Oracle cancellation complete');
    await activate(firstId);await transaction('Rollback');
    await activate(secondId);
    assert.equal((await query('SELECT n FROM FBSJ_UI WHERE n=22')).rows[0][0],'22');
  });
  await check('Reload closes old sessions and rolls back pending work',async()=>{
    await query('INSERT INTO FBSJ_UI VALUES (99)');
    await cdp.call('Page.reload',{ignoreCache:true});
    await cdp.until(`${editor} && window.fbsdbJavaHost && window.__javaQa`,'Reloaded workbench',45000);
    await observeReplies();
    await cdp.until(`[...document.querySelectorAll('button')].some(b=>b.textContent.trim()==='Discard recovery')`,'Recovery prompt after reload');
    await cdp.textClick('button','Discard recovery');
    if(await cdp.evaluate(`!![...document.querySelectorAll('button')].find(b=>b.textContent.trim()==='Start working')`))await cdp.textClick('button','Start working');
    await connect();
    assert.equal((await query('SELECT COUNT(*) FROM FBSJ_UI WHERE n=99')).rows[0][0],'0');
  });
  await check('Lost Oracle session displays uncertain Commit and permits reconnect',async()=>{
    await query('INSERT INTO FBSJ_UI VALUES (88)');
    const sid=(await query("SELECT SYS_CONTEXT('USERENV','SID') FROM dual")).rows[0][0];
    assert.match(sid,/^\d+$/);
    assert.match(process.env.FBSDB_TEST_USER,/^FBSJ_[A-F0-9]{16}$/);
    const killed=spawnSync('sqlplus',['-L','-s','/ as sysdba'],{encoding:'utf8',timeout:15000,input:`whenever sqlerror exit failure
set echo off feedback off
begin
 for s in (select sid, serial# from v$session where sid=${sid} and username='${process.env.FBSDB_TEST_USER}'
           and con_id=(select con_id from v$pdbs where name='FREEPDB1')) loop
  execute immediate 'alter system kill session '''||s.sid||','||s.serial#||''' immediate';
 end loop;
end;
/
exit
`});
    assert.equal(killed.status,0,'Kill only the isolated test session');
    const before=await count('transaction.state');
    await cdp.click('[aria-label="Commit"]');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='transaction.state').length>${before}`,'Failed Commit state');
    const result=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='transaction.state').at(-1)`);
    assert.equal(result.unconfirmed,true);assert.equal(result.connected,false);assert.equal(result.pending,false);
    await cdp.until(`document.querySelector('[aria-label="Commit not confirmed"]')`,'Uncertain Commit dialog');
    await cdp.textClick('[aria-label="Commit not confirmed"] button','Reconnect…');
    await cdp.until(`document.querySelector('.connection-modal')`,'Reconnect picker');
    await cdp.textClick('.connection-modal button','Reconnect');
    await connect();
    assert.equal((await query('SELECT COUNT(*) FROM FBSJ_UI WHERE n=88')).rows[0][0],'0');
  });
  await check('Save profile, encrypted credentials and connect through manager',async()=>{
    await cdp.click('[aria-label="Manage connections"]');
    await cdp.until(`document.querySelector('.connection-library')`,'Connection manager');
    await cdp.textClick('.connection-library button','New connection');
    await cdp.until(`document.querySelector('.profile-editor')`,'New profile editor');
    await fill('.profile-editor input[placeholder="Finance · Read only"]','UI saved profile');
    await fill('.profile-editor input[placeholder="db.example.com"]','localhost');
    await fill('.profile-editor input[placeholder="FREEPDB1"]','FREEPDB1');
    await fill('.profile-editor input[autocomplete="username"]',process.env.FBSDB_TEST_USER);
    await fill('.profile-editor input[autocomplete="new-password"]',process.env.FBSDB_TEST_PASSWORD);
    await cdp.evaluate(`(()=>{const label=[...document.querySelectorAll('.profile-editor label')].find(l=>l.firstChild.textContent==='Environment');const e=label.querySelector('select');e.value='TEST';e.dispatchEvent(new Event('change',{bubbles:true}))})()`);
    const before=await count('connection.connected');
    await cdp.textClick('.profile-editor button','Save & connect');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='connection.connected').length>${before}`,'Saved profile connects',30000);
    await cdp.until(`!document.querySelector('.connection-library')`,'Manager closes after connect');
    const saved=await cdp.evaluate(`window.__javaQa.profiles.find(p=>p.name==='UI saved profile')`);
    assert.equal(saved.env,'TEST');assert.equal(saved.hasSavedCredentials,true);
    assert.equal((await query('SELECT 84 FROM dual')).rows[0][0],'84');
    const settings=await readFile(process.env.FBSDB_JAVA_SETTINGS_PATH,'utf8');
    assert.equal(settings.includes(process.env.FBSDB_TEST_PASSWORD),false,'Settings never contain plaintext credentials');
  });
  await check('NLS settings save and apply only after reconnect',async()=>{
    await cdp.click('[aria-label="Settings"]');
    await cdp.until(`document.querySelector('.settings-workspace')`,'Settings workspace');
    await cdp.textClick('.settings-workspace button','Oracle session / NLS');
    await cdp.until(`document.querySelector('.nls-settings')`,'NLS settings');
    await selectValue('[aria-label="NLS_DATE_FORMAT source"]','override');
    await fill('input[aria-label="NLS_DATE_FORMAT"]','YYYY-MM-DD');
    await cdp.textClick('.nls-settings button','Save for new connections');
    await cdp.until(`window.__javaQa.replies.some(r=>r.type==='connection.nls.save'&&r.success)`,'NLS saved');
    await cdp.click('.settings-workspace [aria-label="Close"]');
    const before=await count('connection.connected');
    await cdp.key('o',2);await cdp.until(`document.querySelector('.connection-modal')`,'Reconnect picker');
    await cdp.textClick('.connection-modal button','Reconnect');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='connection.connected').length>${before}`,'DPAPI reconnect without password prompt',30000);
    assert.equal((await query("SELECT TO_CHAR(DATE '2026-12-02') FROM dual")).rows[0][0],'2026-12-02');
  });
  await check('Workspace file open/save and external-change conflict through UI',async()=>{
    liveQueryTab=await cdp.evaluate(activeId);
    const file=path.join(directory,'files','çalışma.sql');
    await cdp.until(`document.querySelector('.workspace-tree-row[aria-label="çalışma.sql"]')`,'Workspace source file');
    await cdp.click('.workspace-tree-row[aria-label="çalışma.sql"]');
    await cdp.until(`${editor}?.getValue()===${JSON.stringify("SELECT 'initial file' FROM dual")}`,'Disk text in Monaco');
    await setSql("SELECT 'saved file' FROM dual");
    let before=await count('file.saved');await cdp.key('s',2);
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='file.saved').length>${before}`,'Native disk save');
    assert.equal(await readFile(file,'utf8'),"SELECT 'saved file' FROM dual");
    await setSql("SELECT 'editor draft' FROM dual");
    await writeFile(file,"SELECT 'external change' FROM dual");
    const conflicts=await count('file.conflict');await cdp.key('s',2);
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='file.conflict').length>${conflicts}`,'Disk conflict reply');
    assert.equal(await readFile(file,'utf8'),"SELECT 'external change' FROM dual",'Conflict never overwrites external content');
    assert.equal(await cdp.evaluate(`${editor}.getValue()`),"SELECT 'editor draft' FROM dual",'Conflict keeps unsaved editor text');
    await cdp.until(`[...document.querySelectorAll('button')].some(b=>b.textContent.trim()==='Keep editor')`,'Review external change');
    await cdp.textClick('button','Keep editor');
    before=await count('file.saved');await cdp.key('s',2);
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='file.saved').length>${before}`,'Reviewed draft saved');
    assert.equal(await readFile(file,'utf8'),"SELECT 'editor draft' FROM dual");
  });
  await check('Workspace catalog properties and pin through UI',async()=>{
    await cdp.click('[aria-label="Manage workspaces"]');
    await cdp.until(`document.querySelector('.workspace-manager')`,'Workspace manager');
    await fill('[aria-label="Workspace display name"]','Reviewed workspace');
    await cdp.click('.workspace-checkbox input');
    let before=await count('workspace.operation');
    await cdp.textClick('.workspace-manager button','Save properties');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.operation').length>${before}`,'Properties saved');
    await cdp.until(`document.querySelector('.workspace-properties h3')?.textContent==='Reviewed workspace'`,'Saved display name');
    assert.equal(await cdp.evaluate(`document.querySelector('.workspace-checkbox input').checked`),true);
    await cdp.click('[aria-label="Close workspace manager"]');
  });
  await check('Save, rename and open workspace workset through UI',async()=>{
    await cdp.paletteCommand('Manage workspace worksets');
    await cdp.until(`document.querySelector('.workspace-worksets')`,'Worksets dialog');
    await cdp.textClick('.workspace-worksets button','Save current tabs…');
    await fill('[aria-label="New workset name"]','Review files');
    let before=await count('workspace.worksets');await cdp.textClick('button','Save tabs');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.worksets').length>${before}`,'Workset saved');
    await cdp.until(`document.querySelector('[aria-label="Rename workset Review files"]')`,'Saved workset row');
    await cdp.click('[aria-label="Rename workset Review files"]');await fill('[aria-label="Rename workset"]','Renamed review');
    before=await count('workspace.worksets');await cdp.textClick('button','Save name');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.worksets').length>${before}`,'Workset renamed');
    before=await count('workspace.worksetOpened');await cdp.click('.workset-open');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.worksetOpened').length>${before}`,'Workset opened');
    await cdp.until(`!document.querySelector('.workspace-worksets')`,'Worksets closed without skipped files');
  });
  await check('Reviewed workspace replacement through packaged UI preserves BOM and selection',async()=>{
    const chosen=path.join(directory,'files','replace-chosen.sql'),omitted=path.join(directory,'files','replace-omitted.sql');
    await writeFile(chosen,"\uFEFFSELECT 'workspace_before' FROM dual");
    await writeFile(omitted,"SELECT 'workspace_before' FROM dual");
    await cdp.click('[aria-label="Refresh workspace"]');
    await cdp.until(`document.querySelector('.workspace-tree-row[aria-label="replace-chosen.sql"]')`,'Replacement fixture visible');
    await cdp.paletteCommand('Preview replace in workspace SQL files');
    await cdp.until(`document.querySelector('[aria-label="Preview workspace replace"]')`,'Replacement dialog');
    await fill('.workspace-replace-inputs input:not([type="checkbox"])','workspace_before');
    await fill('.workspace-replace-inputs textarea','workspace_after');
    let before=await count('workspace.replacePreview');
    await cdp.textClick('.workspace-development button','Preview changes');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.replacePreview').length>${before}`,'Reviewed replacement preview');
    await cdp.until(`document.querySelectorAll('.workspace-dev-content nav label').length===2`,'Both candidate files');
    assert.ok((await cdp.evaluate(`document.querySelector('.workspace-replace-diff').textContent`)).includes('workspace_after'));
    await cdp.evaluate(`(()=>{const row=[...document.querySelectorAll('.workspace-dev-content nav label')].find(e=>e.textContent==='replace-omitted.sql');row.querySelector('input').click()})()`);
    await cdp.frame();
    before=await count('workspace.replaceApply');await cdp.textClick('.workspace-development button','Apply to selected files');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.replaceApply').length>${before}`,'Replacement applied');
    assert.equal(await readFile(chosen,'utf8'),"\uFEFFSELECT 'workspace_after' FROM dual");
    assert.equal(await readFile(omitted,'utf8'),"SELECT 'workspace_before' FROM dual");
    await cdp.until(`[...document.querySelectorAll('.feedback-notification')].some(e=>e.textContent.includes('Replace completed')&&e.textContent.includes('1 files updated.'))`,'Applied count shown');
    await cdp.textClick('.workspace-development button','Close');
  });
  await check('Workspace move through destination dialog preserves file contents',async()=>{
    const folder=path.join(directory,'files','moved-sources'),source=path.join(directory,'files','replace-omitted.sql');
    await mkdir(folder,{recursive:true});await cdp.click('[aria-label="Refresh workspace"]');
    await cdp.until(`document.querySelector('.workspace-tree-row[aria-label="moved-sources"]')`,'Destination visible');
    await cdp.evaluate(`document.querySelector('.workspace-tree-row[aria-label="replace-omitted.sql"]').dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:150,clientY:250}))`);
    await cdp.textClick('[role="menuitem"]','Move to folder…');
    await cdp.until(`document.querySelector('[aria-label="Move to folder"]')`,'Move dialog');
    await cdp.until(`[...document.querySelectorAll('.workspace-destinations button')].some(e=>e.textContent==='moved-sources')`,'Destination loaded');
    await cdp.textClick('.workspace-destinations button','moved-sources');
    const before=await count('workspace.changed');await cdp.textClick('.workspace-entry-dialog button','Move to folder');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.changed').length>${before}`,'File moved');
    await cdp.until(`!document.querySelector('.workspace-entry-dialog')`,'Move dialog closed');
    assert.equal(await readFile(path.join(folder,'replace-omitted.sql'),'utf8'),"SELECT 'workspace_before' FROM dual");
    await assert.rejects(readFile(source),{code:'ENOENT'});
    await cdp.until(`!document.querySelector('.workspace-tree-row[aria-label="replace-omitted.sql"]')`,'Old tree entry removed');
  });
  await check('Batch move preserves dirty open editor and remaps its next save',async()=>{
    const root=path.join(directory,'files'),source=path.join(root,'çalışma.sql'),second=path.join(root,'batch-second.sql'),target=path.join(root,'moved-sources');
    await writeFile(second,'SELECT 77 FROM dual');await cdp.click('[aria-label="Refresh workspace"]');
    await cdp.until(`document.querySelector('.workspace-tree-row[aria-label="batch-second.sql"]')`,'Batch fixture visible');
    await cdp.click('.workspace-tree-row[aria-label="çalışma.sql"]');
    await cdp.until(`${editor}?.getValue()===${JSON.stringify("SELECT 'editor draft' FROM dual")}`,'Existing source editor');
    const tab=await cdp.evaluate(activeId);
    await cdp.key('o',2);await cdp.until(`document.querySelector('.connection-modal')`,'File connection picker');
    await cdp.click('.connection-modal [aria-label="UI saved profile · TEST"]');
    let connected=await count('connection.connected');await cdp.textClick('.connection-modal button','Connect');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='connection.connected').length>${connected}`,'File connected with saved credentials',30000);
    let savedBefore=await count('file.saved');await cdp.key('s',2);
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='file.saved').length>${savedBefore}`,'Connected file association saved');
    await setSql("SELECT 'unsaved after move' FROM dual");
    await cdp.evaluate(`document.querySelector('.workspace-tree-row[aria-label="batch-second.sql"]').dispatchEvent(new MouseEvent('click',{bubbles:true,ctrlKey:true}))`);
    await cdp.frame();
    await cdp.until(`document.querySelector('.workspace-selection-status')?.textContent==='2 selected'`,'Two files selected');
    await cdp.evaluate(`document.querySelector('.workspace-tree-row[aria-label="batch-second.sql"]').dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:150,clientY:250}))`);
    await cdp.textClick('[role="menuitem"]','Move 2 items to folder…');
    await cdp.until(`[...document.querySelectorAll('.workspace-destinations button')].some(e=>e.textContent==='moved-sources')`,'Batch destination loaded');
    await cdp.textClick('.workspace-destinations button','moved-sources');
    let before=await count('workspace.changed');await cdp.textClick('.workspace-entry-dialog button','Move to folder');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.changed').length>${before}`,'Batch move completed');
    await cdp.until(`!document.querySelector('.workspace-entry-dialog')`,'Batch dialog closed');
    await activate(tab);
    assert.equal(await cdp.evaluate(`${editor}.getValue()`),"SELECT 'unsaved after move' FROM dual",'Dirty editor survives move');
    assert.equal(await readFile(path.join(target,'çalışma.sql'),'utf8'),"SELECT 'editor draft' FROM dual",'Move does not save dirty content');
    assert.equal(await readFile(path.join(target,'batch-second.sql'),'utf8'),'SELECT 77 FROM dual');
    before=await count('file.saved');await cdp.key('s',2);
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='file.saved').length>${before}`,'Save follows moved path');
    assert.equal(await readFile(path.join(target,'çalışma.sql'),'utf8'),"SELECT 'unsaved after move' FROM dual");
    await assert.rejects(readFile(source),{code:'ENOENT'});await assert.rejects(readFile(second),{code:'ENOENT'});
  });
  await check('Moved profile and workset references persist and reopen through UI',async()=>{
    const root=path.join(directory,'files'),moved=path.join(root,'moved-sources','çalışma.sql');
    const settings=JSON.parse(await readFile(path.join(root,'.fbsdb','workspace.json'),'utf8'));
    const savedProfile=await cdp.evaluate(`window.__javaQa.profiles.find(p=>p.name==='UI saved profile').id`);
    assert.equal(settings.fileConnections[moved],savedProfile);
    assert.equal(settings.fileConnections[path.join(root,'çalışma.sql')],undefined);
    const workset=settings.worksets.find(s=>s.name==='Renamed review');
    assert.ok(workset.files.some(f=>f.path==='moved-sources/çalışma.sql'));
    assert.equal(workset.files.some(f=>f.path==='çalışma.sql'),false);
    const executions=await count('sql.result');
    await cdp.paletteCommand('Manage workspace worksets');
    await cdp.until(`document.querySelector('.workspace-worksets .workset-open')`,'Persisted workset available');
    const before=await count('workspace.worksetOpened');await cdp.click('.workset-open');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.worksetOpened').length>${before}`,'Remapped workset reopened');
    await cdp.until(`!document.querySelector('.workspace-worksets')`,'Reopened without missing files');
    assert.equal(await count('sql.result'),executions,'Opening workset never executes SQL');
    assert.ok(await cdp.evaluate(`[...document.querySelectorAll('.file-tab')].some(e=>e.textContent.includes('çalışma.sql'))`));
  });
  await check('Workspace replacement refuses external edits made after preview',async()=>{
    const file=path.join(directory,'files','replace-chosen.sql');
    await cdp.paletteCommand('Preview replace in workspace SQL files');
    await cdp.until(`document.querySelector('[aria-label="Preview workspace replace"]')`,'Stale replacement dialog');
    await fill('.workspace-replace-inputs input:not([type="checkbox"])','workspace_after');
    await fill('.workspace-replace-inputs textarea','must_not_be_written');
    let before=await count('workspace.replacePreview');await cdp.textClick('.workspace-development button','Preview changes');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.replacePreview').length>${before}`,'Stale fixture preview');
    await cdp.until(`document.querySelectorAll('.workspace-dev-content nav label').length===1`,'One stale candidate');
    await writeFile(file,"SELECT 'external newer version' FROM dual");
    before=await count('workspace.replaceApply');await cdp.textClick('.workspace-development button','Apply to selected files');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.replaceApply').length>${before}`,'Stale apply reply');
    assert.equal(await readFile(file,'utf8'),"SELECT 'external newer version' FROM dual");
    await cdp.until(`[...document.querySelectorAll('.feedback-notification')].some(e=>e.textContent.includes('Replace completed')&&e.textContent.includes('0 files updated.')&&e.textContent.includes('File changed since preview'))`,'Stale replacement warning');
    await cdp.textClick('.workspace-development button','Close');
  });
  await check('Saved routine definition omits values, reloads and runs only on explicit action',async()=>{
    await activate(liveQueryTab);
    await setSql('CREATE OR REPLACE PROCEDURE FBSJ_TEST_P(p_n IN NUMBER) AS BEGIN NULL; END;');
    const executions=await count('sql.result');
    await cdp.paletteCommand('Open procedure/function run configurations');
    await cdp.until(`document.querySelector('[aria-label="Run configuration name"]')`,'Generated standalone routine call');
    await fill('[aria-label="Run configuration name"]','Saved Oracle call');
    await fill('[aria-label="Value P_N"]','987654321');
    let before=await count('workspace.runs.saved');await cdp.textClick('.run-configurations-dialog button','Save call definition');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.runs.saved').length>${before}`,'Call definition persisted');
    assert.equal(await count('sql.result'),executions,'Saving never executes SQL');
    const folder=path.join(directory,'files','.fbsdb','runs'),names=await readdir(folder);
    assert.equal(names.length,1);const text=await readFile(path.join(folder,names[0]),'utf8'),definition=JSON.parse(text);
    assert.equal(text.includes('987654321'),false,'Input value omitted from disk');
    assert.equal(text.includes(process.env.FBSDB_TEST_PASSWORD),false);
    assert.equal(definition.name,'Saved Oracle call');assert.equal(definition.revision,1);
    assert.equal(definition.parameters[0].name,'P_N');assert.equal(Object.hasOwn(definition.parameters[0],'value'),false);
    await cdp.textClick('.run-configurations-dialog button','Close');await setSql('SELECT 1 FROM dual');
    await cdp.paletteCommand('Open procedure/function run configurations');
    await cdp.until(`document.querySelector('[aria-label="Saved calls"] option[value=${JSON.stringify(definition.id)}]')`,'Saved call reloaded');
    await selectValue('[aria-label="Saved calls"]',definition.id);
    await cdp.until(`document.querySelector('[aria-label="Value P_N"]')`,'Saved parameters restored');
    assert.equal(await cdp.evaluate(`document.querySelector('[aria-label="Value P_N"]').value`),'','Execution value cleared');
    assert.equal(await count('sql.result'),executions,'Reloading never executes SQL');
    await fill('[aria-label="Value P_N"]','42');before=await count('sql.result');
    await cdp.textClick('.run-configurations-dialog button','Run call');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.result').length>${before}`,'Explicit saved routine execution');
    await cdp.until(`!document.querySelector('.run-configurations-dialog .button-primary').disabled`,'Routine call finished');
    await cdp.textClick('.run-configurations-dialog button','Close');
  });
  const callsSpec=`CREATE OR REPLACE PACKAGE FBSJ_CALLS AS
    FUNCTION twice(p_n IN NUMBER) RETURN NUMBER;
    FUNCTION twice(p_text IN VARCHAR2, p_suffix IN VARCHAR2 DEFAULT '!') RETURN VARCHAR2;
  END;`;
  await check('Saved package function reloads and returns the Oracle result on explicit execution',async()=>{
    await activate(liveQueryTab);
    await setSql(callsSpec);
    const executions=await count('sql.result'),folder=path.join(directory,'files','.fbsdb','runs');
    const existing=new Set(await readdir(folder));
    await cdp.paletteCommand('Open procedure/function run configurations');
    await cdp.until(`document.querySelector('[aria-label="Value P_N"]')`,'Package signature');
    await fill('[aria-label="Run configuration name"]','Double number');
    const before=await count('workspace.runs.saved');
    await cdp.textClick('.run-configurations-dialog button','Save call definition');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.runs.saved').length>${before}`,'Package function saved');
    const added=(await readdir(folder)).filter(name=>!existing.has(name));
    assert.equal(added.length,1);
    const definition=JSON.parse(await readFile(path.join(folder,added[0]),'utf8'));
    assert.equal(definition.packageName,'FBSJ_CALLS');assert.equal(definition.routineName,'TWICE');
    assert.equal(definition.kind,'FUNCTION');assert.equal(definition.returnBindType,'NUMBER');
    await cdp.textClick('.run-configurations-dialog button','Close');
    await setSql('SELECT 1 FROM dual');
    await cdp.paletteCommand('Open procedure/function run configurations');
    await cdp.until(`document.querySelector('[aria-label="Saved calls"] option[value=${JSON.stringify(definition.id)}]')`,'Package call reloaded');
    await selectValue('[aria-label="Saved calls"]',definition.id);
    await fill('[aria-label="Value P_N"]','21');
    assert.equal(await count('sql.result'),executions);
    await cdp.textClick('.run-configurations-dialog button','Run call');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.result').length>${executions}`,'Package function executed');
    assert.equal(await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='sql.result').at(-1).outParameters[0].value`),'42');
    await cdp.until(`!document.querySelector('.run-configurations-dialog .button-primary').disabled`,'Package call finished');
    await cdp.textClick('.run-configurations-dialog button','Close');
  });
  await check('Saved text overload uses Oracle default and accepts an explicit override',async()=>{
    await activate(liveQueryTab);
    await setSql(callsSpec);
    const executions=await count('sql.result'),folder=path.join(directory,'files','.fbsdb','runs');
    const existing=new Set(await readdir(folder));
    await cdp.paletteCommand('Open procedure/function run configurations');
    const signatures='[aria-label="Source call signature"]';
    await cdp.until(`document.querySelector('${signatures}')?.options.length===3`,'Both overloads available');
    await selectValue(signatures,'1');
    const suffix='[aria-label="Value P_SUFFIX"]';
    await cdp.until(`document.querySelector('${suffix}')?.disabled`,'Optional input omitted');
    await fill('[aria-label="Run configuration name"]','Double text');
    const before=await count('workspace.runs.saved');
    await cdp.textClick('.run-configurations-dialog button','Save call definition');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.runs.saved').length>${before}`,'Text overload saved');
    const added=(await readdir(folder)).filter(name=>!existing.has(name));
    assert.equal(added.length,1);
    const definition=JSON.parse(await readFile(path.join(folder,added[0]),'utf8'));
    assert.equal(definition.returnBindType,'VARCHAR2');
    assert.deepEqual(definition.parameters.map(p=>[p.name,p.optional,p.useDefault]),[['P_TEXT',false,false],['P_SUFFIX',true,true]]);
    await cdp.textClick('.run-configurations-dialog button','Close');
    await setSql('SELECT 1 FROM dual');
    await cdp.paletteCommand('Open procedure/function run configurations');
    await cdp.until(`document.querySelector('[aria-label="Saved calls"] option[value=${JSON.stringify(definition.id)}]')`,'Text overload reloaded');
    await selectValue('[aria-label="Saved calls"]',definition.id);
    await cdp.until(`document.querySelector('${suffix}')?.disabled`,'Omission restored');
    await fill('[aria-label="Value P_TEXT"]','ab');
    assert.equal(await count('sql.result'),executions);
    async function runText(expected){
      const results=await count('sql.result');
      await cdp.textClick('.run-configurations-dialog button','Run call');
      await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.result').length>${results}`,'Text overload executed');
      assert.equal(await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='sql.result').at(-1).outParameters[0].value`),expected);
      await cdp.until(`!document.querySelector('.run-configurations-dialog .button-primary').disabled`,'Text call finished');
    }
    await runText('abab!');
    await cdp.click('.run-configuration-fields input[type="checkbox"]:checked');
    await cdp.until(`document.querySelector('${suffix}')?.disabled===false`,'Override enabled');
    await fill(suffix,'?');
    await runText('abab?');
    await cdp.textClick('.run-configurations-dialog button','Close');
  });
  await check('REF CURSOR binds and implicit results open as result sets',async()=>{
    await activate(liveQueryTab);
    const grid=`document.querySelector('.result-panel')?.textContent`,tabs=`[...document.querySelectorAll('.result-set-tabs button')].map(b=>b.textContent)`;
    await setSql(`BEGIN\n  OPEN :first_rc FOR SELECT 'alpha-'||level AS cursor_one FROM dual CONNECT BY level<=3;\n  OPEN :second_rc FOR SELECT 'beta' AS cursor_two FROM dual;\nEND;`);
    let before=await count('sql.result');
    await cdp.key('Enter',2);
    await cdp.until(`document.querySelector('.bind-modal')`,'Cursor bind form');
    assert.deepEqual(await cdp.evaluate(`[...document.querySelectorAll('.bind-modal .bind-input')].map(e=>[e.querySelector('select').value,e.querySelector('input').disabled])`),[['REFCURSOR',true],['REFCURSOR',true]]);
    await cdp.textClick('.bind-modal button','Run statement');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.result').length>${before}`,'Cursor block executed');
    await cdp.until(`${grid}.includes('alpha-3')&&${tabs}.includes(':FIRST_RC')&&${tabs}.includes(':SECOND_RC')`,'First cursor shown, both listed');
    await cdp.textClick('.result-set-tabs button',':SECOND_RC');
    await cdp.until(`${grid}.includes('beta')&&!${grid}.includes('alpha-3')`,'Second cursor shown');
    await writeFile(path.join(directory,'cursor-results.png'),Buffer.from((await cdp.call('Page.captureScreenshot')).data,'base64'));
    await setSql(`DECLARE c SYS_REFCURSOR; BEGIN OPEN c FOR SELECT 'gamma' AS g FROM dual; DBMS_SQL.RETURN_RESULT(c); END;`);
    before=await count('sql.result');
    await cdp.key('Enter',2);
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.result').length>${before}`,'Implicit result executed');
    await cdp.until(`${grid}.includes('gamma')&&${tabs}.includes('Result set 1')&&!${tabs}.includes(':SECOND_RC')`,'Implicit result replaces the earlier cursors');
  });
  await check('Test window calls a package function, keeps its values, debugs it and shows cursors',async()=>{
    await activate(liveQueryTab);
    await fill('input[placeholder^="Search objects"]','FBSJ_CALLS');
    const node='[data-object-key$=".PACKAGE.FBSJ_CALLS"]';
    await cdp.until(`document.querySelector('${node}')`,'Test package listed',30000);
    await cdp.evaluate(`document.querySelector('${node}').dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:160,clientY:500}))`);
    await cdp.textClick('[role="menuitem"]','Test…');
    const overload=`[...document.querySelectorAll('[role="menuitem"]')].find(b=>b.textContent.includes('P_N IN NUMBER'))`;
    await cdp.until(overload,'Overload choice',80000);await cdp.evaluate(`${overload}.click()`);
    const value='[aria-label="Value of :P_N"]',result=name=>`document.querySelector('[aria-label="Result of :${name}"]')?.textContent`,run='.test-variables .button-primary';
    await cdp.until(`document.querySelector('${value}')&&!document.querySelector('${run}').disabled`,'Test window connected',40000);
    assert.equal(await cdp.evaluate(`document.querySelector('[aria-label="Type of :P_N"]').value`),'NUMBER');
    await fill(value,'21');await cdp.click(run);
    await cdp.until(`${result('RESULT')}==='42'&&${result('P_N')}==='21'`,'Function result beside its variable',30000);
    await cdp.until(`!document.querySelector('${run}').disabled`,'Ready again');
    assert.equal(await cdp.evaluate(`document.querySelector('${value}').value`),'21');
    await writeFile(path.join(directory,'test-window.png'),Buffer.from((await cdp.call('Page.captureScreenshot')).data,'base64'));
    await fill(value,'4');await cdp.textClick('.test-variables button','Debug');
    await cdp.until(`document.querySelector('[aria-label="Compile for debugging"]')?.textContent.includes('FBSJ_CALLS')`,'Compile prompt for the tested unit',30000);
    await cdp.textClick('[aria-label="Compile for debugging"] button','Compile and debug');
    await cdp.until(`document.querySelector('[aria-label="Debugger"] [role="status"]')?.textContent.startsWith('Paused')`,'Debugger paused',60000);
    const testTab=await cdp.evaluate(`[...document.querySelectorAll('.file-tab')].find(t=>t.textContent.includes('Test FBSJ_CALLS'))?.dataset.editorTab`);
    for(let step=0;step<10&&await cdp.evaluate(`!!document.querySelector('[aria-label="Debugger"]')`);step++){
      if(await cdp.evaluate(`document.querySelector('[aria-label="Continue (F8)"]')?.disabled===false`))await cdp.click('[aria-label="Continue (F8)"]');
      await new Promise(resolve=>setTimeout(resolve,700));
    }
    await activate(testTab);
    await cdp.until(`${result('RESULT')}==='8'`,'Debugged run returns its values',30000);
    await setSql(`BEGIN\n  OPEN :rows_out FOR SELECT 'delta' AS d FROM dual WHERE 1 = :p_n;\n  :note := 'kept';\nEND;`);
    await fill(value,'1');await cdp.click(run);
    await cdp.until(`document.querySelector('.result-panel').textContent.includes('delta')`,'Test cursor opens in Results',30000);
    await cdp.evaluate(`[...document.querySelectorAll('.result-tabs button')].find(b=>b.textContent.includes('Variables')).click()`);
    await cdp.until(`${result('NOTE')}==='kept'`,'Other results stay beside the cursor');
    await fill('input[placeholder^="Search objects"]','');
    await activate(liveQueryTab);
    assert.equal(await cdp.evaluate(`!!document.querySelector('.test-variables')`),false);
  });
  await check('Command window runs SQL, commands, scripts and compilation in the tab session',async()=>{
    await writeFile(path.join(directory,'files','komut.sql'),"PROMPT script &1\nSELECT 'from script' AS s FROM dual;\n@@komut_ic\n");
    await writeFile(path.join(directory,'files','komut_ic.sql'),"PROMPT nested çalıştı\n");
    await activate(liveQueryTab);await cdp.paletteCommand('New command window: SQL and SQL*Plus commands line by line');
    const input='#command-input',log=`(document.querySelector('.command-window-lines')?.innerText||'')`,ready=`document.querySelector('${input}')&&!document.querySelector('${input}').readOnly`;
    await cdp.until(`${ready}&&document.querySelector('.command-window-bar span').textContent.startsWith('Type HELP')`,'Command window connected',40000);
    const type=async(text,expected,label)=>{await cdp.until(ready,'Ready for '+label,30000);await fill(input,text);await cdp.key('Enter');await cdp.until(`${log}.includes(${JSON.stringify(expected)})`,label,60000).catch(async error=>{throw new Error(error.message+' | '+await cdp.evaluate(`${log}.slice(-900)`))})};
    await type("SELECT 1 AS one, 'iki' AS two\nFROM dual;",'1 row selected.','Rows are printed');
    await type('variable n number\nexec :n := 6 * 7\nprint n','42','Variables return from EXEC');
    await type("variable rc refcursor\nexec open :rc for select 'gamma' as g from dual\nprint rc",'gamma','Cursor is printed');
    await type("exec dbms_output.put_line('spoken')",'spoken','Server output is printed');
    await type('describe FBSJ_CALLS','P_N','Package arguments are described');
    await type('SELECT nope FROM dual;','ORA-00904','Oracle errors are printed');
    await type('@komut birinci','nested çalıştı','Script and nested script');
    assert.ok(await cdp.evaluate(`${log}.includes('script birinci')&&${log}.includes('from script')`));
    await type("SELECT '&city' AS c FROM dual;",'&city','Substitution asks');
    await cdp.until(`document.querySelector('#command-answer')`,'Value question');await fill('#command-answer','Bursa');await cdp.key('Enter');
    await cdp.until(`${log}.includes('Bursa')`,'Substituted value',30000);
    await type('CREATE TABLE FBSJ_CMD (n NUMBER);','CREATE TABLE','DDL asks');
    await cdp.until(`document.querySelector('.command-window-question')`,'DDL question');await cdp.textClick('.command-window-question button','Run DDL');
    await cdp.until(`${log}.includes('Done.')`,'DDL ran',30000);
    await type('INSERT INTO FBSJ_CMD VALUES (1);','1 row affected.','DML is reported');
    await cdp.until(ready,'Ready after DML');
    await type('DROP TABLE FBSJ_CMD;','DROP TABLE','DDL with pending work');
    await cdp.until(`document.querySelector('.command-window-question')`,'Second DDL question');await cdp.textClick('.command-window-question button','Run DDL');
    await cdp.until(`${log}.includes('Commit or roll back the pending changes')`,'Pending work blocks DDL',30000);
    await type('ROLLBACK;\nSELECT COUNT(*) AS left_rows FROM FBSJ_CMD;','LEFT_ROWS','Rollback in the same session');
    assert.equal(await cdp.evaluate(`document.querySelector('.app-status').textContent.includes('Rendering')`),false);
    await writeFile(path.join(directory,'command-window.png'),Buffer.from((await cdp.call('Page.captureScreenshot')).data,'base64'));
    await type('CREATE OR REPLACE PROCEDURE FBSJ_CMD_P IS\nBEGIN\n  missing_call;\nEND;\n/','CREATE OR REPLACE','Source asks for review');
    await cdp.until(`document.querySelector('.source-compile-dialog input[type="checkbox"]')`,'Source review',60000);
    await cdp.click('.source-compile-dialog input[type="checkbox"]');await cdp.textClick('.source-compile-dialog button','Compile reviewed source');
    await cdp.until(`${log}.includes('Compiled with errors.')&&${log}.includes('PLS-00201')`,'Compilation errors are printed',60000);
    await activate(liveQueryTab);assert.equal(await cdp.evaluate(`!!document.querySelector('.command-window')`),false);
  });
  await commandWindowActions();
  for(const [kind,name,error,output] of [
    ['procedure','Saved Oracle call','ORA-20041: Negative procedure input','Procedure accepted'],
    ['function','Double number','ORA-20042: Negative function input','Return value (NUMBER) = 14']
  ])await check(`Saved ${kind} shows Oracle failure and retries in the same dialog`,async()=>{
    await activate(liveQueryTab);
    const folder=path.join(directory,'files','.fbsdb','runs');
    const definitions=await Promise.all((await readdir(folder)).filter(f=>f.endsWith('.json')).map(async f=>JSON.parse(await readFile(path.join(folder,f),'utf8'))));
    const definition=definitions.find(d=>d.name===name);
    assert.ok(definition,name);
    const file=path.join(folder,definition.id+'.json'),original=await readFile(file);
    const successes=await count('sql.result'),failures=await count('host.error');
    await cdp.paletteCommand('Open procedure/function run configurations');
    await cdp.until(`document.querySelector('[aria-label="Saved calls"] option[value=${JSON.stringify(definition.id)}]')`,'Saved numeric call available');
    await selectValue('[aria-label="Saved calls"]',definition.id);
    const input='[aria-label="Value P_N"]',run='.run-configurations-dialog .button-primary';
    await fill(input,'-1');
    await cdp.click(run);
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='host.error').length>${failures}`,'Oracle rejected negative input');
    const failure=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='host.error').at(-1)`);
    assert.equal(failure.tabId,liveQueryTab);assert.ok(failure.requestId);
    assert.ok(failure.message.includes(error),failure.message);
    assert.equal(failure.transactionPending,false);
    await cdp.until(`document.querySelector('.run-configuration-output')?.textContent.includes(${JSON.stringify(error)}) && !document.querySelector('${run}').disabled`,'Error visible and retry enabled');
    assert.equal(await count('sql.result'),successes);
    assert.equal(await cdp.evaluate(`document.querySelector('${input}').value`),'-1');
    await fill(input,'7');
    await cdp.click(run);
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.result').length>${successes} && document.querySelector('.run-configuration-output')?.textContent===${JSON.stringify(output)}`,'Successful retry replaces error');
    const retry=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='sql.result').at(-1)`);
    assert.equal(retry.tabId,liveQueryTab);assert.notEqual(retry.requestId,failure.requestId);
    assert.equal(await count('host.error'),failures+1);
    assert.deepEqual(await readFile(file),original);
    await cdp.textClick('.run-configurations-dialog button','Close');
  });
  await check('Stale saved call cannot overwrite a newer disk revision',async()=>{
    const executions=await count('sql.result'),folder=path.join(directory,'files','.fbsdb','runs');
    const file=path.join(folder,(await readdir(folder)).find(name=>name.endsWith('.json')));
    const definition=JSON.parse(await readFile(file,'utf8'));
    await cdp.paletteCommand('Open procedure/function run configurations');
    await cdp.until(`document.querySelector('[aria-label="Saved calls"] option[value=${JSON.stringify(definition.id)}]')`,'Saved call available');
    await selectValue('[aria-label="Saved calls"]',definition.id);
    await fill('[aria-label="Run configuration name"]','Stale edit');
    const newer=JSON.stringify({...definition,name:'External edit',revision:definition.revision+1});
    await writeFile(file,newer);
    const before=await count('workspace.error');
    await cdp.textClick('.run-configurations-dialog button','Save call definition');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.error').length>${before}`,'Stale call rejected');
    const reply=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='workspace.error').at(-1)`);
    assert.equal(reply.message,'The run configuration changed on disk. Reopen it before saving.');
    assert.ok(reply.requestId);expectedWorkspaceErrors.add(reply.requestId);
    await cdp.until(`document.querySelector('.run-configurations-dialog [role="alert"]')?.textContent===${JSON.stringify(reply.message)}`,'Conflict shown');
    assert.equal(await readFile(file,'utf8'),newer);assert.equal(await count('sql.result'),executions);
    await cdp.textClick('.run-configurations-dialog button','Close');
  });
  await check('PL/SQL output and large CLOB preview through rendered workbench',async()=>{
    await activate(liveQueryTab);
    let result=await query("BEGIN DBMS_OUTPUT.PUT_LINE('Java output verified'); END;");
    assert.deepEqual(result.output,['Java output verified']);
    result=await query("SELECT "+Array(6).fill("TO_CLOB(RPAD('x',4000,'x'))").join(' || ')+" AS large_value FROM dual");
    assert.equal(result.rows[0][0].kind,'lob');assert.equal(result.rows[0][0].length,24000);
    await cdp.until(`document.querySelector('.result-cell-value')?.textContent.includes('CLOB')`,'Rendered large CLOB preview');
  });
  await check('ROWID grid edit and atomic Apply without Commit through UI',async()=>{
    await query('DELETE FROM FBSJ_UI');await query('INSERT INTO FBSJ_UI VALUES (100)');await transaction('Commit');
    await query('SELECT n FROM FBSJ_UI');
    await cdp.until(`document.querySelector('[aria-label="Edit rows of this result"]')&&!document.querySelector('[aria-label="Edit rows of this result"]').disabled`,'Result source metadata enables edit control');
    const evaluated=await count('sql.evaluated');await cdp.click('[aria-label="Edit rows of this result"]');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.evaluated').length>${evaluated}`,'ROWID reread');
    await cdp.until(`!document.querySelector('.grid-edit-note')&&!document.querySelector('.grid-edit-reasons')`,'Grid row identity ready');
    await cdp.evaluate(`document.querySelector('.result-data-row .result-cell-value').dispatchEvent(new MouseEvent('dblclick',{bubbles:true}))`);
    await cdp.until(`document.querySelector('[aria-label="Cell value"]')`,'Cell editor');await fill('[aria-label="Cell value"]','101');await cdp.key('Enter');
    await cdp.until(`document.querySelector('.grid-edit-apply')&&!document.querySelector('.grid-edit-apply').disabled`,'Apply enabled');
    const before=await count('sql.dmlApplied');await cdp.click('.grid-edit-apply');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.dmlApplied').length>${before}`,'Grid batch applied');
    const applied=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='sql.dmlApplied').at(-1)`);assert.equal(applied.outcomes[0].status,'applied');assert.equal(applied.transactionPending,true,'Apply leaves transaction pending');
    assert.equal((await query('SELECT n FROM FBSJ_UI')).rows[0][0],'101');await transaction('Rollback');assert.equal((await query('SELECT n FROM FBSJ_UI')).rows[0][0],'100');
  });
  await check('Reviewed source compilation through rendered comparison dialog',async()=>{
    await setSql('CREATE OR REPLACE PROCEDURE FBSJ_UI_SOURCE AS BEGIN NULL; END;');
    const before=await count('sql.compilation');
    await cdp.paletteCommand('Compare and compile Oracle source');
    await cdp.until(`document.querySelector('.source-compile-dialog input[type="checkbox"]')&&!document.querySelector('.source-compile-dialog input[type="checkbox"]').disabled`,'Source comparison loaded');
    await cdp.click('.source-compile-dialog input[type="checkbox"]');
    await cdp.textClick('.source-compile-dialog button','Compile reviewed source');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='sql.compilation').length>${before}`,'Reviewed source compiled');
    assert.deepEqual(await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='sql.compilation').at(-1).compilationErrors`),[]);
  });
  await check('Script pauses for source review and resumes in order through UI',async()=>{
    await setSql('SELECT 1 AS script_before FROM dual;\nCREATE OR REPLACE PROCEDURE FBSJ_UI_SCRIPT AS BEGIN NULL; END;\n/\nSELECT 2 AS script_after FROM dual;');
    const before=await count('script.completed');
    await cdp.paletteCommand('Preview / run SQL script');
    await cdp.until(`document.querySelector('.sql-script-dialog')`,'Script preview');
    await cdp.textClick('.sql-script-dialog button','Run script');
    await cdp.until(`document.querySelector('[role="alertdialog"]')?.textContent.includes('Run a script containing DDL?')`,'DDL confirmation');
    await cdp.textClick('.danger','Run script');
    await cdp.until(`document.querySelector('.source-compile-dialog input[type="checkbox"]')`,'Script source comparison');
    await cdp.click('.source-compile-dialog input[type="checkbox"]');
    await cdp.textClick('.source-compile-dialog button','Compile this script source');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='script.completed').length>${before}`,'Script resumed and completed');
    const done=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='script.completed').at(-1)`);assert.equal(done.completed,3);assert.equal(done.failed,0);
    await cdp.textClick('.sql-script-dialog button','Close');
  });
  await check('Recycle Bin refuses an open workspace file without changing disk bytes',async()=>{
    const name='recycle-open-'+path.basename(directory)+'.sql',file=path.join(directory,'files',name),content="SELECT 'keep open file' FROM dual";
    await writeFile(file,content);await cdp.click('[aria-label="Refresh workspace"]');
    const row='.workspace-tree-row[aria-label="'+name+'"]';
    await cdp.until(`document.querySelector(${JSON.stringify(row)})`,'Open-file recycle fixture');
    await cdp.click(row);await cdp.until(`${editor}?.getValue()===${JSON.stringify(content)}`,'Recycle fixture opened');
    await cdp.evaluate(`document.querySelector(${JSON.stringify(row)}).dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:150,clientY:250}))`);
    await cdp.textClick('[role="menuitem"]','Move to Recycle Bin…');
    await cdp.until(`document.querySelector('[aria-label="Move to Recycle Bin"]')`,'Recycle confirmation');
    const before=await count('workspace.error');await cdp.textClick('.workspace-entry-dialog button','Move to Recycle Bin');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.error').length>${before}`,'Open file refused');
    const reply=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='workspace.error').at(-1)`);
    assert.equal(reply.message,'Close all SQL tabs in the selected items first. Nothing was recycled.');
    assert.ok(reply.requestId);expectedWorkspaceErrors.add(reply.requestId);
    assert.equal(await readFile(file,'utf8'),content);
    await cdp.until(`[...document.querySelectorAll('.feedback-notification')].some(e=>e.textContent.includes('Nothing was recycled'))`,'Open-file warning visible');
    await cdp.textClick('.workspace-entry-dialog button','Cancel');
  });
  await check('Recycle confirmation cancels safely and confirmed file reaches Windows Recycle Bin',async()=>{
    const name='recycle-closed-'+path.basename(directory)+'.sql',file=path.join(directory,'files',name),content="SELECT 'recycled fixture' FROM dual";
    await writeFile(file,content);await cdp.click('[aria-label="Refresh workspace"]');
    const row='.workspace-tree-row[aria-label="'+name+'"]';
    await cdp.until(`document.querySelector(${JSON.stringify(row)})`,'Closed recycle fixture');
    const openConfirmation=async()=>{
      await cdp.evaluate(`document.querySelector(${JSON.stringify(row)}).dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:150,clientY:250}))`);
      await cdp.textClick('[role="menuitem"]','Move to Recycle Bin…');
      await cdp.until(`document.querySelector('[aria-label="Move to Recycle Bin"]')`,'Closed file confirmation');
    };
    await openConfirmation();await cdp.textClick('.workspace-entry-dialog button','Cancel');
    assert.equal(await readFile(file,'utf8'),content,'Cancel preserves the source');
    await openConfirmation();const before=await count('workspace.changed');
    await cdp.textClick('.workspace-entry-dialog button','Move to Recycle Bin');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.changed').length>${before}`,'Recycle completed');
    await cdp.until(`!document.querySelector('.workspace-entry-dialog')&&!document.querySelector(${JSON.stringify(row)})`,'Recycled source removed from tree');
    await assert.rejects(readFile(file),{code:'ENOENT'});
    assert.deepEqual(recycledBytes(file),Buffer.from(content));
  });
  await check('Batch recycle preflight preserves every selected item when a folder contains an open file',async()=>{
    const root=path.join(directory,'files'),folderName='recycle-guard-'+path.basename(directory),folder=path.join(root,folderName),otherName='guard-sibling.sql',other=path.join(root,otherName);
    const child=path.join(folder,'guard-child.sql');await mkdir(folder);await writeFile(child,'SELECT 901 FROM dual');await writeFile(other,'SELECT 902 FROM dual');
    await cdp.click('[aria-label="Refresh workspace"]');
    const row=name=>'.workspace-tree-row[aria-label="'+name+'"]';
    await cdp.until(`document.querySelector(${JSON.stringify(row(folderName))})`,'Guard folder visible');
    await cdp.click(row(folderName));await cdp.until(`document.querySelector(${JSON.stringify(row('guard-child.sql'))})`,'Nested guard source visible');
    await cdp.click(row('guard-child.sql'));await cdp.until(`${editor}?.getValue()==='SELECT 901 FROM dual'`,'Nested source open');
    await cdp.click(row(folderName));
    await cdp.evaluate(`document.querySelector(${JSON.stringify(row(otherName))}).dispatchEvent(new MouseEvent('click',{bubbles:true,ctrlKey:true}))`);await cdp.frame();
    await cdp.until(`document.querySelector('.workspace-selection-status')?.textContent==='2 selected'`,'Folder and sibling selected');
    await cdp.evaluate(`document.querySelector(${JSON.stringify(row(folderName))}).dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:150,clientY:250}))`);
    await cdp.textClick('[role="menuitem"]','Recycle 2 items…');
    await cdp.until(`document.querySelectorAll('.workspace-operation-items li').length===2`,'Both items listed for confirmation');
    const before=await count('workspace.error');await cdp.textClick('.workspace-entry-dialog button','Move to Recycle Bin');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.error').length>${before}`,'Entire selection refused');
    const reply=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='workspace.error').at(-1)`);
    assert.equal(reply.message,'Close all SQL tabs in the selected items first. Nothing was recycled.');
    assert.ok(reply.requestId);expectedWorkspaceErrors.add(reply.requestId);
    assert.equal(await readFile(child,'utf8'),'SELECT 901 FROM dual');assert.equal(await readFile(other,'utf8'),'SELECT 902 FROM dual');
    await cdp.textClick('.workspace-entry-dialog button','Cancel');
  });
  await check('Batch recycle preserves nested Unicode bytes and a sibling file in Windows Recycle Bin',async()=>{
    const root=path.join(directory,'files'),folderName='recycle-batch-'+path.basename(directory),folder=path.join(root,folderName),otherName='batch-trash-sibling.sql',other=path.join(root,otherName);
    const nested=path.join('nested','unicode.sql'),content=Buffer.from("\uFEFFSELECT 'İstanbul çalışma' FROM dual"),sibling=Buffer.from('SELECT 903 FROM dual');
    await mkdir(path.join(folder,'nested'),{recursive:true});await writeFile(path.join(folder,nested),content);await writeFile(other,sibling);
    await cdp.click('[aria-label="Refresh workspace"]');const row=name=>'.workspace-tree-row[aria-label="'+name+'"]';
    await cdp.until(`document.querySelector(${JSON.stringify(row(folderName))})`,'Batch recycle folder visible');
    await cdp.click(row(folderName));await cdp.evaluate(`document.querySelector(${JSON.stringify(row(otherName))}).dispatchEvent(new MouseEvent('click',{bubbles:true,ctrlKey:true}))`);await cdp.frame();
    await cdp.until(`document.querySelector('.workspace-selection-status')?.textContent==='2 selected'`,'Closed folder and sibling selected');
    await cdp.evaluate(`document.querySelector(${JSON.stringify(row(folderName))}).dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:150,clientY:250}))`);
    await cdp.textClick('[role="menuitem"]','Recycle 2 items…');
    await cdp.until(`document.querySelectorAll('.workspace-operation-items li').length===2`,'Batch recycle confirmation');
    const before=await count('workspace.changed');await cdp.textClick('.workspace-entry-dialog button','Move to Recycle Bin');
    await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.changed').length>${before}`,'Batch recycled');
    await cdp.until(`!document.querySelector('.workspace-entry-dialog')&&!document.querySelector(${JSON.stringify(row(folderName))})&&!document.querySelector(${JSON.stringify(row(otherName))})`,'Both entries removed');
    await assert.rejects(readFile(path.join(folder,nested)),{code:'ENOENT'});await assert.rejects(readFile(other),{code:'ENOENT'});
    assert.deepEqual(recycledBytes(folder,nested),content,'Nested BOM and Unicode bytes preserved');assert.deepEqual(recycledBytes(other),sibling);
  });
  await check('Independent HTTP browser session protects its file from packaged UI recycling until close',async()=>{
    const name='cross-session-'+path.basename(directory)+'.sql',file=path.join(directory,'files',name),content='SELECT 904 FROM dual';
    const row='.workspace-tree-row[aria-label="'+name+'"]';
    await writeFile(file,content);await cdp.click('[aria-label="Refresh workspace"]');
    await cdp.until(`document.querySelector(${JSON.stringify(row)})`,'Cross-session fixture visible');
    // The peer uses the real HTTP browser protocol. Main actions use the packaged UI.
    // Embedding another renderer is deliberately prohibited by X-Frame-Options: DENY.
    const peer=await cdp.evaluate(`(()=>{const endpoint=new URL('./bridge/'+crypto.randomUUID(),document.baseURI).href;const current=performance.getEntriesByType('resource').find(e=>e.name.includes('/bridge/'))?.name;if(!current||current===endpoint)throw Error('Expected distinct browser endpoint');return endpoint})()`);
    let sequence=0;
    const secondCommand=async(command,payload={})=>{
      const request={type:'command',id:'peer-'+(++sequence),tabId:'peer-tab',command,payload};
      return cdp.evaluate(`(async()=>{const r=await fetch(${JSON.stringify(peer)},{method:'POST',headers:{'Content-Type':'application/json'},body:${JSON.stringify(JSON.stringify(request))}});if(!r.ok)throw Error('Peer command HTTP '+r.status);return r.json()})()`);
    };
    assert.equal(await cdp.evaluate(`fetch(${JSON.stringify(peer)},{method:'PUT'}).then(r=>r.status)`),204);
    try {
      const opened=await secondCommand('file.openPath',{path:file});assert.ok(opened.some(r=>r.type==='file.opened'));
      await secondCommand('file.activate',{path:file});
      const openRecycle=async()=>{
        await cdp.evaluate(`document.querySelector(${JSON.stringify(row)}).dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:150,clientY:250}))`);
        await cdp.textClick('[role="menuitem"]','Move to Recycle Bin…');
        await cdp.until(`document.querySelector('[aria-label="Move to Recycle Bin"]')`,'Cross-session recycle confirmation');
      };
      await openRecycle();let before=await count('workspace.error');await cdp.textClick('.workspace-entry-dialog button','Move to Recycle Bin');
      await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.error').length>${before}`,'Other browser ownership refused');
      const reply=await cdp.evaluate(`window.__javaQa.replies.filter(r=>r.type==='workspace.error').at(-1)`);
      assert.equal(reply.message,'Close all SQL tabs in the selected items first. Nothing was recycled.');assert.ok(reply.requestId);expectedWorkspaceErrors.add(reply.requestId);
      assert.equal(await readFile(file,'utf8'),content);await cdp.textClick('.workspace-entry-dialog button','Cancel');
      const closed=await secondCommand('tab.close');assert.ok(closed.some(r=>r.type==='tab.closed'));
      await openRecycle();before=await count('workspace.changed');await cdp.textClick('.workspace-entry-dialog button','Move to Recycle Bin');
      await cdp.until(`window.__javaQa.replies.filter(r=>r.type==='workspace.changed').length>${before}`,'Recycle succeeds after peer editor closes');
      await cdp.until(`!document.querySelector('.workspace-entry-dialog')&&!document.querySelector(${JSON.stringify(row)})`,'Released source removed');
      await assert.rejects(readFile(file),{code:'ENOENT'});assert.deepEqual(recycledBytes(file),Buffer.from(content));
    } finally {
      assert.equal(await cdp.evaluate(`fetch(${JSON.stringify(peer)},{method:'DELETE'}).then(r=>r.status)`),204,'Independent HTTP session cleaned up');
    }
  });
  }
  assert.deepEqual(await cdp.evaluate('window.__javaQa.errors'),[],'No renderer errors');
  assert.equal(await cdp.evaluate(`!!document.querySelector('.modal-backdrop')`),false,'No modal blocks the finished workbench');
  status='passed';
} finally {
  await mkdir(directory,{recursive:true});
  const diagnostics=await cdp.evaluate(`({errors:window.__javaQa?.errors||[],metadataCommands:window.__javaQa?.metadataCommands||[],replies:window.__javaQa?.replies?.map(({rows,...r})=>({...r,rowCount:rows?.length})),controls:[...document.querySelectorAll('button,select')].filter(e=>e.getBoundingClientRect().width).map(e=>({label:e.getAttribute('aria-label'),text:e.textContent.trim().slice(0,80),disabled:e.disabled})),tabs:[...document.querySelectorAll('[role="tab"]')].map(e=>({text:e.textContent,selected:e.getAttribute('aria-selected'),id:e.getAttribute('data-tab-id')}))})`).catch(()=>null);
  await writeFile(path.join(directory,'report.json'),JSON.stringify({status,checks,expectedWorkspaceErrorIds:[...expectedWorkspaceErrors],diagnostics},null,2));
  const shot=await cdp.call('Page.captureScreenshot',{format:'png'}).catch(()=>null);
  if(shot)await writeFile(path.join(directory,'workbench.png'),Buffer.from(shot.data,'base64'));
  cdp.close();
}
