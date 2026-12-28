import test from 'node:test';
import assert from 'node:assert/strict';
import { appendTranscript, commandAt, completeStatements, createCommandSession, formatTable, nextCommandName } from '../src/commandWindow.js';

function fixture({ replies = () => ({}), answers = [], files = {}, confirm = true } = {}) {
  const out = [], sent = [], asked = [], saved = [], ddl = [];
  const session = createCommandSession({
    print: (kind, text) => out.push(kind === 'input' ? `> ${text}` : kind === 'error' ? `! ${text}` : text), clear: () => out.splice(0),
    execute: async (sql, parameters, options) => { sent.push({ sql, parameters, ...options }); return replies(sql, session) || {}; },
    ask: async (prompt, hidden) => { asked.push([prompt, hidden]); return answers.shift() ?? ''; }, confirmDdl: async sql => { ddl.push(sql); return confirm; },
    readScript: async (path, base) => { if (!(path in files)) throw new Error(`${path} was not found.`); return { path: `${base || 'root'}/${path}`, content: files[path] }; },
    saveSpool: async (name, text) => { saved.push([name, text]); return `C:/${name}`; } });
  return { session, out, sent, asked, saved, ddl, sql: () => sent.map(item => item.sql) };
}

test('input completes at a semicolon outside quotes and comments, and PL/SQL only at a slash', async () => {
  assert.equal(completeStatements("SELECT ';"), null); assert.equal(completeStatements('SELECT 1 /* ;'), null); assert.equal(completeStatements('BEGIN NULL; END;'), null);
  assert.deepEqual(completeStatements('SELECT 1 FROM dual; -- done'), ['SELECT 1 FROM dual;']);
  const f = fixture(); await f.session.submit("SELECT 1,"); assert.equal(f.session.prompt(), '  2  '); assert.equal(f.sent.length, 0);
  await f.session.submit("2 FROM dual;"); assert.deepEqual(f.sql(), ['SELECT 1,\n2 FROM dual;']); assert.equal(f.session.prompt(), 'SQL> ');
  await f.session.submit('BEGIN\n  NULL;\nEND;'); assert.equal(f.sent.length, 1); await f.session.submit('/'); assert.equal(f.sent.length, 2);
  await f.session.submit('/'); assert.equal(f.sent.length, 3); assert.equal(f.sent[2].sql, f.sent[1].sql);
});

test('command names are told apart from SQL and unavailable ones are never sent', async () => {
  assert.equal(commandAt('exec p(1);').name, 'EXECUTE'); assert.equal(commandAt('SET ROLE x;'), null); assert.equal(commandAt('SELECT 1'), null); assert.equal(commandAt('CREATE TABLE t(x int)'), null);
  assert.equal(commandAt('COMMIT;'), null); assert.equal(commandAt('ALTER SESSION SET x=1'), null); assert.equal(commandAt('RENAME a TO b;'), null); assert.equal(commandAt('EXPLAIN PLAN FOR'), null); assert.equal(commandAt('ANALYZE TABLE t'), null); assert.equal(commandAt('ROLLBACK;'), null); assert.equal(commandAt('CALL p();'), null); assert.equal(commandAt('COMMENT ON TABLE t IS 1'), null); assert.equal(commandAt('LOCK TABLE t'), null);
  const f = fixture(); await f.session.submit('!dir\nhost dir\nset autocommit on\nconn a/b\nDROP TABLE t;'); assert.equal(f.sent.length, 0); assert.equal(f.out.filter(line => line.startsWith('!')).length, 4);
  assert.match(f.out.at(-1), /CONNECT is not available here.*was not run/);
});

test('variables go into a call, come back and print, and cursors print their rows', async () => {
  const f = fixture({ replies: sql => sql.includes(':n') ? { outParameters: [{ name: 'N', type: 'NUMBER', value: '42' }], output: ['hello'], cursorResults: [{ name: 'RC', columns: [{ name: 'D' }], rows: [['delta']] }] } : {} });
  await f.session.submit('var n number\nvar rc refcursor\nexec p(:n, :rc);\nprint n\nprint rc');
  assert.equal(f.sent[0].sql, 'BEGIN p(:n, :rc); END;'); assert.deepEqual(f.sent[0].parameters.map(item => [item.name, item.type, item.value]), [['N', 'NUMBER', null], ['RC', 'REFCURSOR', null]]);
  for (const text of ['hello', 'PL/SQL procedure completed.', '42', 'delta']) assert.ok(f.out.includes(text), text);
  await f.session.submit('SELECT :other FROM dual;'); assert.equal(f.sent.length, 1); assert.match(f.out.at(-1), /"OTHER" is not declared/);
});

