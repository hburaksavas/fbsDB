// Opens the menus and tooltips of the packaged application with a real pointer at several interface scales and checks
// that each one appears next to what was pointed at and inside the window. No Oracle command is forwarded.
import assert from 'node:assert/strict';
import {writeFile} from 'node:fs/promises';
import path from 'node:path';
import {connectNativePage,onHostReady} from './nativeCdp.mjs';
import {nativeUxFixture} from './nativeUxFixture.mjs';

const [endpoint,root]=process.argv.slice(2),cdp=await connectNativePage(endpoint),checks=[],failures=[];
const editor='window.monaco?.editor.getEditors().find(e=>document.contains(e.getDomNode()))',quote=JSON.stringify;
const width=1360,height=820;
const mouse=(type,x,y,extra={})=>cdp.call('Input.dispatchMouseEvent',{type,x,y,...extra});
const rect=selector=>cdp.evaluate(`(()=>{const e=[...document.querySelectorAll(${quote(selector)})].find(e=>e.getBoundingClientRect().width>0);if(!e)return null;const r=e.getBoundingClientRect();return {left:r.left,top:r.top,right:r.right,bottom:r.bottom}})()`);
const pause=ms=>new Promise(done=>setTimeout(done,ms));
async function click(x,y,button='left'){await mouse('mouseMoved',x,y);await mouse('mousePressed',x,y,{button,clickCount:1});await mouse('mouseReleased',x,y,{button,clickCount:1});await cdp.frame()}
async function dismiss(){await cdp.key('Escape');await mouse('mouseMoved',width/2,3);await cdp.frame()}
async function shot(name){const {data}=await cdp.call('Page.captureScreenshot',{format:'png'});await writeFile(path.join(root,name+'.png'),Buffer.from(data,'base64'))}

function near(point,box,slack){
  const dx=Math.max(box.left-point.right,point.left-box.right,0),dy=Math.max(box.top-point.bottom,point.top-box.bottom,0);
  return dx<=slack&&dy<=slack;
}
async function popup(name,scale,anchor,selector,{slack=14,corner=false}={}){
  await cdp.until(`[...document.querySelectorAll(${quote(selector)})].some(e=>e.getBoundingClientRect().width>0)`,name,4000).catch(()=>{});
  const box=await rect(selector),entry={name,scale,anchor,box};checks.push(entry);
  const problem=!box?'did not open':box.left<0||box.top<0||box.right>width+1||box.bottom>height+1?'leaves the window'
    :!near(anchor,box,slack)?'is away from its control'
    :corner&&Math.min(Math.abs(box.left-anchor.left),Math.abs(box.right-anchor.left))>3?'does not start at the pointer':'';
  if(problem){entry.problem=problem;entry.events=await cdp.evaluate('window.__trail');console.log('Last events',name,'\n  '+(entry.events||[]).join('\n  '));failures.push(`${name} at ${scale*100}%: ${problem} ${quote({anchor,box})}`);await shot(`failed-${name.replace(/\W+/g,'-')}-${scale*100}`)}
  console.log(problem?'FAIL':'PASS',name,`${scale*100}%`);
}
const at=(x,y)=>({left:x,right:x,top:y,bottom:y});
async function context(name,scale,target,selector,{dx=8,dy=8}={}){
  const r=await rect(target);if(!r){failures.push(`${name}: ${target} is missing`);return}
  const x=r.left+Math.min(dx*scale,(r.right-r.left)/2),y=r.top+Math.min(dy*scale,(r.bottom-r.top)/2);
  await click(x,y,'right');await popup(name,scale,at(x,y),selector,{slack:3,corner:true});await dismiss();
}
async function button(name,scale,target,selector){
  const r=await rect(target);if(!r){failures.push(`${name}: ${target} is missing`);return}
  await click((r.left+r.right)/2,(r.top+r.bottom)/2);await popup(name,scale,r,selector);await dismiss();
}
// Windows reports the real cursor now and then, which ends the simulated hover: hover again then.
async function hover(name,x,y,settle){
  for(let attempt=1;;attempt++){
    await cdp.evaluate(`window.__pointer=null;window.__watch??=['pointermove','pointerover','pointerout'].map(type=>addEventListener(type,e=>{window.__pointer=[e.clientX,e.clientY]},true))`);
    await mouse('mouseMoved',x-2,y);await pause(60);await mouse('mouseMoved',x,y);await settle();
    const last=await cdp.evaluate('window.__pointer');
    if(!last||Math.hypot(last[0]-x,last[1]-y)<=3||attempt===4)return;
    console.log('RETRY',name,'the real cursor is at',last.join());await mouse('mouseMoved',width/2,3);await cdp.frame();
  }
}
async function tooltip(name,scale,target){
  const r=await rect(target);if(!r){failures.push(`${name}: ${target} is missing`);return}
  await hover(name,(r.left+r.right)/2,(r.top+r.bottom)/2,()=>pause(600));
  await popup(name,scale,r,'.app-tooltip');await mouse('mouseMoved',width/2,3);await cdp.frame();
}

