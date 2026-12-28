// The command window reads SQL*Plus style input line by line. Commands are handled here; only SQL and PL/SQL go to Oracle,
// through the same execution path, session and transaction as the tab's editor.
import { getOracleBindNames } from './oracleBinds.js';
import { lexOracle } from './oracleLexer.js';
import { oracleTemporalText } from './oracleTemporal.js';
import { isDdl } from './sqlSafety.js';
import { describeSql } from './sqlPlus.js';
import { getSqlStatements, plsqlKind } from './sqlStatements.js';
import { testParameters, testResults } from './testWindow.js';

const MAX_LINES = 5000, MAX_WIDTH = 80, MAX_DEPTH = 20;
// Full name, shortest accepted abbreviation.
const commands = [['ACCEPT', 3], ['CLEAR', 2], ['COLUMN', 3], ['DEFINE', 3], ['DESCRIBE', 4], ['EXECUTE', 4], ['EXIT', 4], ['HELP', 4], ['LIST', 1], ['PAUSE', 3], ['PRINT', 3],
  ['PROMPT', 3], ['QUIT', 4], ['REMARK', 3], ['RUN', 1], ['SET', 3], ['SHOW', 3], ['SPOOL', 3], ['START', 3], ['UNDEFINE', 5], ['VARIABLE', 3], ['WHENEVER', 8]];
const unsupported = [['APPEND', 1], ['ARCHIVE', 7], ['BREAK', 3], ['BTITLE', 3], ['CHANGE', 6], ['COMPUTE', 4], ['CONNECT', 4], ['COPY', 4], ['DISCONNECT', 4], ['EDIT', 2], ['GET', 3], ['HOST', 2], ['PASSWORD', 5],
  ['RECOVER', 7], ['REPFOOTER', 4], ['REPHEADER', 4], ['SAVE', 3], ['SHUTDOWN', 8], ['STARTUP', 7], ['STORE', 5], ['TTITLE', 3]];
const match = (list, word) => list.find(([name, least]) => word.length >= least && name.startsWith(word))?.[0];

export function commandAt(line) {
  const text = line.trim();
  if (text.startsWith('@')) return { name: text.startsWith('@@') ? '@@' : '@', args: text.replace(/^@@?\s*/, '').replace(/;\s*$/, '') };
  if (/^(!|\$)/.test(text)) return { unsupported: 'HOST' };
  const word = /^([A-Za-z]+)(?=\s|;|$)/.exec(text)?.[1].toUpperCase();
  if (!word) return null;
  const args = text.slice(word.length).trim(), name = match(commands, word);
  if (name === 'SET' && /^(TRANSACTION|ROLE|CONSTRAINTS?)\b/i.test(args)) return null;
  if (name) return { name, args: name === 'PROMPT' || name === 'EXECUTE' ? args : args.replace(/\s*;\s*$/, '') };
  const other = match(unsupported, word);
  return other ? { unsupported: other } : null;
}

// Whether the lines typed so far end a statement. A marker on the next line stays outside every finished statement.
export function completeStatements(buffer) {
  if (plsqlKind(buffer, buffer.search(/\S|$/))) return null;
  const marker = '\u0001', items = getSqlStatements(`${buffer}\n${marker}`);
  return items.at(-1)?.sql === marker ? items.slice(0, -1).map(item => item.sql) : null;
}