test('substitution asks once, keeps && and marks statements that carry a hidden value', async () => {
  const f = fixture({ answers: ['7', '8', 'tiger'] });
  await f.session.submit('SELECT &a, &a, &&b FROM dual;\nSELECT &b FROM dual;'); assert.deepEqual(f.sql(), ['SELECT 7, 7, 8 FROM dual;', 'SELECT 8 FROM dual;']); assert.equal(f.asked.length, 2);
  await f.session.submit("ACCEPT pw PROMPT 'Password: ' HIDE\nALTER USER u IDENTIFIED BY &pw;\ndefine pw"); assert.deepEqual(f.asked.at(-1), ['Password: ', true]);
  assert.equal(f.sent.at(-1).secret, true); assert.equal(f.ddl[0], 'ALTER USER u IDENTIFIED BY &pw;'); assert.ok(!f.out.join('\n').includes('tiger'));
  await f.session.submit("set define off\nSELECT 'a&b' FROM dual;"); assert.equal(f.sent.at(-1).sql, "SELECT 'a&b' FROM dual;");
});

test('scripts nest, take values, stop at EXIT and at the first error when asked to', async () => {
  const files = { 'a.sql': 'PROMPT one &1\n@@b.sql\nSELECT 3 FROM dual;\nEXIT\nSELECT 9 FROM dual;', 'b.sql': 'SELECT 2 FROM dual;', 'c.sql': 'WHENEVER SQLERROR EXIT\nSELECT bad FROM dual;\nSELECT 5 FROM dual;' };
  const f = fixture({ files, replies: sql => sql.includes('bad') ? { error: 'ORA-00904' } : {} });
  await f.session.submit('@a.sql first'); assert.deepEqual(f.sql(), ['SELECT 2 FROM dual;', 'SELECT 3 FROM dual;']); assert.ok(f.out.includes('one first'));
  await f.session.submit('@c.sql\nSELECT 6 FROM dual;'); assert.equal(f.sql().at(-1), 'SELECT bad FROM dual;'); assert.match(f.out.at(-1), /neither committed nor rolled back/);
  await f.session.submit('@missing.sql'); assert.match(f.out.join('\n'), /! missing.sql was not found/);
});

test('DDL asks once per submission and nothing runs when it is refused; stop ends a script', async () => {
  const yes = fixture(); await yes.session.submit('DROP TABLE a;\nDROP TABLE b;'); assert.equal(yes.ddl.length, 1); assert.equal(yes.sent.length, 2);
  await yes.session.submit('DROP TABLE c;'); assert.equal(yes.ddl.length, 2);
  const reviewed = fixture({ confirm: 'review' }); await reviewed.session.submit('DROP TABLE a;\nDROP TABLE b;'); assert.equal(reviewed.ddl.length, 2);
  const no = fixture({ confirm: false }); await no.session.submit('DROP TABLE a;'); assert.equal(no.sent.length, 0);
  const stop = fixture({ replies: (_, session) => session.stop() }); await stop.session.submit('SELECT 1 FROM dual;\nSELECT 2 FROM dual;'); assert.equal(stop.sent.length, 1); assert.equal(stop.out.at(-1), '! Stopped.');
});

test('compile errors, spool, column formats and tables', async () => {
  const f = fixture({ replies: sql => /CREATE/.test(sql) ? { problems: [{ severity: 'error', line: 2, column: 3, message: 'PLS-1' }] } : { columns: [{ name: 'N', type: 'NUMBER' }, { name: 'LABEL' }], rows: [['5', 'abcdef'], [null, 'x']] } });
  await f.session.submit('CREATE PROCEDURE p IS BEGIN NULL; END;\n/\nSHOW ERRORS'); assert.equal(f.out.filter(line => line === '2/3      PLS-1').length, 2);
  await f.session.submit('spool res\ncol label format a3\nSELECT 1 FROM dual;\nspool off'); assert.equal(f.saved[0][0], 'res.lst'); assert.match(f.saved[0][1], /N LAB\r\n- ---\r\n5 abc\r\n {2}def\r\n {2}x\r\n2 rows selected\./);
  assert.deepEqual(formatTable({ columns: [{ name: 'AB', type: 'NUMBER' }], rows: [['1']] }), ['AB', '--', ' 1']);
  assert.equal(appendTranscript(Array(5000).fill({ kind: 'text', text: '' }), [{ kind: 'text', text: 'z' }]).length, 5000); assert.equal(nextCommandName([{ name: 'Command 1' }]), 'Command 2');
});

test('a long PL/SQL source is read in time that grows with its length', async () => {
  const f = fixture({ files: { 'big.sql': `CREATE PACKAGE BODY big IS\n${"  PROCEDURE p IS BEGIN x := 'a;b'; END; /* c */\n".repeat(20000)}END;\n/\n` } }), started = Date.now();
  await f.session.submit('@big.sql'); assert.equal(f.sent.length, 1); assert.ok(Date.now() - started < 5000, `${Date.now() - started} ms`);
});

