import { lexOracle } from './oracleLexer.js';
import { directiveAt } from './sqlPlus.js';

// Statements that keep their semicolons: 'block' and 'java' end at a slash line, 'with' (a query that declares its own
// functions) at the first semicolon after those declarations.
export function plsqlKind(text, start = 0) {
  let at=start;
  const label=/^<<\s*(?:"(?:[^"]|"")+"|[\w$#]+)\s*>>/.exec(text.slice(at));
  if(label)at+=label[0].length;
  const word=()=>{
    while(at<text.length){
      if(/\s/.test(text[at])){at++;continue;}
      if(text.startsWith('--',at)){const end=text.indexOf('\n',at+2);at=end<0?text.length:end+1;continue;}
      if(text.startsWith('/*',at)){const end=text.indexOf('*/',at+2);at=end<0?text.length:end+2;continue;}
      break;
    }
    const match=/^[A-Za-z_$#][A-Za-z0-9_$#]*/.exec(text.slice(at));
    if(!match)return '';
    at+=match[0].length;return match[0].toUpperCase();
  };
  let first=word();
  const types=['PROCEDURE','FUNCTION','PACKAGE','TRIGGER','TYPE'];
  if(['DECLARE','BEGIN',...types].includes(first))return 'block';
  if(first==='WITH'){
    if(!['FUNCTION','PROCEDURE'].includes(word()))return '';
    const name=word();return name&&name!=='AS'||!name&&text[at]==='"'?'with':'';
  }
  if(first!=='CREATE')return '';
  first=word();
  if(first==='OR'){if(word()!=='REPLACE')return '';first=word();}
  if(first==='AND'){word();first=word();}
  if(first==='NOFORCE')first=word();
  if(first==='JAVA')return word()==='SOURCE'?'java':'';
  if(['EDITIONABLE','NONEDITIONABLE'].includes(first))first=word();
  return types.includes(first)?'block':'';
}

// Where the query of WITH FUNCTION … starts: after an END that closes every block and is not followed by another declaration.
function queryAfterDeclarations(text, start) {
  const tokens=lexOracle(text.slice(start)).filter(token=>token.kind!=='comment'),word=at=>tokens[at]?.kind==='identifier'&&!tokens[at].quoted?tokens[at].value.toUpperCase():'';
  for(let at=1,depth=0;at<tokens.length;at++){
    const value=word(at);if(tokens[at-1].value==='.')continue;
    if(value==='END'){
      depth--;if(['IF','LOOP','CASE'].includes(word(at+1)))at++;
      if(depth>0)continue;
      while(at<tokens.length&&tokens[at].value!==';')at++;
      if(at+1<tokens.length&&!['FUNCTION','PROCEDURE','BEGIN','PRAGMA'].includes(word(at+1)))return start+tokens[at+1].start;
    }else if(['BEGIN','CASE','IF','LOOP'].includes(value))depth++;
  }
  return text.length;
}

// Statement ranges share offsets with Monaco's model, including comments and literals.
export function getSqlStatements(text, options = {}) {
  const statements = [];
  let start = null, plsql = '', query = 0;
  const finish = (end) => {
    if (start !== null && text.slice(start, end).trim()) statements.push({ start, end, sql: text.slice(start, end).trim() });
    start = null; plsql = '';
  };
  for (let i = 0; i < text.length;) {
    const ch = text[i], next = text[i + 1];
    if (/\s/.test(ch)) { i++; continue; }
    if (plsql === 'java') { // Java has its own quotes and comments; only the slash line counts.
      const slash = /^[ \t]*\/[ \t]*\r?$/gm; slash.lastIndex = text.indexOf('\n', i) + 1 || text.length;
      const end = slash.exec(text); finish(end ? end.index : text.length); i = end ? end.index + end[0].length : text.length; continue;
    }
    if (ch === '-' && next === '-') { const end = text.indexOf('\n', i + 2); i = end < 0 ? text.length : end + 1; continue; }
    if (ch === '/' && next === '*') { const end = text.indexOf('*/', i + 2); i = end < 0 ? text.length : end + 2; continue; }
    const lineStart = start === null || ch === '/' ? text.lastIndexOf('\n', i - 1) + 1 : 0;
    const lineEnd = ch === '/' ? text.indexOf('\n', i) : 0;
    const endOfLine = lineEnd < 0 ? text.length : lineEnd;
    if (ch === '/' && text.slice(lineStart, endOfLine).trim() === '/') { finish(i); i = endOfLine; continue; }
    if (start === null && text.slice(lineStart, i).trim() === '') {
      const directive = directiveAt(text, i);
      if (directive) {
        if (options.directives) statements.push({ start: i, end: directive.end, sql: text.slice(i, directive.end).trim(), directive });
        i = directive.end; continue;
      }
    }
    if (start === null) {
      if (ch === ';') { i++; continue; }
      start = i;
      plsql = plsqlKind(text, i);
      if (plsql === 'java') continue;
      if (plsql === 'with') query = queryAfterDeclarations(text, i);
    }
    if ((ch === 'q' || ch === 'Q') && next === "'" && text[i + 2]) {
      const open = text[i + 2], close = ({ '[': ']', '{': '}', '(': ')', '<': '>' })[open] || open;
      const end = text.indexOf(close + "'", i + 3); i = end < 0 ? text.length : end + 2; continue;
    }
    if (ch === "'" || ch === '"') {
      const quote = ch; i++;
      while (i < text.length) { if (text[i] === quote) { if (text[i + 1] === quote) { i += 2; continue; } i++; break; } i++; }
      continue;
    }
    if (ch === ';' && (!plsql || plsql === 'with' && i >= query)) finish(i + 1);
    i++;
  }
  finish(text.length);
  return statements;
}

export function getStatementAtCursor(text, cursor) {
  const statements = getSqlStatements(text);
  return (statements.find((item) => item.end === cursor) || statements.find((item) => cursor < item.end) || statements.at(-1))?.sql || '';
}