const unquote = text => { const found = /^(['"])(.*)\1$/s.exec(text); return found ? found[2].replaceAll(found[1] + found[1], found[1]) : text; };
export const cellText = value => value == null ? '' : typeof value !== 'object' ? String(value)
  : value.kind === 'temporal' ? oracleTemporalText({ ...value, sessionTimeZone: null }).replace('T', ' ') : String(value.preview ?? value.text ?? value.value ?? `(${value.type || value.kind || 'object'})`);

export function formatTable(result, { formats = {}, heading = true } = {}) {
  const rows = result.rows || [], clean = value => cellText(value).replace(/\t/g, '    ').replace(/\r/g, '');
  const columns = result.columns.map((column, index) => {
    const format = formats[column.name.toUpperCase()] || {}, title = format.heading ?? column.name;
    const cells = rows.map(row => clean(row[index]).split('\n'));
    const longest = cells.reduce((most, lines) => lines.reduce((width, line) => Math.max(width, line.length), most), heading ? title.length : 1);
    return { title, cells, width: Math.max(1, format.width || Math.min(longest, MAX_WIDTH)), right: /NUMBER|FLOAT|DOUBLE|INTEGER/i.test(column.oracleType || column.type || column.dataType || '') };
  });
  const wrap = (lines, width) => lines.flatMap(line => line.length <= width ? [line] : line.match(new RegExp(`.{1,${width}}`, 'gu')));
  const line = parts => parts.join(' ').trimEnd();
  const text = heading ? [line(columns.map(item => item.right ? item.title.slice(0, item.width).padStart(item.width) : item.title.slice(0, item.width).padEnd(item.width))), line(columns.map(item => '-'.repeat(item.width)))] : [];
  rows.forEach((_, row) => {
    const cells = columns.map(item => wrap(item.cells[row], item.width)), height = Math.max(...cells.map(item => item.length));
    for (let at = 0; at < height; at++) text.push(line(columns.map((item, index) => item.right ? (cells[index][at] || '').padStart(item.width) : (cells[index][at] || '').padEnd(item.width))));
  });
  return text;
}

const literal = text => `'${text.replace(/'/g, "''")}'`;
const names = text => (text.match(/"[^"]+"|[^."\s]+/g) || []).map(part => part.startsWith('"') ? part.slice(1, -1) : part.toUpperCase());
const currentSchema = "SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA')";
function describeRoutineSql(args) {
  const parts = names(args); if (!parts.length || parts.length > 2) return '';
  const owner = parts.length === 2 ? literal(parts[0]) : currentSchema, name = literal(parts.at(-1));
  return `SELECT NVL(package_name || '.', '') || object_name AS "Routine", NVL(argument_name, CASE position WHEN 0 THEN '(result)' END) AS "Argument", data_type AS "Type", in_out AS "In/Out", CASE defaulted WHEN 'Y' THEN 'DEFAULT' END AS "Default?"
  FROM all_arguments WHERE owner = ${owner} AND (package_name = ${name} OR (package_name IS NULL AND object_name = ${name})) AND data_level = 0 ORDER BY subprogram_id, sequence`;
}

const variableType = text => {
  const type = text.toUpperCase().replace(/\s*\(.*\)$/, '').trim();
  return { CHAR: 'VARCHAR2', VARCHAR: 'VARCHAR2', NCHAR: 'NVARCHAR2', BINARY_FLOAT: 'NUMBER', BINARY_DOUBLE: 'NUMBER' }[type] || (['NUMBER', 'VARCHAR2', 'NVARCHAR2', 'DATE', 'TIMESTAMP', 'CLOB', 'REFCURSOR'].includes(type) ? type : '');
};
const help = ['SQL ends with ; and PL/SQL with / on a line of its own.', '@file [values]   run a script (from the open folder)     @@file   beside the running script', 'EXEC call        run one PL/SQL statement                /        run the last statement again',
  'VARIABLE n TYPE  declare :n                              PRINT n  show it', 'DESCRIBE name    columns or arguments                    SHOW ERRORS | USER | VARIABLES',
  'DEFINE n = v     fill in &n                              ACCEPT n PROMPT text [HIDE]', 'COLUMN n FORMAT A20 | HEADING text                       SPOOL name … SPOOL OFF',
  'SET DEFINE | ECHO | FEEDBACK | HEADING | SERVEROUTPUT | TERMOUT | TIMING | VERIFY', 'WHENEVER SQLERROR EXIT | CONTINUE [COMMIT | ROLLBACK]    CLEAR SCREEN | COLUMNS | BUFFER'];

export class CommandStopped extends Error {}
// Only these run SQL; a display command that is not available must not end a script through WHENEVER SQLERROR.
const runsSql = new Set(['RUN', 'EXECUTE', '@', '@@', 'START']);

// Ports: print(kind, text), clear(), execute(sql, parameters, options), ask(prompt, hidden), confirmDdl(sql), readScript(path, base), saveSpool(name, text).
export function createCommandSession(ports) {
  const state = { buffer: '', lines: 0, plsql: false, command: null, breath: 0, spooled: new Map(), last: '', defines: new Map(), secrets: new Set(), variables: new Map(), cursors: new Map(), formats: {}, errors: null, onError: { exit: false, action: '' }, spool: null, stopped: false, running: false, ddlConfirmed: false };
  const options = { DEFINE: true, ECHO: false, FEEDBACK: true, HEADING: true, SERVEROUTPUT: true, TERMOUT: true, TIMING: false, VERIFY: false };
  const print = (kind, text, inFile = false) => {
    if (state.spool) state.spool.lines.push(text);
    if (!inFile || options.TERMOUT || kind === 'error') ports.print(kind, text);
  };
  let depth = 0;
  const say = text => print('text', text, depth > 0), fail = text => { print('error', text); return false; };
  const check = () => { if (state.stopped) throw new CommandStopped(); };
  // Lines without SQL would otherwise keep the window from painting and from taking a click on Stop.
  const breathe = async () => { if (Date.now() - state.breath < 40) return; await new Promise(resolve => setTimeout(resolve)); state.breath = Date.now(); check(); };
  const clearBuffer = () => { state.buffer = ''; state.lines = 0; state.plsql = false; };
  const ask = async (prompt, hidden) => { const value = await ports.ask(prompt, hidden); check(); return value; };

  async function substitute(text) {
    if (!options.DEFINE || !text.includes('&')) return { text, secret: false };
    let result = '', at = 0, secret = false; const once = new Map();
    for (const found of text.matchAll(/(&&?)([A-Za-z_][\w$#]*|\d+)(\.?)/g)) {
      const name = found[2].toUpperCase();
      if (!state.defines.has(name) && !once.has(name)) {
        const value = await ask(`Enter value for ${found[2].toLowerCase()}: `, false);
        if (found[1] === '&&') state.defines.set(name, value); else once.set(name, value);
      }
      if (state.secrets.has(name)) secret = true;
      result += text.slice(at, found.index) + (state.defines.get(name) ?? once.get(name)); at = found.index + found[0].length;
    }
    return { text: result + text.slice(at), secret };
  }

  function showErrors(problems) {
    if (!problems?.length) { say('No errors.'); return; }
    for (const item of problems) say(`${String(item.line ?? item.LINE ?? 0)}/${String(item.column ?? item.position ?? 0)}`.padEnd(9) + String(item.message || item.text || '').trim());
  }

  function showRows(reply) {
    if (!reply.rows?.length) { if (options.FEEDBACK) say('no rows selected'); return; }
    formatTable(reply, { formats: state.formats, heading: options.HEADING }).forEach(say);
    if (reply.hasMore) say(`First ${reply.rows.length} rows. The latest query can be read further in Results.`);
    else if (options.FEEDBACK) say(`${reply.rows.length} row${reply.rows.length === 1 ? '' : 's'} selected.`);
  }

  // Runs one statement and prints what came back. False means that Oracle or this window refused it.
  async function runSql(source, { quiet = false, handle } = {}) {
    check();
    const { text: sql, secret: hidden } = await substitute(source);
    const bindNames = getOracleBindNames(sql), secret = hidden || bindNames.some(name => state.variables.get(name)?.secret), missing = bindNames.find(name => !state.variables.has(name));
    if (missing) return fail(`Bind variable "${missing}" is not declared. Use VARIABLE ${missing.toLowerCase()} NUMBER.`);
    if (isDdl(sql) && !state.ddlConfirmed) {
      const answer = await ports.confirmDdl(secret ? source : sql); check();
      if (!answer) return fail('The DDL statement was not run.');
      if (answer !== 'review') state.ddlConfirmed = true; // A reviewed source is confirmed in its own window, for itself only.
    }
    const parameters = testParameters(sql, bindNames.map(name => ({ name, type: state.variables.get(name).type, value: state.variables.get(name).value ?? '' })));
    const reply = await ports.execute(sql, parameters, { secret });
    if (reply.stopped) { if (reply.error) throw new ScriptHalt(reply.error); throw new CommandStopped(); }
    if (reply.error) { check(); return fail(reply.error); }
    for (const [name, value] of Object.entries(testResults(reply.outParameters))) if (state.variables.has(name) && state.variables.get(name).type !== 'REFCURSOR') state.variables.get(name).value = value;
    for (const item of reply.cursorResults || []) if (!item.implicit) state.cursors.set(item.name.toUpperCase(), item);
    if (options.SERVEROUTPUT) (reply.output || []).flatMap(line => String(line).split('\n')).forEach(say);
    for (const item of (reply.cursorResults || []).filter(item => item.implicit)) { say(item.name); if (item.error) fail(item.error); else showRows(item); }
    let good = true;
    if (handle) handle(reply);
    else if (reply.problems) {
      state.errors = reply.problems; good = !reply.problems.some(item => item.severity === 'error');
      say(good ? 'Compiled.' : 'Compiled with errors.'); if (reply.problems.length) showErrors(reply.problems);
    } else if (reply.columns?.length) showRows(reply);
    else if (options.FEEDBACK && !quiet) say(reply.rowsAffected >= 0 && /^\s*(INSERT|UPDATE|DELETE|MERGE)\b/i.test(stripComments(sql)) ? `${reply.rowsAffected} row${reply.rowsAffected === 1 ? '' : 's'} affected.` : isBlock(sql) ? 'PL/SQL procedure completed.' : 'Done.');
    if (options.TIMING && !quiet) say(`Elapsed: ${((reply.elapsedMs || 0) / 1000).toFixed(3)} s`);
    check(); return good;
  }
  const stripComments = sql => sql.replace(/^(\s|--[^\n]*(\n|$)|\/\*[\s\S]*?\*\/)+/, '');
  const isBlock = sql => /^(BEGIN|DECLARE|CALL)\b/i.test(stripComments(sql));
  const runBuffer = async () => {
    const source = state.buffer || state.last; clearBuffer();
    if (!source.trim()) return fail('There is no statement to run.');
    state.last = source; let good = true;
    for (const item of getSqlStatements(source)) if (!(await runSql(item.sql))) { good = false; if (state.onError.exit) break; }
    return good;
  };

  async function runCommand(command, base) {
    // What follows CONNECT is meant for another user or database, so nothing of it may run here.
    if (['CONNECT', 'DISCONNECT'].includes(command.unsupported)) throw new ScriptHalt(`${command.unsupported} is not available here. Choose the connection at the top of the window. The remaining input was not run.`);
    if (command.unsupported) return fail(command.unsupported === 'PASSWORD' ? 'PASSWORD is not available here. Use ALTER USER.' : `${command.unsupported} is not available in this window.`);
    const { name } = command, { text: args, secret } = ['ACCEPT', 'DEFINE', 'UNDEFINE', 'REMARK', 'EXECUTE'].includes(name) ? { text: command.args } : await substitute(command.args);
    switch (name) {
      case 'REMARK': case 'PAUSE': return true;
      case 'HELP': help.forEach(say); return true;
      case 'PROMPT': say(args); return true;
      case 'LIST': say(state.last || 'No statement yet.'); return true;
      case 'RUN': return runBuffer();
      case 'EXECUTE': {
        const tokens = lexOracle(args).filter(token => token.kind !== 'comment'), end = tokens.at(-1)?.value === ';' ? tokens.at(-2)?.end : tokens.at(-1)?.end, body = args.slice(0, end || 0);
        if (!body.trim()) return fail('Use EXEC followed by a call.');
        state.last = `BEGIN ${body}; END;`; return runSql(state.last);
      }
      case '@': case '@@': case 'START': return runFile(args, name === '@@' ? base : null, secret);
      case 'EXIT': case 'QUIT': if (!depth) { say('Close the tab to end its session. Pending changes wait for Commit or Rollback.'); return true; } { const action = /\b(COMMIT|ROLLBACK)\b/i.exec(args)?.[1]; if (action) await settle(action.toUpperCase()); } throw new ScriptExit();
      case 'DEFINE': {
        const found = /^([A-Za-z_][\w$#]*)\s*(?:=\s*(.*))?$/s.exec(args), show = key => say(`DEFINE ${key} = ${state.secrets.has(key) ? '******' : `"${state.defines.get(key)}"`}`);
        if (!args) { [...state.defines.keys()].forEach(show); return true; }
        if (!found) return fail('Use DEFINE name = value.');
        const key = found[1].toUpperCase();
        if (found[2] === undefined) { if (!state.defines.has(key)) return fail(`${key} is not defined.`); show(key); return true; }
        const value = await substitute(unquote(found[2].trim())); state.defines.set(key, value.text); state.secrets[value.secret ? 'add' : 'delete'](key); return true;
      }
      case 'UNDEFINE': for (const item of args.toUpperCase().split(/\s+/)) { state.defines.delete(item); state.secrets.delete(item); } return true;
      case 'ACCEPT': {
        const found = /^([A-Za-z_][\w$#]*)\b(?:\s+(?:NUM(?:BER)?|CHAR|DATE))?(.*)$/is.exec(args); if (!found) return fail('Use ACCEPT name PROMPT text.');
        const hidden = /\bHIDE\s*$/i.test(found[2]), prompt = /\bPROMPT\s+('(?:[^']|'')*'|"[^"]*"|\S+)/i.exec(found[2]), standard = /\bDEFAULT\s+('(?:[^']|'')*'|\S+)/i.exec(found[2].replace(prompt?.[0] || '', '')), key = found[1].toUpperCase();
        const value = await ask(prompt ? unquote(prompt[1]) : `${key.toLowerCase()}: `, hidden);
        state.defines.set(key, value || (standard ? unquote(standard[1]) : '')); state.secrets[hidden ? 'add' : 'delete'](key); return true;
      }
      case 'VARIABLE': {
        if (!args) { if (!state.variables.size) say('No variables.'); for (const [key, item] of state.variables) say(`${key.padEnd(24)} ${item.type}`); return true; }
        const found = /^:?([A-Za-z][\w$#]*)\s+([A-Za-z_0-9]+(?:\s*\([^)]*\))?)\s*(?:=\s*(.*))?$/s.exec(args), type = found && variableType(found[2]);
        if (!type) return fail('Use VARIABLE name NUMBER, VARCHAR2(n), NVARCHAR2(n), DATE, TIMESTAMP, CLOB or REFCURSOR.');
        state.variables.set(found[1].toUpperCase(), { type, value: found[3] === undefined ? null : unquote(found[3].trim()), secret }); return true;
      }
      case 'PRINT': {
        const wanted = args ? args.split(/[\s,]+/).map(item => item.replace(/^:/, '').toUpperCase()) : [...state.variables.keys()];
        for (const key of wanted) {
          const item = state.variables.get(key); if (!item) return fail(`Bind variable "${key}" is not declared.`);
          if (item.type !== 'REFCURSOR') { formatTable({ columns: [{ name: key, type: item.type }], rows: [[item.value]] }, { heading: options.HEADING }).forEach(say); continue; }
          const cursor = state.cursors.get(key); if (!cursor) return fail(`Cursor :${key} has not been opened.`);
          if (cursor.error) return fail(cursor.error); showRows(cursor);
        }
        return true;
      }
      case 'DESCRIBE': {
        const sql = describeSql(args); if (!sql) return fail('Use DESCRIBE [owner.]name.');
        let found = false; const show = reply => { found = reply.rows.length > 0; if (found) formatTable(reply).forEach(say); };
        if (!await runSql(sql, { handle: show })) return false;
        if (!found && !await runSql(describeRoutineSql(args), { handle: show })) return false;
        return found || fail(`${args} was not found, or has no columns or arguments.`);
      }
      case 'SHOW': return show(args);
      case 'SET': return set(args);
      case 'COLUMN': {
        const [column, ...rest] = args.split(/\s+/), text = rest.join(' '), key = unquote(column || '').toUpperCase();
        if (!key) return fail('Use COLUMN name FORMAT A20 or COLUMN name HEADING text.');
        if (/^CLEAR$/i.test(text)) { delete state.formats[key]; return true; }
        const width = /\bFOR(?:MAT)?\s+A(\d+)/i.exec(text), title = /\bHEA(?:DING)?\s+('[^']*'|"[^"]*"|\S+)/i.exec(text);
        if (!width && !title) say(`COLUMN ${text || key}: only FORMAT A<width> and HEADING have an effect here.`);
        state.formats[key] = { ...state.formats[key], ...(width ? { width: Math.min(4000, Math.max(1, Number(width[1]))) } : {}), ...(title ? { heading: unquote(title[1]).replace(/\|/g, ' ') } : {}) }; return true;
      }
      case 'CLEAR':
        if (/^COL/i.test(args)) state.formats = {}; else if (/^BUFF/i.test(args)) state.last = ''; else if (/^SCR/i.test(args)) ports.clear(); else return fail('Use CLEAR SCREEN, COLUMNS or BUFFER.');
        return true;
      case 'WHENEVER': {
        const found = /^SQLERROR\s+(EXIT|CONTINUE)\b(?:.*\b(COMMIT|ROLLBACK)\b)?/i.exec(args); if (!found) return fail('Only WHENEVER SQLERROR EXIT or CONTINUE is supported.');
        state.onError = { exit: found[1].toUpperCase() === 'EXIT', action: (found[2] || '').toUpperCase() }; return true;
      }
      case 'SPOOL': return spool(args);
      default: return fail(`${name} is not available in this window.`);
    }
  }

  async function show(args) {
    const [what = '', ...rest] = args.split(/\s+/), key = what.toUpperCase();
    if (/^ERR(ORS?)?$/.test(key)) {
      if (!rest.length) { showErrors(state.errors); return true; }
      const type = rest.length > 1 ? rest.slice(0, -1).join(' ').toUpperCase() : null, parts = names(rest.at(-1));
      return runSql(`SELECT line, position, text FROM all_errors WHERE owner = ${parts.length > 1 ? literal(parts[0]) : currentSchema} AND name = ${literal(parts.at(-1) || '')}${type ? ` AND type = ${literal(type)}` : ''} ORDER BY sequence`,
        { handle: reply => showErrors(reply.rows.map(([line, position, text]) => ({ line: cellText(line), position: cellText(position), text: cellText(text) }))) });
    }
    if (key === 'USER') return runSql('SELECT USER FROM dual', { handle: reply => say(`USER is "${cellText(reply.rows[0][0])}"`) });
    if (/^VAR/.test(key)) return runCommand({ name: 'VARIABLE', args: '' });
    const option = optionName(key);
    if (option) { say(`${option.toLowerCase()} ${options[option] ? 'ON' : 'OFF'}`); return true; }
    return fail('Use SHOW ERRORS [type] [name], SHOW USER, SHOW VARIABLES or the name of a SET option.');
  }
  const optionName = key => match([['DEFINE', 3], ['ECHO', 4], ['FEEDBACK', 4], ['HEADING', 3], ['SERVEROUTPUT', 9], ['TERMOUT', 4], ['TIMING', 4], ['VERIFY', 3]], key);
  function set(args) {
    const words = args.toUpperCase().split(/\s+/);
    if (/^AUTO(COMMIT)?$/.test(words[0])) return fail('Auto commit is changed in the status bar, not with SET.');
    let known = false;
    for (let at = 0; at < words.length - 1; at++) {
      const option = optionName(words[at]), value = words[at + 1]; if (!option) continue;
      if (value === 'ON' || value === 'OFF' || option === 'FEEDBACK' && /^\d+$/.test(value)) { options[option] = value !== 'OFF' && value !== '0'; known = true; at++; }
      else return fail(`Use SET ${option} ON or OFF.`);
    }
    if (!known) say(`SET ${words[0]} has no effect here.`);
    return true;
  }
  async function spool(args) {
    if (!args) { say(state.spool ? `Spooling to ${state.spool.name}` : 'Not spooling.'); return true; }
    const current = state.spool; await closeSpool(); check();
    if (/^(OFF|OUT)$/i.test(args)) { if (!current) return fail('Not spooling.'); return true; }
    const mode = /\s+(CRE(?:ATE)?|REP(?:LACE)?|APP(?:END)?)$/i.exec(args)?.[1] || '', short = unquote(mode ? args.slice(0, -mode.length).trim() : args).split(/[\\/]/).at(-1), name = short.includes('.') ? short : `${short}.lst`;
    const earlier = /^APP/i.test(mode) ? state.spooled.get(name.toUpperCase()) : null;
    if (/^APP/i.test(mode) && !earlier) say(`Nothing was spooled to ${name} in this window yet, so the file starts new. A file already on disk is not read.`);
    state.spool = { name, lines: [...(earlier || [])], depth }; return true;
  }
  async function closeSpool() {
    const current = state.spool; if (!current) return;
    state.spool = null; state.spooled.set(current.name.toUpperCase(), current.lines);
    const path = await ports.saveSpool(current.name, current.lines.join('\r\n') + '\r\n'); say(path ? `Saved ${path}` : 'The spool file was not saved.');
  }
  async function settle(action) {
    const reply = await ports.execute(action, [], { secret: false });
    if (reply.stopped || reply.error) { fail(reply.error || `${action} was not run.`); return false; }
    say(action === 'COMMIT' ? 'Commit complete.' : 'Rollback complete.'); return true;
  }

  async function runFile(args, base, secret) {
    const words = args.match(/"[^"]*"|'(?:[^']|'')*'|\S+/g)?.map(unquote) || [];
    if (!words.length) return fail('Use @file.');
    if (depth >= MAX_DEPTH) return fail('Scripts are nested too deeply.');
    let file; try { file = await ports.readScript(words[0], base); } catch (error) { check(); return fail(error.message); }
    check();
    const numbered = key => /^\d+$/.test(key), forget = () => { for (const key of [...state.defines.keys()].filter(numbered)) { state.defines.delete(key); state.secrets.delete(key); } };
    const saved = [...state.defines].filter(([key]) => numbered(key)).map(([key, value]) => [key, value, state.secrets.has(key)]); forget();
    words.slice(1).forEach((value, index) => { state.defines.set(String(index + 1), value); if (secret) state.secrets.add(String(index + 1)); });
    depth++;
    try { return await runLines(file.content, file.path); }
    finally { depth--; forget(); for (const [key, value, hidden] of saved) { state.defines.set(key, value); if (hidden) state.secrets.add(key); } }
  }

  async function runLines(text, base) {
    clearBuffer(); state.command = null;
    try {
      for (const line of text.replace(/^\ufeff/, '').split(/\r?\n/)) {
        check(); await breathe(); if (options.ECHO) print('input', `${prompt()}${line}`, true);
        await line1(line, base);
      }
      if (state.command !== null) await line1('', base);
      if (state.buffer.trim()) await finish(await runBuffer());
      if (depth <= 1 && state.spool?.depth) await closeSpool(); // Started by this script, which never said SPOOL OFF.
      return true;
    } catch (error) {
      if (error instanceof ScriptExit && depth <= 1) { clearBuffer(); await closeSpool(); if (!error.failed) return true; }
      throw error;
    } finally { clearBuffer(); state.command = null; }
  }
  const finish = async good => {
    if (good) return;
    const { exit, action } = state.onError, settled = action ? await settle(action) : false;
    if (exit) throw new ScriptExit(true, settled ? action : '');
  };
  async function line1(typed, base) {
    let line = typed;
    if (state.command !== null) { line = `${state.command} ${typed.trim()}`; state.command = null; }
    const text = line.trim();
    if (!state.buffer) {
      if (!text || text.startsWith('--')) return;
      if (text === '/') { await finish(await runBuffer()); return; }
      const command = commandAt(text);
      // A command goes on after a hyphen at the end of its line; a ruler of hyphens is only text.
      if (command && command.name !== 'REMARK' && /(^|[^-])-$/.test(text)) { state.command = text.slice(0, -1).trimEnd(); return; }
      if (command) { const good = await runCommand(command, base); await finish(good || !runsSql.has(command.name)); return; }
    } else if (text === '/') { await finish(await runBuffer()); return; }
    else if (text === '.') { state.last = state.buffer; clearBuffer(); return; }
    state.buffer += (state.buffer ? '\n' : '') + line; state.lines++;
    // PL/SQL ends at a slash only, and other input at a semicolon or, when it is just a comment, at the comment's end.
    if (state.plsql || !/;|\*\//.test(line)) return;
    if (plsqlKind(state.buffer, state.buffer.search(/\S|$/))) { state.plsql = true; return; }
    const statements = completeStatements(state.buffer);
    if (!statements) return;
    if (statements.length) await finish(await runBuffer()); else clearBuffer();
  }
  const prompt = () => state.command !== null ? '>    ' : state.buffer ? `${String(state.lines + 1).padStart(3)}  ` : 'SQL> ';

  async function guarded(work) {
    if (state.running) return; state.running = true; state.stopped = false; state.ddlConfirmed = false; state.breath = Date.now(); depth = 0;
    try { await work(); }
    catch (error) {
      clearBuffer(); state.command = null;
      if (error instanceof CommandStopped) fail('Stopped.');
      else if (error instanceof ScriptExit) fail(`Stopped at the first error (WHENEVER SQLERROR EXIT). ${error.action === 'ROLLBACK' ? 'Uncommitted changes were rolled back.' : error.action === 'COMMIT' ? 'Earlier changes were committed.' : 'Earlier changes were neither committed nor rolled back.'}`);
      else fail(error.message);
      if (state.spool) say(`Still spooling to ${state.spool.name}. SPOOL OFF saves it.`);
    } finally { state.running = false; depth = 0; }
  }
  return {
    prompt, get running() { return state.running; },
    // Typed or pasted lines.
    submit: text => guarded(async () => { for (const line of text.split(/\r?\n/)) { check(); await breathe(); print('input', prompt() + line); await line1(line, null); } }),
    // The text of the tab's editor.
    runText: (text, label, path) => guarded(async () => { clearBuffer(); print('input', `SQL> -- ${label}`); depth = 1; await runLines(text, path); }),
    stop() { state.stopped = true; },
  };
}
class ScriptExit extends Error { constructor(failed = false, action = '') { super('exit'); this.failed = failed; this.action = action; } }
// Ends the whole input with an explanation.
class ScriptHalt extends Error {}

export function appendTranscript(current, items) {
  const lines = [...(current || []), ...items];
  return lines.length > MAX_LINES ? [{ kind: 'note', text: 'Earlier lines were dropped.' }, ...lines.slice(lines.length - MAX_LINES + 1)] : lines;
}
export function nextCommandName(tabs) {
  const used = new Set(tabs.map(tab => tab.name)); let number = 1; while (used.has(`Command ${number}`)) number++;
  return `Command ${number}`;
}
