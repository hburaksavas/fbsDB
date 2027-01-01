// Enter in the connection picker: it must open the typed profile however early it is pressed. Stops at the sign-in window; Oracle is never contacted.
import assert from 'node:assert/strict';
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { connectNativePage, onHostReady } from './nativeCdp.mjs';

const [endpoint, root] = process.argv.slice(2);
const profile = (id, env) => ({ id, name: id, method: 'basic', host: '127.0.0.1', port: '1', service: 'NONE', targetType: 'service', env, user: '', groups: [], available: true });
const profiles = [profile('ALPHA', 'PROD'), profile('BETA_ONE', 'TEST'), profile('BETA_TWO', 'DEV')];
const picker = `document.querySelector('[aria-label="Change connection"]')`;
const selected = `${picker}?.querySelector('.connection-row.selected .connection-select')?.getAttribute('aria-label')`;
const cdp = await connectNativePage(endpoint);
const checks = [];
let failure;
async function check(name, run) { await run(); checks.push(name); console.log('PASS ' + name); }
// The list of saved connections can be held back, as it is when the application has just started.
await cdp.call('Page.addScriptToEvaluateOnNewDocument', { source: onHostReady(`
  window.__hold=sessionStorage.getItem('holdProfiles')==='1';window.__held=[];
  const add=host.addEventListener.bind(host);
  host.addEventListener=(name,listener)=>add(name,event=>{
    if(event.data?.type!=='connection.profiles')return listener(event);
    const show=()=>listener({data:{...event.data,profiles:${JSON.stringify(profiles)},organization:undefined}});
    if(window.__hold)window.__held.push(show);else show();
  });
  window.__release=()=>{window.__hold=false;window.__held.splice(0).forEach(show=>show())};
`) });
async function start(hold) {
  await cdp.evaluate(`sessionStorage.setItem('holdProfiles',${hold ? "'1'" : "'0'"});localStorage.setItem('fbsdb.onboardingSeen','true')`);
  await cdp.evaluate('window.__old=true');
  await cdp.call('Page.reload');
  await cdp.until(`!window.__old&&document.querySelector('.connection-control')`, 'Workbench', 45000);
  await cdp.until(hold ? 'window.__held.length>0' : `document.body.textContent.includes('BETA_ONE')`, 'Saved connections answered', 20000);
}
async function open() { await cdp.click('.connection-control'); await cdp.until(picker, 'Connection picker'); }
const type = text => `(()=>{const input=${picker}.querySelector('.picker-search input');input.focus();Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(input,${JSON.stringify(text)});input.dispatchEvent(new Event('input',{bubbles:true}));return input})()`;
const press = key => `document.activeElement.dispatchEvent(new KeyboardEvent('keydown',{key:'${key}',bubbles:true,cancelable:true}))`;
const signIn = name => cdp.until(`document.querySelector('[aria-label="Connect to Oracle"] h2')?.textContent==='Connect to ${name}'`, `Sign-in window for ${name}`, 4000);
// A window listens for Escape only once its effects ran, a moment after its text is there; by then it holds the focus.
const cancel = async () => { await cdp.until(`document.activeElement?.closest('.modal-backdrop')`, 'Window holds the focus'); await cdp.key('Escape'); await cdp.until(`!document.querySelector('.modal-backdrop')`, 'Window closed'); };
try {
  await start(false);
  await check('typing and Enter without a pause opens the typed profile', async () => {
    for (let i = 0; i < 10; i++) {
      await open();
      await Promise.all([cdp.evaluate(`${type('beta')};true`), cdp.evaluate(`${press('Enter')};true`)]);
      await signIn('BETA_ONE'); await cancel();
    }
  });
  await check('arrow keys pick another match, and new text starts again at its first match', async () => {
    await open();
    await cdp.evaluate(`${type('beta')};true`); await cdp.key('ArrowDown');
    assert.equal(await cdp.evaluate(selected), 'BETA_TWO · DEV');
    await cdp.evaluate(`${type('bet')};true`); await cdp.frame();
    assert.equal(await cdp.evaluate(selected), 'BETA_ONE · TEST');
    await cdp.key('ArrowDown'); await cdp.key('Enter');
    await signIn('BETA_TWO'); await cancel();
  });
  await start(true);
  await check('Enter pressed before the saved connections arrive opens the profile when they do', async () => {
    await open();
    await cdp.evaluate(`${type('beta')};true`); await cdp.key('Enter');
    assert.match(await cdp.evaluate(`${picker}.querySelector('.picker-body').textContent`), /Loading/);
    await cdp.evaluate('window.__release();true');
    await signIn('BETA_ONE'); await cancel();
  });
  await start(true);
  await check('an early Enter is dropped when the text changes after it, and does nothing without text', async () => {
    await open();
    await cdp.evaluate(`${type('beta')};true`); await cdp.key('Enter');
    await cdp.evaluate(`${type('alp')};true`);
    await cdp.evaluate('window.__release();true');
    await cdp.until(`${selected}==='ALPHA · PROD'`, 'List shown');
    await new Promise(done => setTimeout(done, 300));
    assert.ok(await cdp.evaluate(`!!${picker}`), 'The picker connected to a profile nobody confirmed.');
    await cancel(); await start(true); await open(); await cdp.key('Enter');
    await cdp.evaluate('window.__release();true');
    await cdp.until(`${selected}==='ALPHA · PROD'`, 'List shown');
    await new Promise(done => setTimeout(done, 300));
    assert.ok(await cdp.evaluate(`!!${picker}`), 'Enter without a search connected by itself.');
  });
} catch (error) {
  failure = error;
  const shot = await cdp.call('Page.captureScreenshot', { format: 'png' }).catch(() => null);
  if (shot) await writeFile(path.join(root, 'connection-picker-failure.png'), Buffer.from(shot.data, 'base64'));
  console.error(error.message);
}
await writeFile(path.join(root, 'connection-picker-report.json'), JSON.stringify({ status: failure ? 'failed' : 'passed', checks, error: failure?.message }, null, 2));
cdp.close();
process.exit(failure ? 1 : 0);
