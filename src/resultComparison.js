// Compares the loaded rows of two results. Rows meet by the chosen key columns; columns meet by name.
const text=value=>value==null?null:typeof value==='object'?value.kind==='lob'?`(large value, ${value.length??value.size??'?'} long)`:value.kind==='temporal'?[value.value,value.offset,value.region].filter(Boolean).join(' '):JSON.stringify(value):String(value);
// Oracle writes the same number in more than one way across expressions: .5 and 0.5, 1 and 1.0.
const canonical=value=>{const result=text(value);return result!=null&&/^[+-]?(\d+\.?\d*|\.\d+)$/.test(result)&&!/^[+-]?0\d/.test(result)?result.replace(/^([+-]?)\./,'$10.').replace(/(\.\d*?)0+$/,'$1').replace(/\.$/,'').replace(/^\+/,'').replace(/^-0$/,'0'):result};

export function sharedColumns(a,b) {
  const used=new Set();
  return a.columns.flatMap((column,left)=>{const right=b.columns.findIndex((other,index)=>!used.has(index)&&other.name===column.name);if(right<0)return [];used.add(right);return [{name:column.name,left,right}]});
}
const unique=(rows,indexes)=>{const seen=new Set();for(const row of rows){const key=JSON.stringify(indexes.map(index=>canonical(row[index])));if(seen.has(key))return false;seen.add(key)}return true};
// The fewest leading columns that tell every row apart on both sides; all columns when none do.
export function suggestKey(a,b,shared=sharedColumns(a,b)) {
  for(const column of shared)if(unique(a.rows,[column.left])&&unique(b.rows,[column.right]))return [column.name];
  for(let count=2;count<=Math.min(6,shared.length);count++){const some=shared.slice(0,count);if(unique(a.rows,some.map(item=>item.left))&&unique(b.rows,some.map(item=>item.right)))return some.map(item=>item.name)}
  return shared.map(column=>column.name);
}
export function compareResults(a,b,keyNames) {
  const shared=sharedColumns(a,b),keys=shared.filter(column=>keyNames.includes(column.name)),rest=shared.filter(column=>!keyNames.includes(column.name));
  if(!keys.length)return {rows:[],shared,counts:{same:0,changed:0,removed:0,added:0},duplicates:0};
  const keyOf=(row,side)=>JSON.stringify(keys.map(column=>canonical(row[column[side]]))),waiting=new Map(),rows=[],counts={same:0,changed:0,removed:0,added:0};let duplicates=0;
  for(const row of b.rows){const key=keyOf(row,'right'),list=waiting.get(key);if(list){list.push(row);duplicates++}else waiting.set(key,[row])}
  const values=(row,side)=>shared.map(column=>text(row[column[side]]));
  for(const row of a.rows){
    const match=waiting.get(keyOf(row,'left'))?.shift();
    if(!match){counts.removed++;rows.push({status:'removed',before:values(row,'left'),after:null,changed:[]});continue}
    const changed=rest.filter(column=>canonical(row[column.left])!==canonical(match[column.right])).map(column=>shared.indexOf(column));
    counts[changed.length?'changed':'same']++;rows.push({status:changed.length?'changed':'same',before:values(row,'left'),after:values(match,'right'),changed});
  }
  for(const list of waiting.values())for(const row of list){counts.added++;rows.push({status:'added',before:null,after:values(row,'right'),changed:[]})}
  return {rows,shared,counts,duplicates};
}