let installed;
try{
  await cdp.call('Emulation.setDeviceMetricsOverride',{width,height,deviceScaleFactor:1,mobile:false});
  installed=await cdp.call('Page.addScriptToEvaluateOnNewDocument',{source:onHostReady(nativeUxFixture)});await cdp.call('Page.reload');
  await cdp.until(`window.__uxFixture && ${editor} && document.querySelector('.app-status')?.textContent.includes('UX fixture')`,'Fixture ready',60000);
  await cdp.evaluate(`window.__uxFixture.emit({type:'connection.connected',tabId:'tab-1',profile:{id:'UX_DEV',name:'UX Development',env:'DEV'},serverVersion:'23'})`);
  await cdp.until(`document.querySelector('.connection-control-summary')?.textContent.includes('DEV_PDB')`);
  await cdp.evaluate(`${editor}.setValue('SELECT * FROM example');${editor}.focus()`);await cdp.key('Enter',2);
  await cdp.until(`window.__uxFixture.commands.some(c=>c.command==='sql.execute')`);
  await cdp.evaluate(`(()=>{const request=window.__uxFixture.commands.find(c=>c.command==='sql.execute');const columns=Array.from({length:12},(_,i)=>({name:'COLUMN_'+i,type:'NUMBER'})),rows=Array.from({length:200},(_,r)=>columns.map((_,c)=>String(r*100+c)));window.__uxFixture.emit({type:'sql.result',tabId:request.tabId,requestId:request.id,resultId:'popups',columns,rows,returnedRows:200,rowsAffected:null,elapsedMs:12,hasMore:false,transactionPending:false,output:[]})})()`);
  await cdp.until(`document.querySelector('[data-cell="0:0"]')`);
  // What closes a popup is only visible in the events before it: a failure reports the last ones.
  await cdp.evaluate(`(()=>{const trail=window.__trail=[],add=(...text)=>{trail.push([new Date().toISOString().slice(17,23),...text].join(' '));if(trail.length>30)trail.shift()};for(const type of ['pointerover','pointerout','pointerdown','focusin','focusout','scroll'])window.addEventListener(type,e=>add(type,e.clientX??'',e.clientY??'',e.target?.getAttribute?.('class')||e.target?.nodeName||'window'),true);for(const type of ['blur','focus','resize'])window.addEventListener(type,e=>e.target===window&&add('window',type));new MutationObserver(list=>{for(const item of list)for(const [kind,nodes] of [['shown',item.addedNodes],['removed',item.removedNodes]])for(const node of nodes)if(node.matches?.('.app-tooltip')||node.querySelector?.('.app-tooltip'))add('tooltip',kind)}).observe(document.body,{childList:true,subtree:true})})()`);
  for(const scale of [1,1.25,0.8]){
    await cdp.evaluate(`window.fbsdbJavaHost.postMessage(${quote(JSON.stringify({type:'command',command:'ui.setZoom',id:'zoom-'+scale,tabId:'tab-1',payload:{factor:scale}}))})`);await cdp.frame();
    await context('Cell menu',scale,'[data-cell="1:1"]','.result-context-menu');
    await context('Cell menu at the right',scale,'[data-cell="0:4"]','.result-context-menu');
    await context('Column menu',scale,'th[data-column-index="2"]','.column-actions-menu');
    await context('Editor menu',scale,'.monaco-editor .view-lines','.editor-context-menu',{dx:60});
    await context('Tab menu',scale,'.file-tab [role="tab"]','[aria-label="Tab actions"]');
    await context('Connection menu',scale,'.connection-tree [role="treeitem"], .connection-tree button','.connection-context-menu');
    await context('Workspace menu',scale,'.workspace-tree-root, .workspace-tree','.workspace-actions-menu, .workspace-context-menu');
    await context('Panel menu',scale,'.dock-group-header','.dock-actions-menu');
    await button('New query menu',scale,'[aria-label="New SQL file options"]','.new-query-menu');
    await button('Result filters',scale,'.results-tool[aria-label="Filters"]','.result-hover-popover');
    await button('Result overflow',scale,'.results-tool[aria-label="More result actions"]','.result-overflow-menu');
    for(const [name,target] of [['Result tool tooltip','.results-tool[aria-label="Filters"]'],['Run tooltip','.commandbar .run-button'],['Status bar tooltip','.footer-workspace span'],['Explorer tooltip','.dock-side [data-app-tooltip]'],['Collapse tooltip','.result-panel-collapse']])await tooltip(name,scale,target);
    const tab=await rect('.file-tab [role="tab"]');await hover('Tab preview',(tab.left+tab.right)/2,(tab.top+tab.bottom)/2,()=>pause(900));
    await popup('Tab preview',scale,tab,'.tab-source-preview');await mouse('mouseMoved',width/2,3);
    await cdp.evaluate(`(()=>{const e=${editor};e.setValue('SEL');e.setPosition({lineNumber:1,column:4});e.focus();e.trigger('test','editor.action.triggerSuggest',{})})()`);
    await cdp.until(`document.querySelector('.suggest-widget.visible')`,'Suggestions',8000).catch(()=>{});
    const lines=await rect('.monaco-editor .view-line');await popup('Editor suggestions',scale,{...lines,right:lines.left+40*scale},'.suggest-widget.visible',{slack:30*scale});await shot('suggest-'+scale*100);await dismiss();
    await cdp.evaluate(`(()=>{const e=${editor};window.monaco.editor.setModelMarkers(e.getModel(),'popup-test',[{startLineNumber:1,endLineNumber:1,startColumn:1,endColumn:4,message:'Popup test',severity:8}]);})()`);
    await hover('Editor hover',lines.left+14*scale,(lines.top+lines.bottom)/2,()=>cdp.until(`document.querySelector('.monaco-hover:not(.hidden)')?.textContent.includes('Popup test')`,'Editor hover',4000).catch(()=>{}));
    await popup('Editor hover',scale,{...lines,right:lines.left+40*scale},'.monaco-resizable-hover, .monaco-hover:not(.hidden)',{slack:12*scale});await shot('hover-'+scale*100);await dismiss();
    const cell=await rect('[data-cell="1:1"]');await click(cell.left+8,cell.top+8,'right');await shot('cell-menu-'+scale*100);await dismiss();
  }
  await click(300,3);
  assert.equal(await cdp.evaluate(`document.body.innerText.includes('Aggregates require')||/Selection: \\d+ cells/.test(document.body.innerText)`),false);
  assert.deepEqual(failures,[],failures.join('\n'));
}finally{
  await writeFile(path.join(root,'popup-placement.json'),JSON.stringify(checks,null,2));
  if(installed)await cdp.call('Page.removeScriptToEvaluateOnNewDocument',{identifier:installed.identifier}).catch(()=>{});
  await cdp.call('Emulation.clearDeviceMetricsOverride').catch(()=>{});cdp.close();
}
