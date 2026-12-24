import test from 'node:test';
import assert from 'node:assert/strict';
import {layoutDiagram,neighborhood,shownColumns,tableRelations} from '../src/schemaDiagram.js';

const table=(name,parents=[],unique=false)=>({name,columns:[{name:'ID',type:'NUMBER',nullable:false},...parents.map(parent=>({name:parent+'_ID',type:'NUMBER',nullable:true})),{name:'NOTE',type:'CLOB',nullable:true}],
  constraints:[{type:'P',columns:['ID']},...parents.map(parent=>({type:'R',name:name+'_'+parent,columns:[parent+'_ID'],refTable:parent,refColumns:['ID']})),...(unique?[{type:'U',columns:[parents[0]+'_ID']}]:[])]});
const overlap=boxes=>boxes.some((a,i)=>boxes.some((b,j)=>j>i&&a.x<b.x+b.width&&b.x<a.x+a.width&&a.y<b.y+b.height&&b.y<a.y+a.height));

test('parents stand left of the tables that refer to them and no boxes overlap',()=>{
  const plan=layoutDiagram([table('ORDERS',['CUSTOMER']),table('CUSTOMER'),table('LINES',['ORDERS','ITEM']),table('ITEM'),table('ALONE'),table('ALONE2')],'all'),box=name=>plan.boxes.find(item=>item.name===name);
  assert.ok(box('CUSTOMER').x<box('ORDERS').x&&box('ORDERS').x<box('LINES').x);assert.equal(overlap(plan.boxes),false);
  assert.ok(plan.boxes.every(item=>item.x+item.width<=plan.width&&item.y+item.height<=plan.height));assert.equal(plan.lines.length,3);
});
test('self references and cycles are placed',()=>{
  const plan=layoutDiagram([table('A',['B']),table('B',['A']),table('T',['T'])]);assert.equal(plan.boxes.length,3);assert.equal(overlap(plan.boxes),false);assert.ok(plan.lines.every(line=>!/NaN|undefined/.test(line.path)));
});
test('relations know whether they are optional and unique',()=>{
  const [relation]=tableRelations([table('P'),table('C',['P'],true)]);assert.deepEqual([relation.from,relation.to,relation.optional,relation.unique],['C','P',true,true]);
});
test('the neighbourhood grows by foreign keys and columns follow the mode',()=>{
  const tables=[table('A'),table('B',['A']),table('C',['B']),table('D')];
  assert.deepEqual(neighborhood(tables,'A',1).map(item=>item.name),['A','B']);assert.deepEqual(neighborhood(tables,'A',2).map(item=>item.name),['A','B','C']);
  assert.deepEqual(shownColumns(tables[1],'keys').map(item=>item.name),['ID','A_ID']);assert.equal(shownColumns(tables[1],'names').length,0);
});
