import test from 'node:test';
import assert from 'node:assert/strict';
import {oracleDiagnostics} from '../src/oracleDiagnostics.js';
const found=sql=>oracleDiagnostics(sql).filter(item=>item.source==='SQL inspection').map(item=>[sql.slice(item.start,item.end),item.message.split(' ').slice(0,3).join(' ')]);
const quiet=sql=>assert.deepEqual(found(sql),[],sql);
test('UPDATE and DELETE without WHERE are pointed out only as statements',()=>{
  assert.equal(found('DELETE FROM t;')[0][0],'DELETE');assert.equal(found('begin update t set a=1; end;').length,1);
  assert.equal(found('update t set a=(select max(b) from c where c.x=1)').length,1);
  for(const sql of ['delete t where a=1','update t set a=1 where b=2','select 1 from t for update of a','merge into t using s on (t.a=s.a) when matched then update set b=1 delete where b=2','create table c (a number references p on delete cascade)','create trigger x before update or delete on t begin run; end;','grant update, delete on t to u','delete from t where current of c',"select 'delete from t' from dual"])quiet(sql);
});
test('swallowed exceptions, NOT IN with a subquery and leading wildcards',()=>{
  assert.equal(found('begin a; exception when others then null; end;')[0][0],'others');quiet('begin a; exception when others then null; raise; end;');quiet('begin a; exception when no_data_found then null; end;');
  assert.equal(found('select a from t where a not in (select b from u)').length,1);quiet('select a from t where a not in (1,2)');
  assert.equal(found("select a from t where a like '%x'").length,1);quiet("select a from t where a like 'x%'");
});
test('comma joins without any condition',()=>{
  assert.equal(found('select t.a, u.b from t, u').length,1);assert.equal(found('select a from t, u order by a').length,1);
  for(const sql of ['select a from t, u where t.a=u.a','select a, b from t','select a from t, table(t.items)','select extract(year from d), b from t','select a from t, lateral (select 1 x from dual)','select trim(both from a), b from t'])quiet(sql);
});
test('locals that are never used',()=>{
  assert.deepEqual(found('declare a number; b number := 1; begin b := 2; end;').map(item=>item[0]),['a']);
  assert.deepEqual(found('create or replace procedure p(x in number) is v_gone varchar2(10); begin run(x); end;').map(item=>item[0]),['v_gone']);
  for(const sql of ['create package p is limit_value number; end;','declare cursor c is select a from t; begin for r in c loop run(r.a); end loop; end;','declare type t is record (a number, b number); v t; begin v.a := 1; end;','declare pragma autonomous_transaction; begin commit; end;','create type t as object (a number, b number);','create view v as select a from t',"declare a number; begin execute immediate 'x' into a; end;"])quiet(sql);
});
test('unfinished text gets no inspections',()=>quiet("delete from t; select ('"));
