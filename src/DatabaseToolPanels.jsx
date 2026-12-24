import {useCallback,useEffect,useMemo,useRef,useState} from 'react';
import {DatabaseTable} from './DatabaseTable.jsx';
import {filterRows,formatBytes,formatMs,formatSeconds,jobDraft,markMatch,sessionKey,sessionTree,storageDraft} from './databaseToolsModel.js';

// Runs one request at a time and keeps its answer, error and progress.
export function useRequest({call,cancel,tabId}) {
  const [state,setState]=useState({busy:false,error:'',data:null,progress:null}),run=useRef(0),alive=useRef(true);
  useEffect(()=>{alive.current=true;return()=>{alive.current=false}},[]);
  const start=useCallback(async(command,payload,{keep=true}={})=>{
    const mine=++run.current,current=()=>alive.current&&run.current===mine;
    setState(old=>({busy:true,error:'',data:keep?old.data:null,progress:null}));
    try{const data=await call(tabId,command,payload,progress=>{if(current())setState(old=>({...old,progress}))});if(current())setState({busy:false,error:'',data,progress:null});return data}
    catch(error){if(current())setState(old=>({...old,busy:false,error:error.cancelled?'Cancelled.':error.message,progress:null}));return null}
  },[call,tabId]);
  return {...state,start,stop:()=>cancel(tabId)};
}
export function RequestStatus({request,label='Reading from Oracle…'}) {
  if(request.busy)return <p className="database-status" role="status">{request.progress?`${request.progress.message} · ${request.progress.done} of ${request.progress.total}`:label} <button type="button" className="button-secondary" onClick={request.stop}>Cancel</button></p>;
  return request.error?<p className="database-status is-error" role="alert">{request.error}</p>:null;
}
export function Confirm({title,children,action,danger=true,onConfirm,onCancel}) {
  const button=useRef(null);useEffect(()=>button.current?.focus(),[]);
  return <div className="database-confirm" role="alertdialog" aria-label={title} data-escape-local onKeyDown={event=>{if(event.key==='Escape'){event.preventDefault();event.stopPropagation();onCancel()}}}><strong>{title}</strong><p>{children}</p><div><button ref={button} type="button" className="button-secondary" onClick={onCancel}>Keep as it is</button><button type="button" className={danger?'button-primary database-danger':'button-primary'} onClick={onConfirm}>{action}</button></div></div>;
}
export function OwnerSelect({owners,value,onChange,label='Schema',all}) {
  return <label>{label}<select value={value} onChange={event=>onChange(event.target.value)}>{all&&<option value="">{all}</option>}{!owners.includes(value)&&value&&<option>{value}</option>}{owners.map(owner=><option key={owner}>{owner}</option>)}</select></label>;
}
const production=props=>props.production?'This connection is marked PRODUCTION. ':'';

