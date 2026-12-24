import test from 'node:test';
import assert from 'node:assert/strict';
import {columnSql,compareSchemas,sourceCreate,syncScript} from '../src/schemaCompare.js';

const column=(name,type='NUMBER',extra={})=>({name,type,nullable:true,default:null,virtual:false,identity:null,defaultOnNull:false,comment:null,...extra});
const constraint=(name,type,columns,extra={})=>({name,type,columns,condition:null,refOwner:null,refTable:null,refColumns:[],deleteRule:null,enabled:true,generated:false,...extra});
const table=(name,columns,constraints=[],indexes=[],extra={})=>({name,columns,constraints,indexes,comment:null,temporary:null,partitioned:false,...extra});
const schema=(owner,parts={})=>({owner,tables:[],views:[],sequences:[],synonyms:[],sources:[],...parts});
const by=(items,name)=>items.find(item=>item.name===name);

test('equal structures in differently named schemas are the same',()=>{
  const make=owner=>schema(owner,{tables:[table('P',[column('ID')],[constraint(owner==='A'?'SYS_C1':'SYS_C2','P',['ID'],{generated:true})]),table('C',[column('PID')],[constraint('FK','R',['PID'],{refOwner:owner,refTable:'P',refColumns:['ID'],deleteRule:'CASCADE'})])]});
  assert.ok(compareSchemas(make('A'),make('B')).every(item=>item.status==='same'));
});
test('missing, extra and different columns are found and scripted',()=>{
  const a=schema('A',{tables:[table('T',[column('ID','NUMBER',{nullable:false}),column('NAME','VARCHAR2(50 CHAR)',{default:"'x'"}),column('NEW')])]}),b=schema('B',{tables:[table('T',[column('ID'),column('NAME','VARCHAR2(20 CHAR)'),column('OLD')])]});
  const items=compareSchemas(a,b);assert.equal(items[0].status,'changed');const sql=syncScript(items,a,b);
  assert.match(sql,/^ALTER TABLE "B"\."T" ADD \("NEW" NUMBER\);$/m);assert.match(sql,/^ALTER TABLE "B"\."T" MODIFY \("ID" NOT NULL\);$/m);assert.match(sql,/MODIFY \("NAME" VARCHAR2\(50 CHAR\)\)/);assert.match(sql,/MODIFY \("NAME" DEFAULT 'x'\)/);
  assert.match(sql,/^-- ALTER TABLE "B"\."T" DROP COLUMN "OLD";$/m);
});
test('nothing that drops data stands outside a comment',()=>{
  const b=schema('B',{tables:[table('GONE',[column('ID')])],views:[{name:'V',text:'SELECT 1',hash:'1',columns:['A']}],sequences:[{name:'S'}],sources:[{name:'P',type:'PACKAGE',hash:'1'},{name:'P',type:'PACKAGE BODY',hash:'2'}]}),a=schema('A');
  const sql=syncScript(compareSchemas(a,b),a,b),drops=sql.split('\n').filter(line=>/DROP/.test(line)&&!/Remove the comment/.test(line));
  assert.equal(drops.length,4);assert.ok(drops.every(line=>line.startsWith('-- ')));
});
test('a missing table comes with its keys, comments, indexes and late foreign keys',()=>{
  const a=schema('A',{tables:[table('C',[column('ID','NUMBER',{identity:'ALWAYS',nullable:false}),column('PID','NUMBER',{comment:"it's"})],[constraint('C_PK','P',['ID']),constraint('C_FK','R',['PID'],{refOwner:'A',refTable:'P',refColumns:['ID'],deleteRule:'SET NULL'})],[{name:'IX',unique:false,type:'FUNCTION-BASED NORMAL',columns:['UPPER("X")','"PID" DESC'],visible:true}]),table('P',[column('ID')],[constraint('P_PK','P',['ID'])])]}),b=schema('B');
  const sql=syncScript(compareSchemas(a,b),a,b);
  assert.match(sql,/"ID" NUMBER GENERATED ALWAYS AS IDENTITY,/);assert.match(sql,/CONSTRAINT "C_PK" PRIMARY KEY \("ID"\)/);assert.match(sql,/IS 'it''s';/);assert.match(sql,/CREATE INDEX "B"\."IX" ON "B"\."C" \(UPPER\("X"\), "PID" DESC\);/);
  assert.ok(sql.indexOf('FOREIGN KEY')>sql.indexOf('CREATE TABLE "B"."P"'));assert.match(sql,/REFERENCES "B"\."P" \("ID"\) ON DELETE SET NULL;/);
});
test('a changed constraint is replaced and a changed view is created again',()=>{
  const make=(owner,condition,text)=>schema(owner,{tables:[table('T',[column('N')],[constraint('CK','C',['N'],{condition})])],views:[{name:'V',text,hash:text,columns:['A','B']}]});
  const a=make('A','n > 1','SELECT 1, 2 FROM dual'),b=make('B','n > 0','SELECT 3, 4 FROM dual'),sql=syncScript(compareSchemas(a,b),a,b);
  assert.ok(sql.indexOf('DROP CONSTRAINT "CK"')<sql.indexOf('ADD CONSTRAINT "CK" CHECK (n > 1)'));assert.match(sql,/CREATE OR REPLACE FORCE VIEW "B"\."V" \("A", "B"\) AS\nSELECT 1, 2 FROM dual;/);
});
test('PL/SQL is created in the target schema and names of the source schema are pointed out',()=>{
  assert.equal(sourceCreate('PACKAGE BODY hr . "Pay" AS\nEND;\n','PACKAGE BODY','B','Pay'),'CREATE OR REPLACE PACKAGE BODY "B"."Pay" AS\nEND;');
  assert.equal(sourceCreate('trigger t before insert on x begin null; end;','TRIGGER','B','T'),'CREATE OR REPLACE TRIGGER "B"."T" before insert on x begin null; end;');
  const a=schema('HR',{sources:[{name:'P',type:'PROCEDURE',hash:'1'},{name:'Q',type:'PROCEDURE',hash:'2'}]}),b=schema('B'),sql=syncScript(compareSchemas(a,b),a,b,new Map([['PROCEDURE\nP','PROCEDURE hr.p IS BEGIN hr.run; END;']]));
  const v=schema('HR',{views:[{name:'V',text:'SELECT a FROM hr.t',hash:'1',columns:['A']}]});assert.match(syncScript(compareSchemas(v,b),v,b),/VIEW V names the schema HR/);
  assert.match(sql,/CREATE OR REPLACE PROCEDURE "B"\."P" IS BEGIN hr\.run; END;\n\//);assert.match(sql,/PROCEDURE P names the schema HR/);assert.match(sql,/source of PROCEDURE Q could not be read/);
});
test('column definitions keep defaults, null handling and virtual expressions',()=>{
  assert.equal(columnSql(column('A','DATE',{default:'SYSDATE',defaultOnNull:true,nullable:false})),'"A" DATE DEFAULT ON NULL SYSDATE');
  assert.equal(columnSql(column('V','NUMBER',{virtual:true,default:'"A"+1'})),'"V" NUMBER GENERATED ALWAYS AS ("A"+1) VIRTUAL');
});
