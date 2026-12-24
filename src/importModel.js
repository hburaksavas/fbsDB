// Column mapping and the CREATE TABLE draft of the file import. Reading the file and loading the rows happen in the host.
import {quoteName as q} from './databaseToolsModel.js';

const plain=name=>String(name).normalize('NFD').replace(/[\u0300-\u036f]/g,'').replaceAll('ı','i').toLowerCase().replace(/[^a-z0-9]/g,'');
export const isDateType=type=>/^(DATE|TIMESTAMP)/.test(type||'');
export const isNumberType=type=>['NUMBER','FLOAT','BINARY_FLOAT','BINARY_DOUBLE'].includes(type);
export const commonFormats=['YYYY-MM-DD','YYYY-MM-DD HH24:MI:SS','YYYY-MM-DD"T"HH24:MI:SS','YYYY-MM-DD HH24:MI:SS.FF','DD.MM.YYYY','DD.MM.YYYY HH24:MI:SS','DD/MM/YYYY','MM/DD/YYYY','DD-MON-YYYY'];

// Same names first; a file without a header row is taken in the order of the table.
export function suggestMapping(fileColumns,tableColumns,header=true) {
  const writable=tableColumns.filter(column=>column.writable!==false),used=new Set();
  return fileColumns.map((column,index)=>{
    const target=header?writable.find(item=>!used.has(item.name)&&plain(item.name)===plain(column.name)):writable[index];
    if(target)used.add(target.name);
    return mappingFor(column,index,target);
  });
}
export function mappingFor(column,index,target) {
  const date=isDateType(target?.type);
  return {source:index,target:target?.name||'',type:target?.type||'',format:date?column.format||(target.type==='DATE'?'YYYY-MM-DD HH24:MI:SS':'YYYY-MM-DD HH24:MI:SS.FF'):'',decimalComma:Boolean(column.decimalComma),trim:true};
}
export function mappingProblems(mapping,fileColumns,tableColumns) {
  const problems=[],chosen=mapping.filter(item=>item.target),names=new Set();
  if(!chosen.length)problems.push('Choose at least one target column.');
  for(const item of chosen){
    if(names.has(item.target))problems.push(`${item.target} is chosen twice.`);names.add(item.target);
    if(isDateType(item.type)&&!item.format.trim())problems.push(`Enter a date format for ${item.target}.`);
  }
  for(const column of tableColumns)if(column.nullable===false&&!column.hasDefault&&column.writable!==false&&!names.has(column.name))problems.push(`${column.name} is required but not filled.`);
  return problems;
}
export const mappingWarnings=(mapping,fileColumns)=>mapping.filter(item=>item.target).flatMap(item=>{
  const column=fileColumns[item.source];
  if(isNumberType(item.type)&&column.type!=='NUMBER'&&column.length)return [`${column.name} does not look like a number for ${item.target}.`];
  if(isDateType(item.type)&&!['DATE','TIMESTAMP'].includes(column.type)&&column.length)return [`${column.name} does not look like a date for ${item.target}.`];
  return [];
});
export const importColumns=mapping=>mapping.filter(item=>item.target).map(({source,target,format,decimalComma,trim})=>({source,name:target,format:format||null,decimalComma,trim}));

// Oracle-style names: letters, digits and underscores, at most 128 characters, unique.
export function columnNames(columns) {
  const used=new Set();
  return columns.map((column,index)=>{
    let name=String(column.name).normalize('NFD').replace(/[\u0300-\u036f]/g,'').replaceAll('ı','i').toUpperCase().replace(/[^A-Z0-9]+/g,'_').replace(/^_+|_+$/g,'').slice(0,120)||`COLUMN_${index+1}`;
    if(/^\d/.test(name))name='C_'+name;
    let unique=name;for(let copy=2;used.has(unique);copy++)unique=`${name}_${copy}`;used.add(unique);return unique;
  });
}
export function createTableDraft(owner,table,columns,sampled,more) {
  const names=columnNames(columns),size=length=>[10,20,50,100,200,500,1000,2000,4000].find(step=>step>=length*(more?1.5:1))||4000;
  const type=column=>column.type==='NUMBER'?'NUMBER':column.type==='DATE'?'DATE':column.type==='TIMESTAMP'?'TIMESTAMP(6)':column.length>4000?'CLOB':`VARCHAR2(${size(column.length)} CHAR)`;
  return `-- Types were guessed from the first ${sampled} rows of the file. Check them, run the statement, then import the file into the table.\nCREATE TABLE ${owner?`${q(owner)}.`:''}${q(table)} (\n  ${columns.map((column,index)=>`${q(names[index])} ${type(column)}`).join(',\n  ')}\n);\n`;
}
