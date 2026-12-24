// Places the tables of a schema for the diagram: parents to the left of the tables that refer to them.
const HEAD=28,ROW=18,PAD=8,GAP_X=88,GAP_Y=28;
export const diagramLimit=80;

export function tableRelations(tables) {
  const names=new Set(tables.map(table=>table.name));
  return tables.flatMap(table=>table.constraints.filter(item=>item.type==='R'&&names.has(item.refTable)).map(item=>({from:table.name,to:item.refTable,name:item.name,columns:item.columns,refColumns:item.refColumns,
    optional:item.columns.some(column=>table.columns.find(entry=>entry.name===column)?.nullable),
    // One row at most on the referring side when its columns are a key of their own.
    unique:table.constraints.some(key=>['P','U'].includes(key.type)&&key.columns.length&&key.columns.every(column=>item.columns.includes(column)))})));
}
// The chosen table and every table within the given number of foreign keys, in either direction.
export function neighborhood(tables,start,depth) {
  const relations=tableRelations(tables),found=new Set([start]);let edge=[start];
  for(let step=0;step<depth&&edge.length;step++){
    const next=[];for(const {from,to} of relations)for(const [a,b] of [[from,to],[to,from]])if(edge.includes(a)&&!found.has(b)){found.add(b);next.push(b)}
    edge=next;
  }
  return tables.filter(table=>found.has(table.name));
}
export function shownColumns(table,mode) {
  if(mode==='names')return [];
  if(mode==='all')return table.columns;
  const keys=new Set(table.constraints.filter(item=>['P','R'].includes(item.type)).flatMap(item=>item.columns));
  return table.columns.filter(column=>keys.has(column.name));
}
export function layoutDiagram(tables,mode='keys') {
  const relations=tableRelations(tables),parents=new Map(tables.map(table=>[table.name,[]]));
  for(const {from,to} of relations)if(from!==to)parents.get(from).push(to);
  const rank=new Map(),path=new Set();
  const place=name=>{if(rank.has(name))return rank.get(name);if(path.has(name))return -1;path.add(name);const value=Math.max(-1,...parents.get(name).map(place))+1;path.delete(name);rank.set(name,value);return value};
  for(const table of tables)place(table.name);
  const linked=new Set(relations.filter(item=>item.from!==item.to).flatMap(item=>[item.from,item.to]));
  const boxes=new Map(tables.map(table=>{
    const columns=shownColumns(table,mode),keys=new Set(table.constraints.filter(item=>item.type==='P').flatMap(item=>item.columns)),foreign=new Set(table.constraints.filter(item=>item.type==='R').flatMap(item=>item.columns));
    const rows=columns.map(column=>({name:column.name,type:column.type,key:keys.has(column.name),foreign:foreign.has(column.name),required:!column.nullable}));
    const width=Math.min(360,Math.max(140,table.name.length*8+32,...rows.map(row=>(row.name.length+row.type.length)*7+60)));
    return [table.name,{name:table.name,rows,width,height:HEAD+(rows.length?rows.length*ROW+PAD:0),x:0,y:0}];
  }));
  const layers=[];for(const table of tables)if(linked.has(table.name))(layers[rank.get(table.name)]??=[]).push(table.name);
  // Two sweeps that pull each table towards the middle of its neighbours remove most crossings.
  const near=new Map([...linked].map(name=>[name,relations.flatMap(item=>item.from===name?[item.to]:item.to===name?[item.from]:[])]));
  const filled=layers.filter(Boolean);for(const layer of filled)layer.sort((a,b)=>a.localeCompare(b));
  for(let sweep=0;sweep<4;sweep++){
    const position=new Map(filled.flatMap(layer=>layer.map((name,index)=>[name,index/layer.length])));
    const middle=name=>{const values=near.get(name).map(other=>position.get(other));return values.reduce((sum,value)=>sum+value,0)/values.length};
    for(const layer of sweep%2?[...filled].reverse():filled){const order=new Map(layer.map(name=>[name,middle(name)]));layer.sort((a,b)=>order.get(a)-order.get(b)||a.localeCompare(b));layer.forEach((name,index)=>position.set(name,index/layer.length))}
  }
  let x=16,bottom=16;const heights=filled.map(layer=>layer.reduce((sum,name)=>sum+boxes.get(name).height+GAP_Y,-GAP_Y)),tallest=Math.max(0,...heights);
  filled.forEach((layer,index)=>{let y=16+(tallest-heights[index])/2,width=0;for(const name of layer){const box=boxes.get(name);box.x=x;box.y=y;y+=box.height+GAP_Y;width=Math.max(width,box.width)}x+=width+GAP_X;bottom=Math.max(bottom,y)});
  // Tables without foreign keys fill rows below.
  const wide=Math.max(x-GAP_X,1000);let left=16,top=filled.length?bottom+GAP_Y:16,line=0,right=x-GAP_X;
  for(const table of tables.filter(item=>!linked.has(item.name)).sort((a,b)=>a.name.localeCompare(b.name))){const box=boxes.get(table.name);if(left>16&&left+box.width>wide){left=16;top+=line+GAP_Y;line=0}box.x=left;box.y=top;left+=box.width+GAP_Y;line=Math.max(line,box.height);right=Math.max(right,box.x+box.width);bottom=Math.max(bottom,box.y+box.height)}
  const rowY=(box,column)=>{const index=box.rows.findIndex(row=>row.name===column);return box.y+(index<0?HEAD/2:HEAD+index*ROW+ROW/2)};
  const lines=relations.map(item=>{
    const from=boxes.get(item.from),to=boxes.get(item.to),y1=rowY(from,item.columns[0]),y2=rowY(to,item.refColumns[0]);
    if(from===to){const edge=from.x+from.width;return {...item,path:`M ${edge} ${y1} C ${edge+40} ${y1}, ${edge+40} ${y2===y1?y2-14:y2}, ${edge} ${y2===y1?y2-14:y2}`,x1:edge,y1,x2:edge,y2,side:1}}
    const forward=from.x>=to.x+to.width,x1=forward?from.x:from.x+from.width,x2=forward||from.x<=to.x&&to.x<from.x+from.width?to.x+to.width:to.x,bend=Math.max(28,Math.abs(x1-x2)/2),a=forward?x1-bend:x1+bend,b=x2===to.x?x2-bend:x2+bend;
    return {...item,path:`M ${x1} ${y1} C ${a} ${y1}, ${b} ${y2}, ${x2} ${y2}`,x1,y1,x2,y2,side:forward?-1:1};
  });
  return {boxes:[...boxes.values()],lines,width:Math.ceil(right+56),height:Math.ceil(bottom+16),head:HEAD,row:ROW};
}