export function SessionsPanel(props) {
  const request=useRequest(props),{start}=request,[query,setQuery]=useState(''),[scope,setScope]=useState('all'),[every,setEvery]=useState(0),[selected,setSelected]=useState(null),[confirm,setConfirm]=useState(null),action=useRequest(props);
  const refresh=useCallback(()=>start('db.sessions',{}),[start]);
  useEffect(()=>{refresh()},[refresh]);
  // The next read starts only after the last one ended, so a slow server is never asked twice at once.
  useEffect(()=>{if(!every||request.busy||action.busy||confirm)return;const timer=setTimeout(refresh,every*1000);return()=>clearTimeout(timer)},[every,request.busy,request.data,action.busy,confirm,refresh]);
  const data=request.data,own=new Set(data?.own||[]),tree=useMemo(()=>sessionTree(data?.sessions||[]),[data]);
  const rows=filterRows(tree.filter(row=>scope==='all'||scope==='active'&&row.status==='ACTIVE'||scope==='blocking'&&(row.blocks||row.waits)||scope==='transactions'&&Number(row.in_transaction)),query,['sid','username','machine','program','module','event','sql_text','osuser']);
  const current=tree.find(row=>sessionKey(row)===selected),locks=(data?.locks||[]).filter(lock=>current&&lock.sid===current.sid&&lock.inst_id===current.inst_id),blocked=tree.filter(row=>row.waits).length;
  const end=async mode=>{const {session}=confirm;setConfirm(null);const done=await action.start('db.endSession',{sid:Number(session.sid),serial:Number(session.serial),instance:Number(session.inst_id),mode});if(done)refresh()};
  return <><div className="database-bar"><input type="search" aria-label="Filter sessions" placeholder="Filter by user, machine, program or SQL" value={query} onChange={event=>setQuery(event.target.value)}/>
    <label>Show<select value={scope} onChange={event=>setScope(event.target.value)}><option value="all">All sessions</option><option value="active">Active</option><option value="blocking">Blocking and waiting</option><option value="transactions">With open transactions</option></select></label>
    <label>Refresh<select value={every} onChange={event=>setEvery(Number(event.target.value))}><option value={0}>By hand</option><option value={5}>Every 5 s</option><option value={15}>Every 15 s</option><option value={60}>Every minute</option></select></label>
    <button type="button" className="button-secondary" disabled={request.busy} onClick={refresh}>Refresh</button></div>
    {(!data||request.error)&&<RequestStatus request={request}/>}{(action.busy||action.error)&&<RequestStatus request={action}/>}{action.data?.message&&<p className="database-status" role="status">{action.data.message}</p>}
    {confirm&&<Confirm title={confirm.mode==='statement'?`Cancel the statement of session ${confirm.session.sid}?`:`End session ${confirm.session.sid}?`} action={confirm.mode==='statement'?'Cancel statement':'End session'} onConfirm={()=>end(confirm.mode)} onCancel={()=>setConfirm(null)}>{production(props)}{confirm.session.username} on {confirm.session.machine||'an unknown machine'} ({confirm.session.program||'unknown program'}). {confirm.mode==='statement'?'Its running statement stops; the session and its open transaction stay.':'Oracle rolls back its uncommitted work. The other user is not asked.'}</Confirm>}
    {data&&<><p className="database-summary">{tree.length} sessions · {tree.filter(row=>row.status==='ACTIVE').length} active · {blocked?<strong className="database-warn">{blocked} waiting for a lock</strong>:'nothing is blocked'}</p>
    <DatabaseTable label="Sessions" rows={rows} rowKey={sessionKey} selected={selected} onSelect={row=>setSelected(sessionKey(row))} rowClass={row=>row.blocks?'is-blocker':row.waits?'is-waiting':''} empty="No session matches." columns={[
      {id:'sid',label:'SID',render:row=><span style={{paddingLeft:row.depth*14}}>{row.depth?'↳ ':''}{row.sid}{own.has(String(row.sid))?' (fbsDB)':''}</span>},{id:'username',label:'User'},{id:'status',label:'Status'},
      {id:'blocks',label:'Blocks',number:true,render:row=>row.blocks||''},{id:'last_call_et',label:'For',number:true,render:row=>formatSeconds(row.last_call_et)},{id:'event',label:'Waiting for',render:row=><span title={row.event}>{row.wait_object?`${row.event} · ${row.wait_object}`:row.event}</span>},{id:'machine',label:'Machine'},{id:'program',label:'Program'},{id:'sql_text',label:'SQL'}]}/>
    {current&&<section className="database-detail" aria-label={`Session ${current.sid}`}><header><strong>Session {current.sid}, serial {current.serial}</strong><span>
      <button type="button" className="button-secondary" disabled={!current.sql_id||current.status!=='ACTIVE'||action.busy} onClick={()=>setConfirm({mode:'statement',session:current})}>Cancel statement…</button>
      <button type="button" className="button-secondary database-danger" disabled={action.busy||own.has(String(current.sid))} title={own.has(String(current.sid))?'This is a session of fbsDB itself.':undefined} onClick={()=>setConfirm({mode:'session',session:current})}>End session…</button>
      <button type="button" className="button-secondary" disabled={!current.sql_id} onClick={()=>props.onShowSql(current.sql_id)}>Show SQL and plan</button></span></header>
      <dl><dt>Logged on</dt><dd>{current.logon_time}</dd><dt>OS user</dt><dd>{current.osuser}</dd><dt>Module</dt><dd>{[current.module,current.action].filter(Boolean).join(' · ')}</dd><dt>Schema</dt><dd>{current.schemaname}</dd><dt>Wait class</dt><dd>{current.wait_class}</dd><dt>Transaction</dt><dd>{Number(current.in_transaction)?'Open':'None'}</dd>{current.spid&&<><dt>Server process</dt><dd>{current.spid}</dd></>}
        <dt>Locked objects</dt><dd>{data.lockError||(locks.length?locks.map(lock=>`${lock.owner}.${lock.object_name} (${lock.lock_mode})`).join(', '):'None')}</dd></dl>{current.sql_text&&<pre>{current.sql_text}</pre>}</section>}</>}
  </>;
}

