import test from 'node:test';
import assert from 'node:assert/strict';
import {columnNames,createTableDraft,importColumns,mappingProblems,mappingWarnings,suggestMapping} from '../src/importModel.js';

const file=[{name:'Sipariş No',type:'NUMBER',length:4},{name:'born',type:'DATE',format:'DD.MM.YYYY',length:10},{name:'extra',type:'VARCHAR2',length:9}];
const table=[{name:'SIPARIS_NO',type:'NUMBER',nullable:false},{name:'BORN',type:'DATE',nullable:true},{name:'STATE',type:'VARCHAR2',nullable:false},{name:'KIND',type:'VARCHAR2',nullable:false,hasDefault:true},{name:'CALC',type:'NUMBER',writable:false,nullable:false}];
test('columns are matched by name without accents, and by order without a header',()=>{
  assert.deepEqual(suggestMapping(file,table).map(item=>item.target),['SIPARIS_NO','BORN','']);assert.equal(suggestMapping(file,table)[1].format,'DD.MM.YYYY');
  assert.deepEqual(suggestMapping(file,table,false).map(item=>item.target),['SIPARIS_NO','BORN','STATE']);
});
test('problems name required columns, duplicates and missing formats',()=>{
  const mapping=suggestMapping(file,table);assert.deepEqual(mappingProblems(mapping,file,table),['STATE is required but not filled.']);
  mapping[1].format='';mapping[2]={...mapping[2],target:'SIPARIS_NO'};const problems=mappingProblems(mapping,file,table);assert.ok(problems.some(text=>/twice/.test(text))&&problems.some(text=>/date format/.test(text)));
  assert.match(mappingWarnings([{source:2,target:'BORN',type:'DATE'}],file)[0],/does not look like a date/);
});
test('only mapped columns are sent',()=>{assert.deepEqual(importColumns(suggestMapping(file,table)).map(item=>[item.source,item.name]),[[0,'SIPARIS_NO'],[1,'BORN']])});
test('the CREATE TABLE draft uses valid unique names and roomy types',()=>{
  assert.deepEqual(columnNames([{name:'2024 tutarı'},{name:'a b'},{name:'a-b'},{name:'***'}]),['C_2024_TUTARI','A_B','A_B_2','COLUMN_4']);
  const sql=createTableDraft('HR','T',[...file,{name:'long',type:'VARCHAR2',length:9000}],3,true);assert.match(sql,/"SIPARIS_NO" NUMBER,\n  "BORN" DATE,\n  "EXTRA" VARCHAR2\(20 CHAR\),\n  "LONG" CLOB/);
});
