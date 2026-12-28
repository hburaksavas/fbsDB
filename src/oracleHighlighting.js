// Monaco colours SQL with one general grammar. It does not know Oracle's q'[…]' literals, so an apostrophe inside one turned
// the colours of the rest of the file inside out, and it reads [ as the start of a quoted name. This adapts it to Oracle.
const words = `ACCESSIBLE ANYDATA AUTHID AUTONOMOUS_TRANSACTION BFILE BINARY_DOUBLE BINARY_FLOAT BINARY_INTEGER BLOB BODY BOOLEAN BUILD BYTE CLOB COLLECT COMPOUND CONNECT_BY_ISLEAF CONNECT_BY_ROOT
  CONSTANT DBTIMEZONE DETERMINISTIC DUAL EDITIONABLE ELSIF ERRORS EXCEPTIONS EXCEPTION_INIT FORALL INDICES INSTANTIABLE KEEP LOCKED LOG LONG LOOP MATERIALIZED MINUS MODIFY NCLOB NEXTVAL CURRVAL NOCOPY
  NOCYCLE NONEDITIONABLE NOWAIT NUMBER NVARCHAR2 OUT PACKAGE PARALLEL_ENABLE PIPE PIPELINED PLS_INTEGER POSITIVE PURGE RAW RECORD REF REFERENCING RESULT_CACHE ROWID ROWNUM ROWTYPE SAVEPOINT SEQUENCE
  SERIALLY_REUSABLE SESSIONTIMEZONE SIBLINGS SIMPLE_INTEGER SQLCODE SQLERRM STORAGE SUBTYPE SYNONYM SYSDATE SYSTIMESTAMP SYS_REFCURSOR TABLESPACE TYPE UID UROWID VALIDATE VARCHAR2 VARRAY WITHIN XMLTYPE`.split(/\s+/);
const functions = `ADD_MONTHS BITAND CARDINALITY CHR DECODE EMPTY_BLOB EMPTY_CLOB EXTRACT GREATEST INITCAP INSTR JSON_ARRAYAGG JSON_OBJECT JSON_QUERY JSON_TABLE JSON_VALUE LAST_DAY LEAST LENGTH LISTAGG LPAD MONTHS_BETWEEN
  NEXT_DAY NUMTODSINTERVAL NUMTOYMINTERVAL NVL NVL2 RAISE_APPLICATION_ERROR RATIO_TO_REPORT REGEXP_COUNT REGEXP_INSTR REGEXP_LIKE REGEXP_REPLACE REGEXP_SUBSTR RPAD STANDARD_HASH SUBSTR SYS_CONTEXT SYS_GUID TO_CHAR
  TO_CLOB TO_DATE TO_NUMBER TO_TIMESTAMP TO_TIMESTAMP_TZ TRUNC TZ_OFFSET USERENV XMLAGG XMLELEMENT XMLTABLE`.split(/\s+/);

// Any printable character can delimit a q-quoted literal; brackets close with their pair. Each delimiter gets its own state, which survives line breaks.
const pairs = { '[': ']', '(': ')', '{': '}', '<': '>' };
const delimiters = Array.from({ length: 94 }, (_, index) => String.fromCharCode(33 + index)).filter(char => char !== "'" && !/[a-z]/.test(char));
const escaped = char => /\w/.test(char) ? char : `\\${char}`;
const stateName = char => `q${char.charCodeAt(0)}`;

export function oracleGrammar(language) {
  const literals = Object.fromEntries(delimiters.map(open => {
    const close = escaped(pairs[open] || open);
    return [stateName(open), [[new RegExp(`${close}'`), { token: 'string', next: '@pop' }], [new RegExp(`[^${close}]+`), 'string'], [/./, 'string']]];
  }));
  return {
    ...language,
    brackets: language.brackets.filter(item => item.open !== '['),
    keywords: [...new Set([...language.keywords, ...words])],
    builtinFunctions: [...new Set([...language.builtinFunctions, ...functions])],
    tokenizer: {
      ...language.tokenizer,
      ...literals,
      root: [{ include: '@oracleStrings' }, ...language.tokenizer.root],
      oracleStrings: [[/N?Q'/, { token: 'string', next: '@qOpen' }]],
      qOpen: [...delimiters.map(open => [new RegExp(escaped(open)), { token: 'string', switchTo: `@${stateName(open)}` }]), [/./, { token: 'string', next: '@pop' }]],
      complexIdentifiers: [[/"/, { token: 'identifier.quote', next: '@quotedIdentifier' }]],
      pseudoColumns: [[/\$\$[A-Za-z_]\w*/, 'predefined'], [/\$(IF|THEN|ELSE|ELSIF|END|ERROR)\b/, 'keyword']],
      numbers: [[/(\d+(\.(?!\.)\d*)?|\.\d+)(E[+-]?\d+)?[FD]?/, 'number']],
      scopes: [[/(BEGIN|CASE)\b(?![$#])/, 'keyword.block'], [/END\b(?![$#])/, 'keyword.block'], [/(WHEN|THEN)\b(?![$#])/, 'keyword.choice']],
    },
  };
}