export function TopSqlPanel(props) {
  const list=useRequest(props),details=useRequest(props),{start}=list,{start:startDetails}=details;
  const [order,setOrder]=useState('elapsed'),[owner,setOwner]=useState(''),[text,setText]=useState(''),[selected,setSelected]=useState(props.sqlId||null);
  const load=useCallback(()=>start('db.topSql',{order,schema:owner,text}),[start,order,owner,text]);
  useEffect(()=>{start('db.topSql',{order,schema:owner,text})},[start,order,owner]);
  useEffect(()=>{if(selected)startDetails('db.sqlDetails',{sqlId:selected},{keep:false})},[startDetails,selected]);
  const each=row=>Number(row.elapsed_ms)/Math.max(1,Number(row.executions));
  const rows=useMemo(()=>(list.data?.statements||[]).map(row=>({...row,average:each(row)})),[list.data]);
  return <><form className="database-bar" onSubmit={event=>{event.preventDefault();load()}}><label>Order by<select value={order} onChange={event=>setOrder(event.target.value)}><option value="elapsed">Total time</option><option value="average">Time per run</option><option value="cpu">CPU time</option><option value="gets">Buffer gets</option><option value="reads">Disk reads</option><option value="executions">Runs</option><option value="recent">Last active</option></select></label>
    <OwnerSelect owners={props.owners} value={owner} onChange={setOwner} all="All but SYS and SYSTEM"/><input type="search" aria-label="SQL text contains" placeholder="SQL text contains" value={text} onChange={event=>setText(event.target.value)}/><button className="button-secondary" disabled={list.busy}>Refresh</button></form>
    <RequestStatus request={list}/>
    {list.data&&<DatabaseTable label="Statements in the shared pool" rows={rows} rowKey={row=>row.sql_id} selected={selected} onSelect={row=>setSelected(row.sql_id)} empty="No statement matches." columns={[
      {id:'sql_id',label:'SQL ID'},{id:'schema_name',label:'Schema'},{id:'sql_text',label:'SQL'},{id:'executions',label:'Runs',number:true,render:row=>Number(row.executions).toLocaleString()},{id:'elapsed_ms',label:'Total time',number:true,render:row=>formatMs(row.elapsed_ms)},{id:'average',label:'Per run',number:true,render:row=>formatMs(row.average)},{id:'cpu_ms',label:'CPU',number:true,render:row=>formatMs(row.cpu_ms)},
      {id:'buffer_gets',label:'Buffer gets',number:true,render:row=>Number(row.buffer_gets).toLocaleString()},{id:'disk_reads',label:'Disk reads',number:true,render:row=>Number(row.disk_reads).toLocaleString()},{id:'rows_processed',label:'Rows',number:true,render:row=>Number(row.rows_processed).toLocaleString()},{id:'last_active',label:'Last active'}]}/>}
    {selected&&<section className="database-detail" aria-label={`SQL ${selected}`}><header><strong>SQL ID {selected}</strong><span><button type="button" className="button-secondary" disabled={!details.data?.sql} onClick={()=>props.onDraft(details.data.sql)}>Open in editor</button></span></header>
      <RequestStatus request={details}/>{details.data&&<><pre>{details.data.sql}</pre>{details.data.planError?<p role="note">The plan is unavailable: {details.data.planError}</p>:<pre>{details.data.plan.join('\n')}</pre>}</>}</section>}
  </>;
}

