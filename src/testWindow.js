// A test window is a SQL tab whose binds have a lasting table of values under the editor. The document keeps only their types;
// values and results stay in this window's memory, like every other execution value.
import { bindTypes, projectBindDefinitions } from './bindDefinitions.js';
import { datetimeBindText } from './inlineBinds.js';
import { cursorBindNames, getOracleBindNames } from './oracleBinds.js';
import { lexOracle } from './oracleLexer.js';
import { objectIdentifier, qualifiedObject } from './oracleObjectActions.js';

export const testTypes = [...bindTypes, 'NVARCHAR2'];
export const emptyTestBlock = 'BEGIN\n  -- :result := my_function(p_id => :p_id);\n  NULL;\nEND;\n/\n';

export function normalizeTestWindow(value) {
  if (!value || typeof value !== 'object') return undefined;
  const { owner, name, type } = value.target || {};
  const target = [owner, name].every(item => typeof item === 'string' && item) && ['PROCEDURE', 'FUNCTION', 'PACKAGE BODY'].includes(type) ? { target: { owner, name, type } } : {};
  return { types: Object.fromEntries(Object.entries(value.types || {}).filter(([, type]) => testTypes.includes(type)).slice(0, 500)), ...target };
}

export function nextTestName(tabs) {
  const names = new Set(tabs.map(tab => tab.name));
  let number = 1; while (names.has(`Test ${number}`)) number++;
  return `Test ${number}`;
}

// The stored unit a generated block still calls: without breakpoints, debugging pauses there only if it has debug information.
export function testTarget(document) {
  const target = normalizeTestWindow(document?.testWindow)?.target;
  return target && String(document.content || '').toUpperCase().includes(target.name.toUpperCase()) ? target : null;
}

const resultText = value => value == null ? null : typeof value === 'object' ? String(value.value ?? '').replace('T', ' ') : String(value);
export const testResults = parameters => Object.fromEntries((parameters || []).map(item => [item.name.toUpperCase(), resultText(item.value)]));

export function testVariables(document, { values = {}, results = null, projectVariables = [], storage } = {}) {
  const sql = document?.content || '', names = getOracleBindNames(sql), types = document?.testWindow?.types || {};
  const known = projectBindDefinitions(storage, document?.path, names, [...cursorBindNames(sql).map(name => ({ name, type: 'REFCURSOR' })), ...projectVariables]);
  return names.map((name, index) => {
    const value = values[name] ?? known[index].defaultValue, ran = Boolean(results && name in results);
    return { name, type: types[name] || known[index].type, value, ran, result: ran ? results[name] : null, changed: ran && (results[name] ?? '') !== value };
  });
}

const isBlock = sql => ['BEGIN', 'DECLARE', 'CALL'].includes(lexOracle(sql).find(token => token.kind !== 'comment')?.value.toUpperCase());

// Every scalar goes in and comes back, so nobody has to say which is which. Oracle cannot return a CLOB bind here, and a query only reads.
export function testParameters(statement, variables) {
  const names = new Set(getOracleBindNames(statement)), block = isBlock(statement);
  return variables.filter(item => names.has(item.name)).map(({ name, type, value }) => ({ name, type,
    value: value === '' ? null : ['DATE', 'TIMESTAMP'].includes(type) ? datetimeBindText(value) : value,
    direction: block && type !== 'CLOB' ? 'IN OUT' : 'IN' }));
}

const scalarType = type => {
  const name = String(type || '').toUpperCase().replace(/\(.*\)/, '').trim();
  if (/^(SYS\.)?(SYS_REFCURSOR|REF CURSOR)$/.test(name)) return 'REFCURSOR';
  if (/BOOLEAN$/.test(name)) return 'BOOLEAN';
  if (/^(NUMBER|INTEGER|FLOAT|BINARY_INTEGER|PLS_INTEGER|BINARY_FLOAT|BINARY_DOUBLE|PL\/SQL (PLS|BINARY) INTEGER)$/.test(name)) return 'NUMBER';
  if (['VARCHAR2', 'VARCHAR', 'CHAR', 'ROWID', 'LONG'].includes(name)) return 'VARCHAR2';
  if (['NVARCHAR2', 'NCHAR'].includes(name)) return 'NVARCHAR2';
  return ['DATE', 'TIMESTAMP', 'CLOB'].includes(name) ? name : '';
};

