import test from 'node:test';
import assert from 'node:assert/strict';
import {chartData,formatTick,labelOf,niceTicks,suggestChart,timeOf,valueTicks} from '../src/resultChart.js';
import {compareResults,suggestKey} from '../src/resultComparison.js';
import {comparePlans,makePlanTree,planAdvice,planNodes} from '../src/explainPlanModel.js';

const columns=[{name:'DEPT',type:'VARCHAR2'},{name:'DAY',type:'DATE'},{name:'PAY',type:'NUMBER'},{name:'QTY',type:'NUMBER'}];
const rows=[['A','2024-02-01 00:00:00','10',1],['B','2024-01-01 00:00:00','5',2],['A','2024-01-01 00:00:00','2.5',null],['C',null,null,null]];
test('a chart is suggested from the column types',()=>{
  assert.deepEqual(suggestChart(columns),{type:'line',x:1,ys:[2],aggregate:'sum'});assert.equal(suggestChart([columns[0],columns[2]]).type,'bar');assert.equal(suggestChart([columns[2],columns[3]]).type,'scatter');
});
test('rows are grouped, ordered by time and empty values are left out, not drawn as zero',()=>{
  const bars=chartData(rows,columns,{type:'bar',x:0,ys:[2,3],aggregate:'sum'});assert.deepEqual(bars.points.map(point=>[point.label,...point.values]),[['A',12.5,1],['B',5,2]]);assert.equal(bars.skipped,1);
  const lines=chartData(rows,columns,{type:'line',x:1,ys:[2,3],aggregate:'avg'});assert.deepEqual(lines.points.map(point=>point.values),[[3.75,2],[10,1]]);assert.equal(lines.scale,'time');
  assert.deepEqual(chartData(rows,columns,{type:'bar',x:0,ys:[2],aggregate:'count'}).points.map(point=>point.values[0]),[2,1]);
});
test('dates without a time read as dates',()=>assert.equal(labelOf({kind:'temporal',value:'2024-01-05T00:00:00'}),'2024-01-05'));
test('limits are reported',()=>{const data=chartData(Array.from({length:100},(_,i)=>['K'+i,null,i,0]),columns,{type:'bar',x:0,ys:[2],aggregate:'none'});assert.deepEqual([data.points.length,data.total],[60,100])});
test('axes use round numbers and bars start at zero',()=>{
  assert.deepEqual(niceTicks(0,97),[0,20,40,60,80,100]);assert.deepEqual(niceTicks(0.1,0.3,2),[0.1,0.2,0.3]);assert.ok(niceTicks(5,5).length>1);assert.ok(niceTicks(0,0).length>1);
  assert.equal(valueTicks([{values:[90]},{values:[100]}],'bar')[0],0);assert.ok(valueTicks([{values:[90]},{values:[100]}],'line')[0]>=80);assert.equal(formatTick(1500000,[0,1500000]),'1.5M');assert.equal(formatTick(2000,[0,2000]),'2,000');
  assert.equal(timeOf('2024-01-02 03:04:05.5'),Date.UTC(2024,0,2,3,4,5,500));assert.equal(timeOf('x'),null);
});
const result=(names,data)=>({columns:names.map(name=>({name})),rows:data});
test('results are compared by key, whatever the row and column order',()=>{
  const a=result(['ID','N','OLD'],[['1','0.5','x'],['2','b','x'],['3',null,'x']]),b=result(['N','ID'],[['c','2'],['.5','1'],['d','4']]),outcome=compareResults(a,b,['ID']);
  assert.deepEqual(outcome.counts,{same:1,changed:1,removed:1,added:1});assert.deepEqual(outcome.rows.find(row=>row.status==='changed').changed,[1]);assert.deepEqual(suggestKey(a,b),['ID']);
});
test('null, empty text and codes with leading zeros stay different',()=>{
  const differs=(x,y)=>compareResults(result(['K','V'],[[1,x]]),result(['K','V'],[[1,y]]),['K']).counts.changed===1;
  assert.ok(differs(null,''));assert.ok(differs('007','7'));assert.ok(!differs('1.0','1'));assert.ok(!differs('10','10.00'));assert.ok(differs('10','1'));
});
test('repeated keys are paired and reported',()=>{const outcome=compareResults(result(['K'],[['a'],['a']]),result(['K'],[['a'],['a'],['a']]),['K']);assert.deepEqual([outcome.counts.same,outcome.counts.added,outcome.duplicates],[2,1,2])});

const planColumns=['ID','PARENT_ID','OPERATION','OPTIONS','OBJECT_NAME','COST','ACCESS_PREDICATES','FILTER_PREDICATES'].map(name=>({name}));
const plan=list=>({columns:planColumns,rows:list});
const full=plan([[0,null,'SELECT STATEMENT',null,null,9,null,null],[1,0,'TABLE ACCESS','FULL','T',9,null,'"A"=1']]),indexed=plan([[0,null,'SELECT STATEMENT',null,null,2,null,null],[1,0,'TABLE ACCESS','BY INDEX ROWID','T',2,null,null],[2,1,'INDEX','RANGE SCAN','I',1,'"A"=1',null]]);
test('plan advice names the step and stays silent on a good plan',()=>{
  assert.match(planAdvice(makePlanTree(full))[0].text,/Reads all of T/);assert.deepEqual(planAdvice(makePlanTree(indexed)),[]);
  assert.equal(planAdvice(makePlanTree(plan([[0,null,'MERGE JOIN','CARTESIAN',null,1,null,null],[1,0,'TABLE ACCESS','FULL','X',1,null,'TO_NUMBER("C")=1']]))).filter(item=>item.level==='warning').length,2);
});
test('two plans are compared step by step',()=>{
  const difference=comparePlans(makePlanTree(full),makePlanTree(indexed));assert.deepEqual(difference.rows.map(row=>row.kind).sort(),['gone','new','new','same']);assert.deepEqual([difference.costBefore,difference.costAfter,difference.same],[9,2,false]);
  assert.equal(comparePlans(makePlanTree(full),makePlanTree(full)).same,true);assert.equal(planNodes(makePlanTree(plan([[0,0,'X',null,null,1,null,null]]))).length,1);
});
