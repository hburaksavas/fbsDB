import {useMemo,useState} from 'react';
import {OwnerSelect} from './DatabaseToolPanels.jsx';
import {compareSchemas,syncScript} from './schemaCompare.js';

const statusLabels={missing:'Missing in target',changed:'Different',extra:'Only in target',same:'Same'};
export function SchemaComparePanel({call,cancel,tabId,tabs,owners,owner,onDraft}) {
  const [source,setSource]=useState({tabId,owner}),[target,setTarget]=useState({tabId:tabs.find(tab=>tab.id!==tabId)?.id||tabId,owner}),[state,setState]=useState({busy:false,error:'',result:null}),[shown,setShown]=useState(['missing','changed','extra']),[left,setLeft]=useState(new Set()),[query,setQuery]=useState('');
  const ownersOf=id=>tabs.find(tab=>tab.id===id)?.owners||owners,sameSide=source.tabId===target.tabId&&source.owner===target.owner;
  const compare=async()=>{
    setState({busy:true,error:'',result:null});setLeft(new Set());
    try{
      // Two schemas of one tab share a session, so they are read one after the other.
      const a=await call(source.tabId,'db.snapshot',{owner:source.owner}),b=await call(target.tabId,'db.snapshot',{owner:target.owner});
      setState({busy:false,error:'',result:{source:a,target:b,sourceTab:source.tabId,targetTab:target.tabId,items:compareSchemas(a,b)}});
    }catch(error){setState({busy:false,error:error.cancelled?'Cancelled.':error.message,result:null})}
  };
  const {result}=state,key=item=>`${item.kind}.${item.name}`,counts=useMemo(()=>Object.fromEntries(Object.keys(statusLabels).map(id=>[id,(result?.items||[]).filter(item=>item.status===id).length])),[result]);
  const visible=(result?.items||[]).filter(item=>shown.includes(item.status)&&`${item.kind} ${item.name}`.toLowerCase().includes(query.trim().toLowerCase())),chosen=(result?.items||[]).filter(item=>item.status!=='same'&&!left.has(key(item)));
  const draft=async()=>{
    const code=chosen.filter(item=>!['TABLE','VIEW','SEQUENCE','SYNONYM'].includes(item.kind)&&['missing','changed'].includes(item.status)),texts=new Map();
    setState(current=>({...current,busy:true,error:''}));
    try{
      for(let at=0;at<code.length;at+=200){const reply=await call(result.sourceTab,'db.sources',{objects:code.slice(at,at+200).map(item=>({owner:result.source.owner,name:item.name,type:item.kind}))});for(const item of reply.sources)if(item.text)texts.set(`${item.type}\n${item.name}`,item.text)}
      setState(current=>({...current,busy:false}));onDraft(syncScript(chosen,result.source,result.target,texts),`${result.target.owner}-changes`,result.targetTab);
    }catch(error){setState(current=>({...current,busy:false,error:error.cancelled?'Cancelled.':error.message}))}
  };
  const side=(label,value,change)=><fieldset><legend>{label}</legend><label>Connection<select value={value.tabId} onChange={event=>{const id=event.target.value,list=ownersOf(id);change({tabId:id,owner:list.includes(value.owner)?value.owner:tabs.find(tab=>tab.id===id)?.owner||list[0]||''})}}>{tabs.map(tab=><option key={tab.id} value={tab.id}>{tab.label}</option>)}</select></label><OwnerSelect owners={ownersOf(value.tabId)} value={value.owner} onChange={next=>change({...value,owner:next})}/></fieldset>;
  return <><div className="database-sides">{side('Source: how it should be',source,setSource)}<button type="button" className="button-secondary" aria-label="Swap source and target" title="Swap source and target" onClick={()=>{setSource(target);setTarget(source)}}>⇄</button>{side('Target: what would change',target,setTarget)}</div>
    <div className="database-bar"><button type="button" className="button-primary" disabled={state.busy||sameSide||!source.owner||!target.owner} title={sameSide?'Choose two different schemas':undefined} onClick={compare}>Compare</button>{result&&<><input type="search" aria-label="Filter differences" placeholder="Filter by name" value={query} onChange={event=>setQuery(event.target.value)}/>{Object.entries(statusLabels).map(([id,label])=><label key={id}><input type="checkbox" checked={shown.includes(id)} onChange={()=>setShown(current=>current.includes(id)?current.filter(item=>item!==id):[...current,id])}/>{label} ({counts[id]})</label>)}<button type="button" className="button-primary" disabled={state.busy||!chosen.length} onClick={draft}>Open script for {chosen.length} as draft</button></>}</div>
    {state.busy&&<p className="database-status" role="status">Reading the schemas… <button type="button" className="button-secondary" onClick={()=>{cancel(source.tabId);cancel(target.tabId)}}>Cancel</button></p>}{state.error&&<p className="database-status is-error" role="alert">{state.error}</p>}
    {!result&&!state.busy&&<p>Compares tables, columns, constraints, indexes, views, sequences, synonyms and PL/SQL. To compare two databases, connect a second tab to the other one. The script opens in the editor and is never run for you; statements that drop something are written as comments.</p>}
    {result&&(visible.length?<ul className="database-list" aria-label="Differences">{visible.map(item=><li key={key(item)} data-status={item.status}><label>{item.status!=='same'&&<input type="checkbox" checked={!left.has(key(item))} aria-label={`Include ${item.kind} ${item.name}`} onChange={()=>setLeft(current=>{const next=new Set(current);if(!next.delete(key(item)))next.add(key(item));return next})}/>}<strong>{item.name}</strong><small>{item.kind.toLowerCase()} · {statusLabels[item.status]}</small></label>{item.changes.length>0&&<ul>{item.changes.map((change,index)=><li key={index}>{change.text}</li>)}</ul>}</li>)}</ul>:<p className="database-empty" role="status">{counts.missing+counts.changed+counts.extra?'No difference matches the filter.':'The schemas have the same structure.'}</p>)}
  </>;
}