export function InvalidPanel(props) {
  const list=useRequest(props),compile=useRequest(props),{start}=list,[owner,setOwner]=useState(props.owner),[chosen,setChosen]=useState(new Set()),[confirm,setConfirm]=useState(false);
  const load=useCallback(()=>start('db.invalid',{owner}),[start,owner]);useEffect(()=>{setChosen(new Set());load()},[load]);
  const key=item=>`${item.type}.${item.name}`,objects=list.data?.objects||[],picked=chosen.size?objects.filter(item=>chosen.has(key(item))):objects;
  const run=async()=>{setConfirm(false);const done=await compile.start('db.recompile',{objects:picked.map(({owner,name,type})=>({owner,name,type}))});if(done){setChosen(new Set());load();props.onChanged?.()}};
  const toggle=item=>setChosen(current=>{const next=new Set(current);if(!next.delete(key(item)))next.add(key(item));return next});
  return <><div className="database-bar"><OwnerSelect owners={props.owners} value={owner} onChange={setOwner}/><button type="button" className="button-secondary" disabled={list.busy||compile.busy} onClick={load}>Refresh</button><button type="button" className="button-primary" disabled={!picked.length||list.busy||compile.busy} onClick={()=>setConfirm(true)}>{chosen.size?`Compile ${picked.length} chosen…`:`Compile all ${picked.length||''}…`}</button></div>
    {confirm&&<Confirm title={`Compile ${picked.length} object${picked.length===1?'':'s'} of ${owner}?`} action="Compile" danger={props.production} onConfirm={run} onCancel={()=>setConfirm(false)}>{production(props)}Compiling is DDL: it takes effect at once in the database and can wait for sessions that are using the objects. Your open transaction is not touched.</Confirm>}
    <RequestStatus request={list}/><RequestStatus request={compile} label="Compiling…"/>
    {compile.data&&!compile.busy&&<p className="database-status" role="status">{compile.data.compiled} of {compile.data.total} objects are valid now.{compile.data.failed.length?` ${compile.data.failed.length} still have errors; the list shows them.`:''}</p>}
    {list.data&&(objects.length?<ul className="database-list" aria-label="Invalid objects">{objects.map(item=><li key={key(item)}><label><input type="checkbox" checked={chosen.has(key(item))} onChange={()=>toggle(item)}/><strong>{item.name}</strong><small>{item.type} · {item.last_ddl}</small></label><button type="button" className="button-secondary" onClick={()=>props.onOpenObject(item)}>Open source</button>
      {item.errors.length>0&&<ul>{item.errors.map((error,index)=><li key={index}><code>{error.line}:{error.position}</code> {error.text}</li>)}</ul>}</li>)}</ul>:<p className="database-empty" role="status">Every object of {owner} is valid.</p>)}
  </>;
}

const searchKindLabels={source:'PL/SQL source',views:'View queries',names:'Object names',columns:'Column names'};
export function SearchPanel(props) {
  const request=useRequest(props),[text,setText]=useState(props.term||''),[owner,setOwner]=useState(props.owner),[kinds,setKinds]=useState(['source','views','names','columns']),[caseSensitive,setCase]=useState(false),[wholeWord,setWord]=useState(false),[asked,setAsked]=useState(null);
  const search=event=>{event.preventDefault();setAsked({text,caseSensitive});request.start('db.search',{text,owner,kinds,caseSensitive,wholeWord},{keep:false})};
  const groups=useMemo(()=>{const map=new Map();for(const item of request.data?.matches||[]){const key=`${item.owner}.${item.name} · ${item.type}`;map.set(key,[...(map.get(key)||[]),item])}return [...map]},[request.data]);
  return <><form className="database-bar" onSubmit={search}><input type="search" autoFocus aria-label="Search text" placeholder="Search the database's code and names" value={text} onChange={event=>setText(event.target.value)}/><OwnerSelect owners={props.owners} value={owner} onChange={setOwner} all="All schemas"/><button className="button-primary" disabled={text.trim().length<2||!kinds.length||request.busy}>Search</button></form>
    <div className="database-bar">{Object.entries(searchKindLabels).map(([id,label])=><label key={id}><input type="checkbox" checked={kinds.includes(id)} onChange={()=>setKinds(current=>current.includes(id)?current.filter(item=>item!==id):[...current,id])}/>{label}</label>)}<label><input type="checkbox" checked={caseSensitive} onChange={event=>setCase(event.target.checked)}/>Match case</label><label><input type="checkbox" checked={wholeWord} onChange={event=>setWord(event.target.checked)}/>Whole word</label></div>
    <RequestStatus request={request} label="Searching…"/>
    {request.data&&<p className="database-summary" role="status">{request.data.matches.length} {request.data.matches.length===1?'match':'matches'} in {groups.length} {groups.length===1?'object':'objects'}{request.data.truncated?'; more exist, narrow the search':''}</p>}
    <ul className="database-list" aria-label="Search matches">{groups.map(([label,items])=><li key={label}><strong>{label}</strong><button type="button" className="button-secondary" onClick={()=>props.onOpenObject(items[0])}>Open source</button><ul>{items.slice(0,50).map((item,index)=>{const [before,hit,after]=markMatch(item.text,asked?.text||'',asked?.caseSensitive);return <li key={index}><code>{item.line??(item.kind==='column'?'column':'name')}</code> {before}<mark>{hit}</mark>{after}{item.dataType?<small> {item.dataType}</small>:null}</li>})}{items.length>50&&<li>{items.length-50} more</li>}</ul></li>)}</ul>
  </>;
}