test('stop reaches a script that runs no SQL', async () => {
  const f = fixture({ files: { 'talk.sql': 'PROMPT x\n'.repeat(400000) } }); setTimeout(() => f.session.stop(), 60);
  await f.session.submit('@talk.sql'); assert.equal(f.out.at(-1), '! Stopped.');
});

test('a hidden value stays hidden as a script value and as a bind', async () => {
  const f = fixture({ answers: ['tiger'], files: { 'u.sql': 'ALTER USER u IDENTIFIED BY &1;\n@in.sql\nALTER USER v IDENTIFIED BY &1;', 'in.sql': 'SELECT 1 FROM dual;' } });
  await f.session.submit("ACCEPT pw HIDE\n@u.sql &pw\nSELECT 1 FROM dual;\nvar p varchar2 = '&pw'\nexec login(:p)\n@u.sql open");
  assert.deepEqual(f.sent.map(item => item.secret), [true, false, true, false, true, false, false, false]);
});

test('WHENEVER SQLERROR counts SQL only and carries out its COMMIT or ROLLBACK', async () => {
  const replies = sql => sql.includes('bad') ? { error: 'ORA-00904' } : {};
  const files = { 'a.sql': "WHENEVER SQLERROR EXIT SQL.SQLCODE ROLLBACK\nTTITLE OFF\nSET DEFINE '^'\nSELECT 1 FROM dual;\nSELECT bad FROM dual;\nSELECT 2 FROM dual;", 'b.sql': 'WHENEVER SQLERROR CONTINUE COMMIT\nSELECT bad FROM dual;\nSELECT 2 FROM dual;\nEXIT ROLLBACK' };
  const f = fixture({ files, replies }); await f.session.submit('@a.sql'); assert.deepEqual(f.sql(), ['SELECT 1 FROM dual;', 'SELECT bad FROM dual;', 'ROLLBACK']); assert.match(f.out.at(-1), /were rolled back/);
  const g = fixture({ files, replies }); await g.session.submit('@b.sql'); assert.deepEqual(g.sql(), ['SELECT bad FROM dual;', 'COMMIT', 'SELECT 2 FROM dual;', 'ROLLBACK']);
});

test('commands go on after a hyphen and EXEC drops a trailing comment', async () => {
  const f = fixture(); await f.session.submit('exec foo(1, -'); assert.equal(f.sent.length, 0); assert.equal(f.session.prompt(), '>    ');
  await f.session.submit("  2); -- done\nprompt -----\nexec bar('--');\nttitle left 'x' -\n  right 'y'");
  assert.deepEqual(f.sql(), ['BEGIN foo(1, 2); END;', "BEGIN bar('--'); END;"]); assert.ok(f.out.includes('-----')); assert.equal(f.session.prompt(), 'SQL> ');
  await f.session.submit("var t varchar2(9) = 'it''s'\nprint t"); assert.ok(f.out.includes("it's"));
});

test('WITH FUNCTION and Java sources wait for their slash', async () => {
  const query = 'WITH FUNCTION f RETURN NUMBER IS BEGIN RETURN 1; END;\nSELECT f FROM dual;', java = 'CREATE JAVA SOURCE NAMED "X" AS\n// it\'s ;\nclass X {}';
  const f = fixture(); await f.session.submit(`${query}\n/\n${java}\n/\nSELECT 2 FROM dual;`); assert.deepEqual(f.sql(), [query, java, 'SELECT 2 FROM dual;']); assert.deepEqual(f.sent[1].parameters, []);
});

test('a script saves its open spool, APPEND goes on, and a changed connection says why', async () => {
  const f = fixture({ files: { 's.sql': 'spool a\nprompt one' } }); await f.session.submit('@s.sql'); assert.deepEqual(f.saved, [['a.lst', 'one\r\n']]);
  await f.session.submit('spool a append\nset echo off\nprompt two\nspool off'); assert.equal(f.saved[1][0], 'a.lst'); assert.match(f.saved[1][1], /^one\r\n[\s\S]*two\r\n/);
  await f.session.submit('spool b app\nprompt three\nspool off'); assert.equal(f.saved[2][0], 'b.lst'); assert.ok(f.out.some(line => line.startsWith('Nothing was spooled to b.lst')));
  const g = fixture({ replies: () => ({ stopped: true, error: 'The connection of this tab changed.' }) }); await g.session.submit('SELECT 1 FROM dual;'); assert.equal(g.out.at(-1), '! The connection of this tab changed.');
});
