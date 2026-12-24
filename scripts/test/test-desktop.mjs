// Runs the interface suites against the packaged JAR. Every suite gets its own application process, settings file and
// WebView2 profile, so suites run side by side. Oracle commands are blocked or answered by the test, never executed.
//   npm run test:desktop                  all suites except theme (build the JAR first)
//   npm run test:desktop -- review rules  only the named ones
import { spawn, spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync } from 'node:fs';
import { mkdir, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import { join, resolve } from 'node:path';

const suites = {
  core: { tests: ['desktop-regression'] },
  review: { tests: ['review-improvements'] },
  layout: { tests: ['result-layout'] },
  drag: { tests: ['drag-to-sql'] },
  load: { tests: ['desktop-load'] },
  // Known findings keep this audit failing until their colors are decided, so it only runs when named.
  theme: { onRequest: true, tests: ['theme'] },
  rules: { workspace: true, tests: ['project-rules', 'source-compile', 'run-configurations', 'script-source'] },
};
const PARALLEL = 3;
const LIMIT_MS = 6 * 60_000;

const jar = resolve('build/libs/fbsdb.jar');
if (!existsSync(jar)) throw new Error('Build the JAR first: gradlew.bat build');
const names = process.argv.slice(2).length ? process.argv.slice(2) : Object.keys(suites).filter(name => !suites[name].onRequest);
for (const name of names) if (!suites[name]) throw new Error(`Unknown suite ${name}. Choose from ${Object.keys(suites).join(', ')}.`);

const stamp = new Date().toISOString().replace(/[-:]/g, '').replace('T', '-').slice(0, 15);
const run = resolve('.artifacts/desktop-regression', `${stamp}-${randomBytes(4).toString('hex')}`);

const freePort = () => new Promise((done, fail) => {
  const server = createServer().on('error', fail);
  server.listen(0, '127.0.0.1', () => { const { port } = server.address(); server.close(() => done(port)); });
});

async function runSuite(name) {
  const { workspace, tests } = suites[name], directory = join(run, name), files = join(directory, 'files');
  await mkdir(files, { recursive: true });
  const settings = join(directory, 'settings.json');
  await writeFile(settings, JSON.stringify(workspace ? { fbsdbSettingsVersion: 2, lastWorkspace: files } : { fbsdbSettingsVersion: 2 }));
  const port = await freePort(), started = Date.now();
  // The window is shown: a hidden one gets almost no animation frames, and the editor places its caret in one.
  // The flags keep frames coming while the windows cover each other.
  const app = spawn('javaw', [
    `-Dorg.eclipse.swt.browser.EdgeDataDir=${join(directory, 'webview-profile')}`,
    `-Dorg.eclipse.swt.browser.EdgeArgs=--remote-debugging-port=${port} --disable-backgrounding-occluded-windows --disable-features=CalculateNativeWinOcclusion`, '-jar', jar,
  ], { env: { ...process.env, FBSDB_JAVA_SETTINGS_PATH: settings, FBSDB_LOG_PATH: join(directory, 'logs') }, stdio: 'ignore' });
  let output = '', passed = true;
  try {
    for (let i = 0; i < 300 && !await fetch(`http://127.0.0.1:${port}/json/version`).then(reply => reply.ok, () => false); i++) await new Promise(done => setTimeout(done, 100));
    for (const test of tests) {
      const code = await new Promise(done => {
        const child = spawn(process.execPath, [`tests/${test}-native.mjs`, `http://127.0.0.1:${port}`, directory], { windowsHide: true });
        const timer = setTimeout(() => { output += `\n${test} exceeded ${LIMIT_MS / 60_000} minutes.\n`; child.kill(); }, LIMIT_MS);
        for (const stream of [child.stdout, child.stderr]) stream.on('data', data => { output += data; });
        child.on('close', value => { clearTimeout(timer); done(value); });
      });
      if (code !== 0) { passed = false; break; }
    }
  } finally {
    if (app.exitCode === null) await new Promise(done => { app.once('close', done); app.kill(); });
  }
  console.log(`== ${name}: ${passed ? 'passed' : 'FAILED'} in ${Math.round((Date.now() - started) / 1000)} s\n${output.trim()}\n`);
  return passed;
}

const queue = [...names], failed = [];
try {
  await Promise.all(Array.from({ length: PARALLEL }, async () => {
    for (let name = queue.shift(); name; name = queue.shift()) if (!await runSuite(name)) failed.push(name);
  }));
  console.log(failed.length ? `Failed suites: ${failed.join(', ')}. Reports: ${run}` : `All ${names.length} suites passed. Reports: ${run}`);
} finally {
  // Old runs only: this run is among the newest kept.
  spawnSync(process.execPath, ['scripts/test/clean-test-output.mjs', '--apply'], { stdio: 'inherit' });
}
if (failed.length) process.exitCode = 1;