export function JobsPanel(props) {
  const list=useRequest(props),runs=useRequest(props),{start}=list,{start:startRuns}=runs,[owner,setOwner]=useState(props.owner),[selected,setSelected]=useState(null);
  const load=useCallback(()=>start('db.jobs',{owner}),[start,owner]);useEffect(()=>{setSelected(null);load()},[load]);
  useEffect(()=>{if(selected)startRuns('db.jobRuns',{owner,name:selected},{keep:false})},[startRuns,selected,owner]);
  const jobs=list.data?.jobs||[],job=jobs.find(item=>item.name===selected);
  return <><div className="database-bar"><OwnerSelect owners={props.owners} value={owner} onChange={setOwner}/><button type="button" className="button-secondary" disabled={list.busy} onClick={load}>Refresh</button></div><RequestStatus request={list}/>
    {list.data&&<DatabaseTable label="Scheduler jobs" rows={jobs} rowKey={row=>row.name} selected={selected} onSelect={row=>setSelected(row.name)} rowClass={row=>['FAILED','BROKEN'].includes(row.state)?'is-blocker':''} empty={`${owner} has no scheduler jobs that this account can see.`} columns={[{id:'name',label:'Job'},{id:'state',label:'State'},{id:'enabled',label:'Enabled'},{id:'last_start',label:'Last start'},{id:'last_duration',label:'Took'},{id:'next_run',label:'Next run'},{id:'run_count',label:'Runs',number:true},{id:'failure_count',label:'Failures',number:true},{id:'repeat_interval',label:'Repeats'}]}/>}
    {job&&<section className="database-detail" aria-label={`Job ${job.name}`}><header><strong>{job.name}</strong><span>{[['run','Run now'],['stop','Stop'],[job.enabled==='TRUE'?'disable':'enable',job.enabled==='TRUE'?'Disable':'Enable']].map(([id,label])=><button type="button" key={id} className="button-secondary" title="Opens the statement in the editor; it does not run it" onClick={()=>props.onDraft(jobDraft(job,id))}>{label} (SQL)</button>)}</span></header>
      <pre>{job.job_action||`Program ${job.program_name||''}`}</pre>{job.comments&&<p>{job.comments}</p>}<RequestStatus request={runs}/>{runs.data&&<DatabaseTable label="Run history" rows={runs.data.runs.map((run,index)=>({...run,index}))} rowKey={row=>row.index} rowClass={row=>row.status==='SUCCEEDED'?'':'is-blocker'} empty="No run is recorded." columns={[{id:'started',label:'Started'},{id:'status',label:'Result'},{id:'duration',label:'Took'},{id:'error_number',label:'Error',number:true},{id:'info',label:'Details'}]}/>}</section>}
  </>;
}

