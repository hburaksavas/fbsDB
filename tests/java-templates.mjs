import assert from 'node:assert/strict';
import {mkdir,readFile,readdir,writeFile} from 'node:fs/promises';
import {spawnSync} from 'node:child_process';
import path from 'node:path';
import {connectNativePage} from './nativeCdp.mjs';

const [endpoint,directory,pid]=process.argv.slice(2);
const parent=path.join(directory,'Şablonlar');
await mkdir(parent);
const cdp=await connectNativePage(endpoint,45000,()=>true,'http://127.0.0.1:');
const checks=[];
try {
  await cdp.until(`window.fbsdbJavaHost && document.querySelector('.welcome-template-grid')`,'Welcome hub',45000);
  await cdp.evaluate(`window.templateEvents=[];window.fbsdbJavaHost.addEventListener('message',e=>window.templateEvents.push(e.data.type));true`);
  for(const [template,name,file] of [
    ['Oracle package project','Paket','packages/example_api.pks'],
    ['Migration project','Geçiş','migrations/V001__initial.sql'],
    ['Empty workspace','Boş',null]
  ]){
    if(checks.length)await cdp.click('[aria-label="Getting started"]');
    const button=`[aria-label="Create ${template}"]`;
    await cdp.until(`document.querySelector('${button}')`,'Template button');
    await cdp.click(button);
    const result=spawnSync('java',['-cp','build/libs/fbsdb.jar;build/classes/java/test','fbsdb.PackagedTemplateDialogs',pid,parent,name],{encoding:'utf8',timeout:45000});
    assert.equal(result.status,0,result.error?.message||result.stderr);
    const target=path.join(parent,name);
    await cdp.until(`document.querySelector('.footer-workspace span')?.dataset.appTooltip===${JSON.stringify(target)}`,'Active workspace '+name);
    assert.equal(await cdp.evaluate(`document.querySelector('.footer-workspace span').textContent`),name);
    const settings=JSON.parse(await readFile(path.join(directory,'settings.json'),'utf8'));
    assert.equal(settings.lastWorkspace,target);
    assert.equal(settings.recentWorkspaces[0],target);
    if(file)assert.ok((await readFile(path.join(target,file),'utf8')).length);
    else assert.deepEqual(await readdir(target),[]);
    assert.deepEqual(await cdp.evaluate(`window.templateEvents.filter(t=>/^(sql\\.|connection\\.connected|host\\.error|workspace\\.error)/.test(t))`),[]);
    checks.push(template);
    console.log('PASS Welcome hub '+template);
  }
  await writeFile(path.join(directory,'report.json'),JSON.stringify({status:'passed',checks},null,2));
} catch(error) {
  console.error(directory,await cdp.evaluate(`({footer:document.querySelector('.footer-workspace span')?.outerHTML,events:window.templateEvents})`));
  throw error;
} finally {cdp.close();}
