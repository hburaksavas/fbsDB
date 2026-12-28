import assert from 'node:assert/strict';
import { chromium } from 'playwright';
import { createServer } from 'vite';
import { monacoDompurify } from '../scripts/build/monaco-dompurify.mjs';
import { lightweightEditorOptions, largeFilePolicy } from '../src/largeFilePolicy.js';

const server = await createServer({ configFile: false, plugins: [monacoDompurify()], cacheDir: 'node_modules/.vite-sql-highlighting', esbuild: { jsx: 'automatic' }, worker: { format: 'es' },
  optimizeDeps: { entries: ['tests/sqlHighlighting.js'], exclude: ['monaco-editor'], include: ['@monaco-editor/react', 'react', 'dompurify'] }, server: { host: '127.0.0.1', open: false, hmr: false } });
const unit = number => `-- Routine ${number}: it's fine
PROCEDURE p_${number}(p_id IN NUMBER, p_out OUT NOCOPY VARCHAR2) IS
  v_sql VARCHAR2(4000) := q'[SELECT 'it''s', name FROM t WHERE x = 'don't' /* no comment */ -- neither]';
  v_two CLOB := q'{first line isn't the end
    second } line -- still text
  third}'; v_three NVARCHAR2(9) := nq'!don't!'; v_four VARCHAR2(9) := Q'<it's>' || q'(a)b')';
BEGIN
  /* block isn't
     closed here ' */
  IF v_list(p_id) = 'O''Brien' THEN "Mixed ' Name" := N'x'; ELSIF REGEXP_LIKE(v_sql, '^[a-z''-]+$') THEN v$x := q's'; END IF;
  FOR i IN 1..10 LOOP NULL; END LOOP;
END p_${number};
`.replace("q's'", "q'sit'ss'");
const file = size => { let text = 'CREATE OR REPLACE PACKAGE BODY big IS\n'; for (let number = 1; text.length < size; number++) text += unit(number); return text + 'END big;\n/\n'; };
let browser;
try {
  await server.listen();
  browser = await chromium.launch(process.platform === 'win32' ? { channel: 'msedge' } : {});
  const page = await browser.newPage({ viewport: { width: 1200, height: 700 } }), errors = [];
  page.setDefaultTimeout(60000); page.on('pageerror', error => errors.push(error.message));
  await page.route('**/highlighting.html', async route => route.fulfill({ contentType: 'text/html',
    body: await server.transformIndexHtml('/highlighting.html', '<!doctype html><div id="editor" style="width:1100px;height:600px"></div><script type="module" src="/tests/sqlHighlighting.js"></script>') }));
  await page.goto(`${server.resolvedUrls.local[0]}highlighting.html`); await page.waitForFunction(() => window.ready);
  const failures = [];
  const wrong = await page.evaluate(source => window.differences(source), file(3000));
  if (wrong.length) failures.push(`${wrong.length} wrongly coloured lines, first: ${wrong.slice(0, 5).join('\n')}`);
  const types = Object.fromEntries(await page.evaluate(() => window.wordTypes('LOOP ELSIF PACKAGE NUMBER sysdate NVL my_name end$x case_id')));
  for (const word of ['LOOP', 'ELSIF', 'PACKAGE', 'NUMBER', 'sysdate']) if (!types[word]?.startsWith('keyword')) failures.push(`${word} is ${types[word]}`);
  for (const word of ['my_name', 'end$x', 'case_id']) if (types[word] !== 'identifier.sql') failures.push(`${word} is ${types[word]}`);
  for (const size of [150_000, 600_000, 3_000_000]) {
    const source = file(size), result = await page.evaluate(([text, options]) => window.openAt(text, options), [source, lightweightEditorOptions(largeFilePolicy(source))]);
    console.log(`${Math.round(size / 1000)} KB: ${result.first ? 'right at once' : 'corrected later'}, settled after ${result.after} ms`);
    if (!result.settled) failures.push(`${size}: the end of the file keeps wrong colours\n${result.sample}`);
  }
  const long = `BEGIN x := '${'a'.repeat(5000)}'; /* ${'b'.repeat(5000)}\n still a comment */ NULL; END;\n`, text = long + file(600_000);
  const options = lightweightEditorOptions(largeFilePolicy(text));
  if (options.maxTokenizationLineLength <= 5000) failures.push('long lines in large files lose their colours');
  const hover = await page.evaluate(() => window.hoverHtml('**bold** [docs](https://docs.oracle.com/) `code` <img src=x onerror="window.hacked=1"><script>window.hacked=1</script>'));
  if (!/<strong>bold<\/strong>/.test(hover.html) || !/docs\.oracle\.com/.test(hover.html) || /onerror=|<script/i.test(hover.html) || hover.hacked) failures.push(`hover text: ${JSON.stringify(hover)}`);
  assert.deepEqual(errors, []); assert.deepEqual(failures, []);
  console.log('SQL highlighting passed.');
} finally { await browser?.close(); await server.close(); }