export function StoragePanel(props) {
  const request=useRequest(props),{start}=request,[owner,setOwner]=useState(props.owner),[query,setQuery]=useState('');
  const load=useCallback(()=>start('db.storage',{owner}),[start,owner]);useEffect(()=>{load()},[load]);
  const data=request.data,segments=filterRows(data?.segments||[],query,['name','type','detail','tablespace']),total=(data?.segments||[]).reduce((sum,item)=>sum+Number(item.bytes||0),0),largest=Number(data?.segments?.[0]?.bytes||1);
  const draft=(kind,row,label)=><button type="button" className="button-secondary" title="Opens the statement in the editor; it does not run it" onClick={()=>props.onDraft(storageDraft(kind,owner,row))}>{label}</button>;
  return <><div className="database-bar"><OwnerSelect owners={props.owners} value={owner} onChange={setOwner}/><input type="search" aria-label="Filter segments" placeholder="Filter segments" value={query} onChange={event=>setQuery(event.target.value)}/><button type="button" className="button-secondary" disabled={request.busy} onClick={load}>Refresh</button></div><RequestStatus request={request}/>
    {data&&<div className="database-sections">
      {data.unusable.length>0&&<section><h3>Unusable indexes</h3><DatabaseTable label="Unusable indexes" rows={data.unusable} rowKey={row=>row.name} columns={[{id:'name',label:'Index'},{id:'table_name',label:'Table'},{id:'action',label:'',render:row=>draft('rebuild',row,'Rebuild (SQL)')}]}/></section>}
      <section><h3>Largest segments</h3>{data.segmentError?<p role="note">{data.segmentError}</p>:<><p className="database-summary">{formatBytes(total)} in {data.segments.length} segments{data.segments.length===500?' (the 500 largest)':''}</p><DatabaseTable label="Segments" rows={segments} rowKey={row=>`${row.type}.${row.name}`} empty="No segment matches." columns={[{id:'name',label:'Segment',render:row=>row.detail?`${row.detail} (${row.name})`:row.name},{id:'type',label:'Type'},{id:'tablespace',label:'Tablespace'},{id:'parts',label:'Parts',number:true},{id:'bytes',label:'Size',number:true,render:row=><span className="database-size"><i style={{width:`${Math.max(1,Number(row.bytes)/largest*100)}%`}}/>{formatBytes(row.bytes)}</span>}]}/></>}</section>
      <section><h3>Table statistics</h3><DatabaseTable label="Table statistics" rows={data.tables} rowKey={row=>row.name} rowClass={row=>row.stale_stats==='YES'||!row.last_analyzed?'is-waiting':''} columns={[{id:'name',label:'Table'},{id:'num_rows',label:'Rows (estimate)',number:true,render:row=>row.num_rows==null?'':Number(row.num_rows).toLocaleString()},{id:'last_analyzed',label:'Gathered',render:row=>row.last_analyzed||'Never'},{id:'stale_stats',label:'Stale',render:row=>row.stale_stats==='YES'?'Yes':''},{id:'action',label:'',render:row=>draft('statistics',row,'Gather (SQL)')}]}/></section>
      <section><h3>Tablespaces</h3>{data.tablespaceError?<p role="note">{data.tablespaceError}</p>:<DatabaseTable label="Tablespaces" rows={data.tablespaces} rowKey={row=>row.name} rowClass={row=>Number(row.used_percent)>=90?'is-blocker':''} columns={[{id:'name',label:'Tablespace'},{id:'used_bytes',label:'Used',number:true,render:row=>formatBytes(row.used_bytes)},{id:'total_bytes',label:'Can grow to',number:true,render:row=>formatBytes(row.total_bytes)},{id:'used_percent',label:'Used %',number:true}]}/>}</section>
      {data.recycled.length>0&&<section><h3>Recycle bin</h3><DatabaseTable label="Recycle bin" rows={data.recycled.map((row,index)=>({...row,index}))} rowKey={row=>row.index} columns={[{id:'name',label:'Name'},{id:'type',label:'Type'},{id:'dropped',label:'Dropped'},{id:'bytes',label:'Size',number:true,render:row=>formatBytes(row.bytes)},{id:'action',label:'',render:row=>row.type==='TABLE'&&row.can_undrop==='YES'?draft('restore',row,'Restore (SQL)'):null}]}/></section>}
    </div>}
  </>;
}

const ddlTypes=['TABLE','VIEW','MATERIALIZED VIEW','SEQUENCE','SYNONYM','INDEX','TYPE','PACKAGE','PROCEDURE','FUNCTION','TRIGGER'];
export function DdlFilesPanel(props) {
  const request=useRequest(props),[owner,setOwner]=useState(props.owner),[types,setTypes]=useState(ddlTypes),data=request.data;
  return <><div className="database-bar"><OwnerSelect owners={props.owners} value={owner} onChange={setOwner}/><button type="button" className="button-primary" disabled={!types.length||request.busy} onClick={()=>request.start('db.exportDdl',{owner,types},{keep:false})}>Choose a folder and write…</button></div>
    <p>Writes one SQL file per object into a new, dated folder. Existing files are never replaced. Storage clauses are left out so the files suit version control.</p>
    <div className="database-bar">{ddlTypes.map(type=><label key={type}><input type="checkbox" checked={types.includes(type)} onChange={()=>setTypes(current=>current.includes(type)?current.filter(item=>item!==type):[...current,type])}/>{type.toLowerCase()}</label>)}</div>
    <RequestStatus request={request} label="Waiting for the folder…"/>{data&&!data.cancelled&&<><p className="database-status" role="status">{data.written} objects were written to {data.folder}.</p>{data.failed.length>0&&<DatabaseTable label="Objects without DDL" rows={data.failed} rowKey={row=>`${row.type}.${row.name}`} columns={[{id:'type',label:'Type'},{id:'name',label:'Object'},{id:'message',label:'Reason'}]}/>}</>}
  </>;
}
