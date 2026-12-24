// Reads Oracle's plan rows into a tree, points out what usually costs time, and compares two plans.
function cell(row,columns,field) {
  const index=columns.findIndex(column=>String(column.name).toUpperCase()===field);return index<0?null:row?.[index]??null;
}
export function makePlanTree(result) {
  const columns=result?.columns||[],read=(row,field)=>cell(row,columns,field);
  const nodes=(result?.rows||[]).map((row,index)=>({
    id:read(row,'ID')??index,parentId:read(row,'PARENT_ID'),operation:String(read(row,'OPERATION')??'Operation').trim(),options:read(row,'OPTIONS'),object:read(row,'OBJECT_NAME'),owner:read(row,'OBJECT_OWNER'),
    cost:read(row,'COST'),rows:read(row,'CARDINALITY'),bytes:read(row,'BYTES'),alias:read(row,'OBJECT_ALIAS'),access:read(row,'ACCESS_PREDICATES'),filter:read(row,'FILTER_PREDICATES'),
    cpuCost:read(row,'CPU_COST'),ioCost:read(row,'IO_COST'),seconds:read(row,'TIME'),temp:read(row,'TEMP_SPACE'),partitionStart:read(row,'PARTITION_START'),partitionStop:read(row,'PARTITION_STOP'),children:[]
  }));
  const byId=new Map(nodes.map(node=>[String(node.id),node])),roots=[];
  for(const node of nodes){const parent=node.parentId==null?null:byId.get(String(node.parentId));if(parent&&parent!==node)parent.children.push(node);else roots.push(node)}
  return roots;
}
export function planNodes(roots) {
  const all=[],visit=(node,depth,seen)=>{if(seen.has(node))return;all.push({node,depth});const next=new Set(seen).add(node);node.children.forEach(child=>visit(child,depth+1,next))};
  roots.forEach(root=>visit(root,0,new Set()));return all;
}
const place=node=>node.object||node.operation;
export function planAdvice(roots) {
  const advice=[],add=(node,level,text)=>advice.push({id:node.id,level,text});
  for(const {node} of planNodes(roots)){
    const step=`${node.operation} ${node.options||''}`.toUpperCase(),predicates=[node.access,node.filter].filter(Boolean).join(' AND ');
    if(/CARTESIAN/.test(step))add(node,'warning','Joins every row of one side with every row of the other. Check for a missing join condition.');
    if(/^TABLE ACCESS.*FULL/.test(step)&&node.filter)add(node,'note',`Reads all of ${place(node)} and then keeps the rows where ${node.filter}. An index can help when few rows match.`);
    if(/SYS_OP_C2C|TO_NUMBER\("|INTERNAL_FUNCTION\("/.test(predicates))add(node,'warning',`Oracle converts a column of ${place(node)} before comparing it, so a normal index on it is not used. Compare with a value of the column's own type.`);
    if(/PARTITION \w+ ALL/.test(step))add(node,'note','Reads every partition. A condition on the partition key would skip the others.');
    if(/INDEX.*SKIP SCAN/.test(step))add(node,'note',`Uses ${place(node)} without a condition on its first column.`);
    if(Number(node.temp)>0)add(node,'note',`Expects to use ${Math.max(1,Math.round(Number(node.temp)/1048576))} MB of temporary space.`);
  }
  return advice;
}
const line=({node,depth})=>`${'  '.repeat(depth)}${node.operation}${node.options?` ${node.options}`:''}${node.object?` ${node.object}`:''}`;
// The longest common run of steps stays; the rest is marked as gone or new.
export function comparePlans(before,after) {
  const a=planNodes(before),b=planNodes(after),x=a.map(line),y=b.map(line);
  if(x.length*y.length>4_000_000)return null;
  const size=Array.from({length:x.length+1},()=>new Uint32Array(y.length+1));
  for(let i=x.length-1;i>=0;i--)for(let j=y.length-1;j>=0;j--)size[i][j]=x[i]===y[j]?size[i+1][j+1]+1:Math.max(size[i+1][j],size[i][j+1]);
  const rows=[];let i=0,j=0;
  while(i<x.length||j<y.length){
    if(i<x.length&&j<y.length&&x[i]===y[j])rows.push({kind:'same',text:x[i],before:a[i++].node.cost,after:b[j++].node.cost});
    else if(j>=y.length||i<x.length&&size[i+1][j]>=size[i][j+1])rows.push({kind:'gone',text:x[i],before:a[i++].node.cost,after:null});
    else rows.push({kind:'new',text:y[j],before:null,after:b[j++].node.cost});
  }
  return {rows,costBefore:before[0]?.cost??null,costAfter:after[0]?.cost??null,same:rows.every(row=>row.kind==='same')};
}
