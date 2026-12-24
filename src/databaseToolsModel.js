// Pure helpers of the database tools: session tree, sizes, durations and SQL drafts. Nothing here talks to Oracle.
export const quoteName=name=>`"${String(name).replaceAll('"','""')}"`;
const literal=value=>`'${String(value).replaceAll("'","''")}'`;

export function formatBytes(value) {
  if(value==null||!Number.isFinite(Number(value)))return '';
  let size=Number(value),unit=0;const units=['B','KB','MB','GB','TB','PB'];
  while(size>=1024&&unit<units.length-1){size/=1024;unit++}
  return `${size>=100||unit===0?Math.round(size):size.toFixed(1)} ${units[unit]}`;
}
export function formatMs(value) {
  if(value==null||!Number.isFinite(Number(value)))return '';
  const ms=Number(value);if(ms<1000)return `${ms<10?ms.toFixed(1):Math.round(ms)} ms`;
  const seconds=ms/1000;if(seconds<60)return `${seconds.toFixed(1)} s`;
  return formatSeconds(seconds);
}
export function formatSeconds(value) {
  if(value==null||!Number.isFinite(Number(value)))return '';
  const total=Math.round(Number(value)),h=Math.floor(total/3600),m=Math.floor(total%3600/60),s=total%60;
  return h?`${h} h ${m} m`:m?`${m} m ${s} s`:`${s} s`;
}
export const sessionKey=session=>`${session.inst_id}:${session.sid}`;

// Blocking sessions first, each followed by the sessions that wait for it; the rest keep Oracle's order.
export function sessionTree(sessions) {
  const byKey=new Map(sessions.map(item=>[sessionKey(item),item])),children=new Map(),rows=[],seen=new Set();
  const blocker=item=>item.blocking_session==null?null:`${item.blocking_instance??item.inst_id}:${item.blocking_session}`;
  for(const item of sessions){const key=blocker(item);if(key&&byKey.has(key))children.set(key,[...(children.get(key)||[]),item])}
  const count=(key,path=new Set())=>path.has(key)?0:(children.get(key)||[]).reduce((sum,item)=>sum+1+count(sessionKey(item),new Set(path).add(key)),0);
  const visit=(item,depth)=>{const key=sessionKey(item);if(seen.has(key))return;seen.add(key);rows.push({...item,depth,blocks:count(key),waits:blocker(item)!=null});for(const child of children.get(key)||[])visit(child,depth+1)};
  const roots=sessions.filter(item=>children.has(sessionKey(item))&&!(blocker(item)&&byKey.has(blocker(item))));
  for(const root of roots.sort((a,b)=>count(sessionKey(b))-count(sessionKey(a))))visit(root,0);
  // A deadlock has no root: any member can start it.
  for(const item of sessions)if(children.has(sessionKey(item)))visit(item,0);
  for(const item of sessions)visit(item,0);
  return rows;
}
export function filterRows(rows,query,fields) {
  const words=query.trim().toLowerCase().split(/\s+/).filter(Boolean);
  return words.length?rows.filter(row=>{const text=fields.map(field=>row[field]??'').join(' ').toLowerCase();return words.every(word=>text.includes(word))}):rows;
}
export function sortRows(rows,field,direction) {
  if(!field)return rows;
  const factor=direction==='desc'?-1:1,number=value=>typeof value==='number'?value:typeof value==='string'&&/^-?\d+(\.\d+)?$/.test(value)?Number(value):NaN;
  return [...rows].sort((a,b)=>{
    const x=a[field],y=b[field];if(x==null||x==='')return y==null||y===''?0:1;if(y==null||y==='')return -1;
    const nx=number(x),ny=number(y);return factor*(Number.isNaN(nx)||Number.isNaN(ny)?String(x).localeCompare(String(y)):nx-ny);
  });
}
export function jobDraft(job,action) {
  const name=literal(`${quoteName(job.owner)}.${quoteName(job.name)}`);
  const call={run:`DBMS_SCHEDULER.RUN_JOB(job_name => ${name}, use_current_session => FALSE)`,stop:`DBMS_SCHEDULER.STOP_JOB(job_name => ${name})`,
    enable:`DBMS_SCHEDULER.ENABLE(name => ${name})`,disable:`DBMS_SCHEDULER.DISABLE(name => ${name})`}[action];
  if(!call)throw Error('Unknown job action.');
  return `BEGIN\n  ${call};\nEND;\n/\n`;
}
export function storageDraft(kind,owner,item) {
  const table=`${quoteName(owner)}.${quoteName(item.name)}`;
  if(kind==='statistics')return `BEGIN\n  DBMS_STATS.GATHER_TABLE_STATS(ownname => ${literal(quoteName(owner))}, tabname => ${literal(quoteName(item.name))}, cascade => TRUE);\nEND;\n/\n`;
  if(kind==='rebuild')return `ALTER INDEX ${table} REBUILD;\n`;
  if(kind==='restore')return `FLASHBACK TABLE ${quoteName(item.name)} TO BEFORE DROP;\n`;
  throw Error('Unknown storage action.');
}
// Finds where the searched text stands in a result line, to mark it.
export function markMatch(text,term,caseSensitive=false) {
  const at=caseSensitive?text.indexOf(term):text.toLowerCase().indexOf(term.toLowerCase());
  return at<0?[text,'','']:[text.slice(0,at),text.slice(at,at+term.length),text.slice(at+term.length)];
}
