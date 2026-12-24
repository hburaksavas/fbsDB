// Drives the database tools, the file import, the chart, the comparison and the plan view in the packaged application against
// a temporary Oracle schema. The second schema holds the structure that the first one is brought to.
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {writeFile} from 'node:fs/promises';
import path from 'node:path';
import {connectNativePage} from './nativeCdp.mjs';

const [endpoint,directory,pid]=process.argv.slice(2),user=process.env.FBSDB_TEST_USER,model=user+'_B';
const cdp=await connectNativePage(endpoint),editor='window.monaco?.editor.getEditors().find(e=>document.contains(e.getDomNode()))',tools='.database-tools',checks=[];
const count=type=>cdp.evaluate(`window.__qa.replies.filter(r=>r.type===${JSON.stringify(type)}).length`);
const set=(selector,value,index=0)=>cdp.evaluate(`(()=>{const e=document.querySelectorAll(${JSON.stringify(selector)})[${index}],type={INPUT:HTMLInputElement,SELECT:HTMLSelectElement,TEXTAREA:HTMLTextAreaElement}[e.tagName];Object.getOwnPropertyDescriptor(type.prototype,'value').set.call(e,${JSON.stringify(value)});e.dispatchEvent(new Event(e.tagName==='SELECT'?'change':'input',{bubbles:true}))})()`).then(()=>cdp.frame());
const text=selector=>cdp.evaluate(`document.querySelector(${JSON.stringify(selector)})?.textContent??''`);
const shot=async name=>writeFile(path.join(directory,name+'.png'),Buffer.from((await cdp.call('Page.captureScreenshot',{format:'png'})).data,'base64'));
async function check(name,work){
  await work();assert.deepEqual(await cdp.evaluate('window.__qa.errors'),[],'No renderer errors');checks.push(name);console.log('PASS '+name);
}
async function sql(statement){
  const before=await count('sql.result')+await count('host.error');
  await cdp.evaluate(`(()=>{const e=${editor};e.setValue(${JSON.stringify(statement)});e.setPosition({lineNumber:1,column:1});e.focus()})()`);await cdp.key('Enter',2);
  await cdp.until(`window.__qa.replies.filter(r=>r.type==='sql.result'||r.type==='host.error').length>${before}`,'Result of '+statement.slice(0,60),40000);
  assert.equal(await cdp.evaluate(`window.__qa.replies.filter(r=>r.type==='sql.result'||r.type==='host.error').at(-1).type`),'sql.result');
}
async function openTool(label){await cdp.paletteCommand('Database: '+label);await cdp.until(`document.querySelector('${tools}')`,label)}
const closeTool=async()=>{await cdp.key('Escape');await cdp.until(`!document.querySelector('.modal-backdrop')`,'Dialog closed')};
const quiet=()=>cdp.until(`!document.querySelector('${tools} .database-status button')`,'Tool finished',40000);
const layout=async selector=>assert.deepEqual(await cdp.evaluate(`(()=>{const box=document.querySelector(${JSON.stringify(selector)}).getBoundingClientRect();return [box.left>=0,box.top>=0,box.right<=innerWidth,box.bottom<=innerHeight]})()`),[true,true,true,true],selector+' fits the window');

