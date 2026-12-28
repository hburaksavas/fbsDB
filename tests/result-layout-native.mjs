import assert from 'node:assert/strict';
import {writeFile} from 'node:fs/promises';
import path from 'node:path';
import {connectNativePage,onHostReady} from './nativeCdp.mjs';
import {nativeUxFixture} from './nativeUxFixture.mjs';

const [endpoint, root] = process.argv.slice(2);
const cdp = await connectNativePage(endpoint);
const editor = 'window.monaco?.editor.getEditors().find(e=>document.contains(e.getDomNode()))';
const checks = [];
let installed;
try {
  await cdp.until(`location.hostname==='127.0.0.1' && document.getElementById('root') && document.readyState !== 'loading'`, 'Initial native navigation', 45000);
  installed = await cdp.call('Page.addScriptToEvaluateOnNewDocument', {source:onHostReady(nativeUxFixture)});
  await cdp.call('Page.reload');
  await cdp.until(`window.__uxFixture && ${editor} && document.querySelector('.app-status')?.textContent.includes('UX fixture')`, 'Fixture ready', 60000);
  await cdp.evaluate(`window.__uxFixture.emit({type:'connection.connected',tabId:'tab-1',profile:{id:'UX_DEV',name:'UX Development',env:'DEV'},serverVersion:'23'})`);
  await cdp.until(`document.querySelector('.connection-control-summary')?.textContent.includes('DEV_PDB')`);
  await cdp.evaluate(`${editor}.setValue('SELECT * FROM example');${editor}.focus()`);
  await cdp.key('Enter',2);
  await cdp.until("window.__uxFixture.commands.some(c=>c.command==='sql.execute')");
  await cdp.evaluate(`(()=>{
    const request=window.__uxFixture.commands.find(c=>c.command==='sql.execute');
    const columns=Array.from({length:24},(_,i)=>({name:'COLUMN_'+i,type:'NUMBER'}));
    const rows=Array.from({length:1000},(_,r)=>columns.map((_,c)=>String(r*100+c)));
    window.__uxFixture.emit({type:'sql.result',tabId:request.tabId,requestId:request.id,resultId:'layout',columns,rows,returnedRows:rows.length,rowsAffected:null,elapsedMs:12,hasMore:false,transactionPending:false,output:[]});
  })()`);
  const grid = "document.querySelector('.result-panel .grid-wrap')";
  await cdp.until(grid);
  for (const [width,height,zoom,percent] of [[1280,650,1,34],[760,560,1,34],[680,500,1.25,15],[480,460,1.25,34],[1400,900,1,55]]) {
    await cdp.call('Emulation.setDeviceMetricsOverride',{width,height,deviceScaleFactor:1,mobile:false});
    await cdp.evaluate(`document.documentElement.style.zoom=${zoom};document.querySelector('.desktop-shell').style.setProperty('--results-height','${percent}%');${grid}.scrollTo(0,0);${grid}.focus()`);
    await cdp.until(`${grid}.querySelector('[data-cell="0:0"]')`);
    await cdp.key('a',2);
    await cdp.until(`${grid}.querySelectorAll('.selected-cell').length>1`);
    await cdp.evaluate(`(()=>{const g=${grid};g.scrollTo(g.scrollWidth,g.scrollHeight);const p=g.closest('.result-panel');p.scrollTop=p.scrollHeight})()`);
    await cdp.until(`${grid}.querySelector('[data-cell="999:23"]')`);
    await cdp.frame();
    const result = await cdp.evaluate(`(()=>{
      const g=${grid}, cell=g.querySelector('[data-cell="999:23"]'), box=cell.getBoundingClientRect();
      const head=g.querySelector('thead th:last-child').getBoundingClientRect();
      return {value:cell.textContent,available:g.clientHeight-g.querySelector('thead').offsetHeight,
        aligned:Math.abs(head.right-box.right)<1,visible:box.top>=head.bottom-1 && cell.contains(document.elementFromPoint(box.right-3,box.bottom-3)),
        panel:g.closest('.result-panel').clientHeight,gridWidth:g.clientWidth};
    })()`);
    await cdp.key('Enter',8);
    await cdp.until("document.querySelector('.result-inspector.open')");
    result.inspectorWidthRemaining=await cdp.evaluate(grid+'.clientWidth');
    await cdp.click('[aria-label="Close inspector"]');
    await cdp.key('Escape');
    checks.push({width,height,zoom,percent,...result});
    console.log(checks.at(-1));
  }
  assert.ok(checks.every(c=>c.value.replace(/[.,\s]/g,'')==='99923' && c.available>=52 && c.aligned && c.visible && c.inspectorWidthRemaining>=147));
} catch (error) {
  console.error(await cdp.evaluate("({editor:!!window.monaco,fixture:!!window.__uxFixture,commands:window.__uxFixture?.commands.slice(-6).map(c=>c.command),text:document.body.innerText.slice(-500)})"));
  throw error;
} finally {
  await writeFile(path.join(root,'result-layout-report.json'),JSON.stringify(checks,null,2));
  await cdp.call('Emulation.clearDeviceMetricsOverride');
  if(installed) await cdp.call('Page.removeScriptToEvaluateOnNewDocument',installed);
  cdp.close();
}