// Types that a local variable needs in another form than the one in the routine's header or the data dictionary.
const localType = type => {
  const name = String(type || '').toUpperCase().replace(/\(.*?\)|\s+/g, '');
  return { RAW: 'RAW(32767)', LONGRAW: 'RAW(32767)', TIMESTAMPWITHTIMEZONE: 'TIMESTAMP WITH TIME ZONE', TIMESTAMPWITHTZ: 'TIMESTAMP WITH TIME ZONE', TIMESTAMPWITHLOCALTIMEZONE: 'TIMESTAMP WITH LOCAL TIME ZONE',
    TIMESTAMPWITHLOCALTZ: 'TIMESTAMP WITH LOCAL TIME ZONE', INTERVALDAYTOSECOND: 'INTERVAL DAY TO SECOND', INTERVALYEARTOMONTH: 'INTERVAL YEAR TO MONTH' }[name] || '';
};

// Writes the block that calls a stored routine with one bind for each value. Types without a bind get a local variable to fill in.
export function routineTestBlock(object, routine) {
  const isFunction = object.type === 'FUNCTION' || object.type === 'PACKAGE' && Boolean(routine.returnType);
  const target = object.type === 'PACKAGE' ? `${qualifiedObject(object)}.${objectIdentifier(routine.name)}` : qualifiedObject(object);
  const types = {}, declarations = [], before = [], after = [], required = [], optional = [];
  const bindName = (wanted, fallback) => {
    let name = /^[A-Z][A-Z0-9_$#]{0,110}$/.test(wanted) && !(wanted in types) ? wanted : fallback;
    for (let copy = 2; name in types; copy++) name = `${fallback}_${copy}`;
    return name;
  };
  const booleanText = local => `CASE WHEN ${local} THEN 'TRUE' WHEN NOT ${local} THEN 'FALSE' END`;
  const value = (parameterName, sourceType, mode, fallback) => {
    const type = scalarType(sourceType), bind = `:${bindName(parameterName, fallback).toLowerCase()}`, key = bind.slice(1).toUpperCase(), input = mode !== 'OUT', output = mode !== 'IN';
    const local = `v_${fallback.toLowerCase()}`;
    if (type === 'BOOLEAN') {
      types[key] = 'VARCHAR2';
      if (!output) return `(${bind} = 'TRUE')`;
      declarations.push(`${local} BOOLEAN;`); if (input) before.push(`${local} := (${bind} = 'TRUE');`);
      after.push(`${bind} := ${booleanText(local)};`); return local;
    }
    if (type === 'CLOB' && output) {
      declarations.push(`${local} CLOB;`);
      if (input) { types[key] = 'CLOB'; before.push(`${local} := ${bind};`); after.push(`DBMS_OUTPUT.PUT_LINE(DBMS_LOB.SUBSTR(${local}, 8000, 1)); -- first 8000 characters`); }
      else { types[key] = 'VARCHAR2'; after.push(`${bind} := DBMS_LOB.SUBSTR(${local}, 8000, 1); -- first 8000 characters`); }
      return local;
    }
    if (type && !(type === 'REFCURSOR' && input)) { types[key] = type; return bind; }
    const declared = type === 'REFCURSOR' ? 'SYS_REFCURSOR' : localType(sourceType) || (/^[A-Z][\w$#]*(\.[A-Z][\w$#]*)*$/i.test(sourceType || '') ? sourceType : `/* type of ${parameterName} */`);
    declarations.push(`${local} ${declared}; -- ${String(sourceType || 'unknown type').replace(/[\r\n]/g, ' ')}${input ? ': set a value before the call' : ''}`);
    return local;
  };
  const result = isFunction ? value('RESULT', routine.returnType, 'OUT', 'RESULT') : '';
  for (const [index, item] of (routine.parameters || []).entries()) {
    const mode = item.mode === 'IN/OUT' ? 'IN OUT' : item.mode;
    // The default of an omitted argument would be lost behind a NULL bind, so it stays a comment until someone wants it.
    if (item.optional && mode === 'IN') {
      const type = scalarType(item.type), text = type && type !== 'REFCURSOR' ? value(item.name, item.type, mode, `P${index + 1}`) : `/* ${String(item.type || 'value').replace(/[\r\n]|\*\//g, ' ')} */`;
      optional.push(`${objectIdentifier(item.name)} => ${text}`);
    }
    else required.push(`${objectIdentifier(item.name)} => ${value(item.name, item.type, mode, `P${index + 1}`)}`);
  }
  const lines = [...required.map((text, index) => `    ${index ? ', ' : '  '}${text}`), ...optional.map((text, index) => `    -- ${index || required.length ? ', ' : '  '}${text}   (has a default)`)];
  const block = items => items.map(line => `  ${line}\n`).join('');
  const sql = `${declarations.length ? `DECLARE\n${block(declarations)}` : ''}BEGIN\n${block(before)}  ${result ? `${result} := ` : ''}${target}${lines.length ? `(\n${lines.join('\n')}\n  )` : ''};\n${block(after)}END;\n/\n`;
  return { sql, testWindow: { types, target: { owner: object.owner, name: object.name, type: object.type === 'PACKAGE' ? 'PACKAGE BODY' : object.type } } };
}
