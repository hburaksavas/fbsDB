import assert from 'node:assert/strict';
import {chromium} from 'playwright';
import {createServer} from 'vite';
import {productionStyles} from './productionStyles.mjs';

const server = await createServer({
  configFile: false,
  cacheDir: 'node_modules/.vite-result-layout',
  esbuild: {jsx: 'automatic'},
  optimizeDeps: {include: ['react/jsx-dev-runtime'], entries: ['tests/resultLayout.jsx']},
  server: {host: '127.0.0.1', open: false}
});
let browser;
try {
  await server.listen();
  browser = await chromium.launch(process.platform === 'win32' ? {channel:'msedge'} : {});
  const page = await browser.newPage();
  page.setDefaultTimeout(10000);
  // The first visit waits for Vite to prebundle dependencies, which is slow on a busy machine.
  page.setDefaultNavigationTimeout(60000);
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.route('**/layout.html', async route => route.fulfill({
    contentType:'text/html',
    body:await server.transformIndexHtml('/layout.html', `<!doctype html>
      <div id="root"></div>
      <script type="module" src="/tests/resultLayout.jsx"></script>`)
  }));
  await page.goto(server.resolvedUrls.local[0]+'layout.html');
  await page.addStyleTag({content:productionStyles()});
  const grid = page.locator('.grid-wrap');
  await grid.waitFor({state:'attached'});
  for (const [width,height,zoom,percent] of [[1280,650,1,34],[760,560,1,34],[680,500,1.25,15],[480,460,1.25,34],[1400,900,1,55]]) {
    await page.setViewportSize({width,height});
    await page.evaluate(({zoom,percent})=>{
      document.documentElement.style.zoom=zoom;
      document.documentElement.style.setProperty('--results-height', percent+'%');
    },{zoom,percent});
    await grid.evaluate(el => el.scrollTo(0,0));
    await grid.locator('[data-cell="0:0"]').waitFor();
    await grid.focus();
    await grid.press('Control+a');
    await page.locator('.result-selection-stats').waitFor();
    const available = await grid.evaluate(el => el.clientHeight - el.querySelector('thead').offsetHeight);
    assert.ok(available >= 52, width + 'px: only ' + available + 'px for data');
    await grid.evaluate(el => {
      el.scrollTop = el.scrollHeight;
      el.scrollLeft = el.scrollWidth;
    });
    const last = grid.locator('[data-cell="999:23"]');
    await last.waitFor();
    assert.equal(await last.textContent(), '99923');
    await page.locator('.result-panel').evaluate(el => { el.scrollTop = el.scrollHeight });
    assert.ok(await last.evaluate(cell => {
      const box = cell.getBoundingClientRect();
      const head = cell.closest('table').querySelector('thead th:last-child').getBoundingClientRect();
      return box.top >= head.bottom - 1 && box.bottom <= innerHeight + 1 &&
        box.right <= innerWidth + 1 && Math.abs(head.right - box.right) < 1 &&
        cell.contains(document.elementFromPoint(box.right - 3, box.bottom - 3));
    }), width + 'px: last cell obscured or misaligned');
    await grid.press('Shift+Enter');
    await page.locator('.result-inspector.open').waitFor();
    assert.ok(await grid.evaluate(el => el.clientWidth >= 147), 'inspector covers the data column');
    await page.getByRole('button',{name:'Close inspector',exact:true}).first().click();
    console.log(width, height, zoom, percent, 'passed');
    await grid.press('Escape');
  }
  assert.deepEqual(errors, []);
} finally {
  await browser?.close();
  await server.close();
}
