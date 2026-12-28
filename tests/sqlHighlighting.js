// Page side of sql-highlighting.ui.mjs: compares Monaco's colours with the application's own Oracle lexer.
import '../src/monacoEditor.js';
import { lexOracle } from '../src/oracleLexer.js';

const monaco = window.monaco;
const kindOf = type => type.startsWith('comment') ? 'comment' : type.startsWith('string') ? 'string' : 'code';
window.differences = async source => {
  await monaco.editor.colorize('SELECT 1', 'sql', {});
  const lines = source.split('\n'), tokens = monaco.editor.tokenize(source, 'sql'), expected = new Uint8Array(source.length);
  for (const token of lexOracle(source)) if (['comment', 'string'].includes(token.kind)) expected.fill(token.kind === 'comment' ? 1 : 2, token.start, token.end);
  const wrong = []; let offset = 0;
  lines.forEach((line, row) => {
    for (let at = 0, index = 0; at < line.length; at++) {
      while (tokens[row][index + 1]?.offset <= at) index++;
      if (/\s/.test(line[at])) continue;
      const kind = kindOf(tokens[row][index].type), wanted = ['code', 'comment', 'string'][expected[offset + at]];
      if (kind !== wanted) { wrong.push(`${row + 1}:${at + 1} ${kind} instead of ${wanted}: ${line.slice(0, 80)}`); break; }
    }
    offset += line.length + 1;
  });
  return wrong;
};
window.wordTypes = source => monaco.editor.tokenize(source, 'sql')[0].map(token => [source.slice(token.offset).match(/^\S*/)[0], token.type]);
// Opens the text like the application does and returns the colours that are on screen after a jump to the last line.
window.openAt = async (source, options) => {
  const node = document.getElementById('editor'), editor = monaco.editor.create(node, { value: source, language: 'sql', automaticLayout: true, ...options });
  const model = editor.getModel(), last = model.getLineCount(); editor.revealLine(last);
  const colours = () => [...node.querySelectorAll('.view-line')].map(line => [parseFloat(line.style.top), [...line.querySelectorAll('span span')].map(span => `${span.className}:${span.textContent}`).join('|')]).sort((a, b) => a[0] - b[0]).map(item => item[1]).join('\n');
  const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
  await wait(100); const first = colours(), started = performance.now();
  let settled = first, same = 0, after = 0; while (same < 12 && performance.now() - started < 10000) { await wait(100); const next = colours(); if (next === settled) same++; else { same = 0; after = Math.round(performance.now() - started) + 100; } settled = next; }
  model.tokenization?.forceTokenization?.(last); await wait(100); const exact = colours();
  editor.dispose(); model.dispose(); return { first: first === exact, settled: settled === exact, after, sample: exact.slice(0, 300), before: first.slice(0, 300) };
};
// Shows a hover, whose Markdown Monaco cleans with DOMPurify.
window.hoverHtml = async value => {
  const node = document.getElementById('editor'), editor = monaco.editor.create(node, { value: 'SELECT 1', language: 'sql' });
  const provider = monaco.languages.registerHoverProvider('sql', { provideHover: () => ({ contents: [{ value, supportHtml: true }] }) });
  editor.setPosition({ lineNumber: 1, column: 3 }); editor.focus(); editor.trigger('test', 'editor.action.showHover', {});
  let found; for (let at = 0; at < 50 && !found; at++) { await new Promise(resolve => setTimeout(resolve, 100)); found = document.querySelector('.monaco-hover .rendered-markdown'); }
  const html = found?.innerHTML || ''; provider.dispose(); editor.dispose(); return { html, hacked: Boolean(window.hacked) };
};
window.ready = true;