try{
  await cdp.until(`document.readyState==='complete'&&document.querySelector('#root')?.children.length>0`,'Workbench');
  await cdp.call('Page.addScriptToEvaluateOnNewDocument',{source:`window.__qa={errors:[],replies:[]};addEventListener('error',e=>window.__qa.errors.push(e.message));addEventListener('unhandledrejection',e=>window.__qa.errors.push(String(e.reason)))`});
  await cdp.call('Page.reload',{ignoreCache:true});await cdp.until(`${editor}&&window.fbsdbJavaHost`,'Editor',45000);
  await cdp.evaluate(`window.fbsdbJavaHost.addEventListener('message',e=>window.__qa.replies.push({type:e.data.type,requestId:e.data.requestId,message:e.data.message??e.data.error??null,inserted:e.data.inserted,failed:e.data.failed,completed:e.data.completed}))`);
  if(await cdp.evaluate(`[...document.querySelectorAll('button')].some(b=>b.textContent.trim()==='Start working')`))await cdp.textClick('button','Start working');
  await cdp.call('Emulation.setDeviceMetricsOverride',{width:1360,height:860,deviceScaleFactor:1,mobile:false});
  const logOn=async()=>{
    const before=await count('connection.connected');await set('.auth-modal input[autocomplete="username"]',user);await set('.auth-modal input[type="password"]',process.env.FBSDB_TEST_PASSWORD);
    await cdp.textClick('.auth-modal button','Connect');await cdp.until(`!document.querySelector('.auth-modal')&&window.__qa.replies.filter(r=>r.type==='connection.connected').length>${before}`,'Connected',40000);
  };
  await check('Connect',async()=>{
    await cdp.key('o',2);await cdp.until(`[...document.querySelectorAll('.connection-modal button')].some(b=>b.textContent.trim()==='Connect'&&!b.disabled)`,'Connection profile');await cdp.textClick('.connection-modal button','Connect');
    await cdp.until(`document.querySelector('.auth-modal')`,'Authentication');await logOn();
  });
  await check('Sessions name fbsDB itself',async()=>{
    await openTool('Sessions and locks');await quiet();await cdp.until(`document.querySelector('${tools} tbody tr')`,'Session rows');assert.match(await text(tools+' tbody'),/\(fbsDB\)/);
    await cdp.click(tools+' tbody tr');await layout(tools);await shot('sessions');
  });
  await check('Every read-only tool answers',async()=>{
    for(const label of ['Top SQL','Invalid objects','Scheduler jobs','Storage and statistics']){await cdp.textClick(tools+' nav button',label);await cdp.frame();await quiet();assert.equal(await text(tools+' [role=alert]'),'',label);await shot(label.toLowerCase().replaceAll(' ','-'))}
    await cdp.textClick(tools+' nav button','Search the database');await set(tools+' [aria-label="Search text"]','negative function');await cdp.key('Enter');await cdp.evaluate(`document.querySelector('${tools} form').requestSubmit()`);await cdp.frame();await quiet();
    await cdp.until(`document.querySelector('[aria-label="Search matches"]')?.textContent.includes('FBSJ_CALLS')`,'Code match');await shot('search');await closeTool();
  });
  await check('The script of a schema comparison brings the target to the source',async()=>{
    const compare=async()=>{await openTool('Compare schemas');await set(tools+' .database-sides select',model,1);await set(tools+' .database-sides select',user,3);await cdp.textClick(tools+' button','Compare');await cdp.until(`document.querySelector('${tools} .database-bar [type=search]')||document.querySelector('${tools} [role=alert]')`,'Comparison',60000);assert.equal(await text(tools+' [role=alert]'),'')};
    await compare();assert.match(await text('[aria-label="Differences"]'),/BOSS/);await layout(tools);await shot('compare');
    await cdp.evaluate(`[...document.querySelectorAll('${tools} button')].find(b=>b.textContent.startsWith('Open script for')).click()`);await cdp.until(`${editor}?.getValue().includes('CREATE TABLE "${user}"."BOSS"')`,'Script draft',30000);
    const script=await cdp.evaluate(`${editor}.getValue()`);await writeFile(path.join(directory,'sync.sql'),script);
    // A draft opens in a tab of its own, and a new tab asks for its own login.
    await cdp.until(`document.querySelector('.auth-modal')`,'Login of the draft tab');await logOn();
    await cdp.paletteCommand('Preview / run SQL script');await cdp.until(`document.querySelector('.sql-script-dialog')`,'Script dialog');await cdp.textClick('.sql-script-dialog button','Run script');
    await cdp.until(`document.querySelector('[role="alertdialog"]')`,'DDL confirmation');await cdp.textClick('.danger','Run script');
    const end=Date.now()+60000;while(!await count('script.completed')&&Date.now()<end){await cdp.evaluate(`document.querySelector('.source-compile-dialog input[type=checkbox]:not(:checked)')?.click()`);if(await cdp.evaluate(`[...document.querySelectorAll('.source-compile-dialog button')].some(b=>b.textContent.trim()==='Compile this script source'&&!b.disabled)`))await cdp.textClick('.source-compile-dialog button','Compile this script source');await cdp.frame()}
    await shot('sync-script');const done=await cdp.evaluate(`window.__qa.replies.filter(r=>r.type==='script.completed').at(-1)`);assert.equal(done?.failed,0,JSON.stringify(done));await cdp.textClick('.sql-script-dialog button','Close');
    await compare();await shot('compare-after');assert.match(await text(tools+' .database-bar'),/Missing in target \(0\)|\(0\)/);const left=await text('[aria-label="Differences"]');assert.doesNotMatch(left,/BOSS|STAFF_V|HIRE/,'Everything of the source exists: '+left);await closeTool();
  });
  await check('The diagram draws the foreign key',async()=>{
    await openTool('Schema diagram');await quiet();await cdp.until(`document.querySelector('.schema-diagram svg')`,'Diagram',30000);assert.match(await text('.schema-diagram'),/BOSS/);await layout(tools);await shot('diagram');await closeTool();
  });
  await check('A file is chosen, mapped and imported into the open transaction',async()=>{
    await writeFile(path.join(directory,'staff.csv'),'\uFEFFId;Full name;Salary;Hired\r\n1;Şule Çınar;1500,50;03.02.2021\r\n2;"Ann; B";2750;17.11.2022\r\n3;Bo;abc;01.01.2023\r\n');
    await cdp.paletteCommand('Database: Import CSV or Excel into a table');await cdp.until(`document.querySelector('.import-dialog')`,'Import dialog');
    await cdp.evaluate(`setTimeout(()=>[...document.querySelectorAll('.import-dialog button')].find(b=>b.textContent==='Choose a file…').click());true`);
    execFileSync('java',['-cp','build/libs/fbsdb.jar;build/classes/java/test','fbsdb.PackagedSavePicker',pid,directory,'staff.csv','open','Import a file',''],{timeout:20000});
    await cdp.until(`document.querySelector('[aria-label="First rows of the file"]')`,'Preview',20000);assert.match(await text('[aria-label="First rows of the file"]'),/Şule Çınar.*Ann; B/s);
    await set('.import-dialog input[list="import-tables"]','STAFF');await cdp.until(`document.querySelector('[aria-label="Column mapping"]')`,'Mapping',20000);
    await set('[aria-label="Table column for Full name"]','NAME');await set('[aria-label="Table column for Hired"]','HIRED');await set('[aria-label="Date format for HIRED"]','DD.MM.YYYY');await set('[aria-label="Table column for Salary"]','SALARY');
    await cdp.evaluate(`(()=>{const row=[...document.querySelectorAll('[aria-label="Column mapping"] tbody tr')].find(r=>r.textContent.startsWith('Salary')).querySelector('input[type=checkbox]');if(!row.checked)row.click();document.querySelectorAll('[name=import-errors]')[1].click()})()`);await cdp.frame();await layout('.import-dialog');
    await cdp.textClick('.import-dialog button','Import into STAFF');await cdp.until(`window.__qa.replies.some(r=>r.type==='import.completed')`,'Imported',30000);
    const done=await cdp.evaluate(`window.__qa.replies.findLast(r=>r.type==='import.completed')`);assert.deepEqual([Number(done.inserted),Number(done.failed)],[2,1],JSON.stringify(done));await shot('import');await closeTool();
    assert.equal(await cdp.evaluate(`!!document.querySelector('[aria-label="Commit"]:not(:disabled)')`),true,'The rows wait for Commit');
  });
  await check('A result is charted',async()=>{
    await sql(`SELECT name, salary, id FROM staff ORDER BY id`);await cdp.paletteCommand('Result: Chart the result');await cdp.until(`document.querySelector('.result-chart svg path')`,'Chart');await layout('.result-chart');
    assert.equal(await cdp.evaluate(`document.querySelectorAll('.result-chart .chart-fill').length`),2);await shot('chart-small');await closeTool();
    await sql(`SELECT DATE '2024-01-01'+LEVEL day, ROUND(500+300*SIN(LEVEL/9)+LEVEL*4) sales, ROUND(400+150*COS(LEVEL/7)) returns, MOD(LEVEL,7) region FROM dual CONNECT BY LEVEL<=120`);
    await cdp.paletteCommand('Result: Chart the result');await cdp.until(`document.querySelector('.result-chart .chart-line')`,'Line chart');await cdp.evaluate(`[...document.querySelectorAll('.result-chart-series label')].find(l=>l.textContent==='RETURNS').click()`);await cdp.frame();
    await cdp.evaluate(`document.querySelector('.result-chart svg').focus()`);await cdp.key('Home');for(let i=0;i<3;i++)await cdp.key('ArrowRight');assert.match(await text('.result-chart-tip'),/SALES.*RETURNS/);await shot('chart-lines');
    await set('.result-chart-controls select','bar');await shot('chart-bars');await set('.result-chart-controls select','scatter');await set('.result-chart-controls select','1',1);await shot('chart-points');
    await cdp.evaluate(`document.documentElement.dataset.theme='light';document.querySelectorAll('[data-theme]').forEach(e=>e.dataset.theme='light')`);await set('.result-chart-controls select','0',1);await set('.result-chart-controls select','area');await shot('chart-light');await closeTool();
  });
  await check('Two results are compared',async()=>{
    await sql(`SELECT LEVEL id, 'Name '||LEVEL name, LEVEL*10 amount FROM dual CONNECT BY LEVEL<=5`);await cdp.paletteCommand('Result: Pin result');await cdp.frame();
    await sql(`SELECT LEVEL+1 id, 'Name '||(LEVEL+1) name, CASE LEVEL WHEN 2 THEN 31 ELSE (LEVEL+1)*10 END amount FROM dual CONNECT BY LEVEL<=5`);
    await cdp.paletteCommand('Result: Compare with another result');await cdp.until(`document.querySelector('.result-compare')`,'Comparison');await layout('.result-compare');await shot('result-compare');
    const shown=await text('.result-compare');assert.match(shown,/Different \(1\)/);assert.match(shown,/Only in first \(1\)/);assert.match(shown,/Only in second \(1\)/);assert.match(shown,/Same \(3\)/);await closeTool();
  });
  await check('The plan shows predicates, Oracle text and the change after an index',async()=>{
    const explain=async statement=>{const before=await count('sql.explainResult');await cdp.evaluate(`(()=>{const e=${editor};e.setValue(${JSON.stringify(statement)});e.setPosition({lineNumber:1,column:1});e.focus()})()`);await cdp.click('[aria-label="Explain plan"]');await cdp.until(`window.__qa.replies.filter(r=>r.type==='sql.explainResult').length>${before}`,'Plan',30000);await cdp.frame()};
    await explain(`SELECT * FROM staff WHERE name='x'`);await cdp.until(`document.querySelector('.explain-plan-advice')`,'Advice');assert.match(await text('.explain-plan-advice'),/Reads all of STAFF/);await shot('plan');
    await explain(`SELECT * FROM staff WHERE id=1`);await cdp.until(`[...document.querySelectorAll('.explain-plan-view button')].some(b=>b.textContent.trim()==='Changes')`,'Changes button');await cdp.textClick('.explain-plan-view button','Changes');assert.match(await text('.explain-plan-changes'),/INDEX UNIQUE SCAN/);await shot('plan-changes');
    await cdp.textClick('.explain-plan-view button','Oracle text');assert.match(await text('.explain-plan-text'),/Plan hash value/i);await shot('plan-text');
  });
  console.log(`All ${checks.length} checks passed.`);
}catch(error){await shot('failure').catch(()=>{});throw error}
finally{await writeFile(path.join(directory,'report.json'),JSON.stringify({checks},null,2));cdp.close()}
