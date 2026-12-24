import {useEffect,useMemo,useRef,useState} from 'react';
import {ModalBackdrop} from './ModalBackdrop';
import {useDialogFocus} from './ConnectionManager';
import {sendNativeCommand,subscribeNativeMessages} from './nativeBridge';
import {formatBytes,formatMs} from './databaseToolsModel.js';
import {commonFormats,createTableDraft,importColumns,isDateType,isNumberType,mappingFor,mappingProblems,mappingWarnings,suggestMapping} from './importModel.js';

// Loads a CSV or Excel file into a table through the tab's own session. The rows stay in the open transaction until Commit.
export function ImportDialog({tabId,initial,owner:schema,owners,tables,production,autoCommit,onDraft,onClose}) {
  const ref=useRef(null),requests=useRef({}),runningRef=useRef(false);
  const [preview,setPreview]=useState(null),[options,setOptions]=useState({}),[reading,setReading]=useState(false),[error,setError]=useState('');
  const [owner,setOwner]=useState(initial?.owner||schema),[table,setTable]=useState(initial?.table||''),[columns,setColumns]=useState(null),[mapping,setMapping]=useState([]),[newName,setNewName]=useState('');
  const [onError,setOnError]=useState('stop'),[maxErrors,setMaxErrors]=useState(100),[progress,setProgress]=useState(null),[result,setResult]=useState(null);
  const running=progress!==null;runningRef.current=running;
  const close=()=>{if(!runningRef.current)onClose()};useDialogFocus(ref,close);
  const send=(kind,command,payload={})=>{requests.current[kind]=sendNativeCommand(command,{...payload,tabId})};
  useEffect(()=>{
    const unsubscribe=subscribeNativeMessages(message=>{
      const ids=requests.current,mine=kind=>ids[kind]&&ids[kind]===message.requestId;
      if(mine('preview')&&['import.preview','host.error'].includes(message.type)){
        setReading(false);if(message.cancelled)return;
        if(message.error||message.type==='host.error'){setError(message.error||message.message);return}
        setError('');setResult(null);setPreview(message);setOptions({sheet:message.sheet||'',delimiter:message.delimiter||'auto',encoding:message.encoding||'auto',header:message.header});
        setNewName(current=>current||message.fileName.replace(/\.[^.]+$/,'').toUpperCase().replace(/[^A-Z0-9]+/g,'_').replace(/^(?=\d)/,'T_').slice(0,120));
      }else if(mine('columns')&&['completion.reply','host.error'].includes(message.type)){
        if(message.error||message.type==='host.error'){setColumns([]);setError(message.error||message.message)}else setColumns(message.result?.columns||[]);
      }else if(mine('run')){
        if(message.type==='import.progress')setProgress(message);
        else if(message.type==='import.completed'){setProgress(null);setResult(message)}
        else if(message.type==='host.error'){setProgress(null);setError(message.message)}
      }
    });
    return()=>{unsubscribe();sendNativeCommand('import.cancel',{tabId});sendNativeCommand('import.close',{tabId})};
  },[tabId]);
  const known=tables.some(item=>item.owner===owner&&item.name===table);
  useEffect(()=>{setColumns(null);if(known){setError('');send('columns','completion.objectDraftMetadata',{owner,name:table,objectType:'TABLE',epoch:0})}},[owner,table,known]);
  useEffect(()=>{if(preview&&columns)setMapping(suggestMapping(preview.columns,columns,preview.header))},[preview,columns]);
  const choose=()=>{setReading(true);send('preview','import.open')},change=next=>{const merged={...options,...next};setOptions(merged);setReading(true);send('preview','import.preview',{options:merged})};
  const patch=(index,next)=>setMapping(current=>current.map((item,at)=>at===index?{...item,...next}:item));
  const problems=useMemo(()=>preview&&columns?.length?mappingProblems(mapping,preview.columns,columns):[],[mapping,preview,columns]),warnings=useMemo(()=>preview?mappingWarnings(mapping,preview.columns):[],[mapping,preview]);
  const run=()=>{setError('');setResult(null);setProgress({read:0,inserted:0,failed:0});send('run','import.run',{owner,table,options,onError,maxErrors:Number(maxErrors)||100,columns:importColumns(mapping)})};
  const names=tables.filter(item=>item.owner===owner).map(item=>item.name);
  return <ModalBackdrop onClose={close}><section ref={ref} className="appearance-modal import-dialog" role="dialog" aria-modal="true" aria-label="Import a file">
    <header className="appearance-header"><div><h2>Import CSV or Excel</h2><p>{production?'This connection is marked PRODUCTION. ':''}The rows join this tab's open transaction. Nothing is committed for you.</p></div></header>
    <div className="import-body">
      <div className="database-bar"><button type="button" className={preview?'button-secondary':'button-primary'} disabled={reading||running} onClick={choose}>{preview?'Choose another file…':'Choose a file…'}</button>{preview&&<strong>{preview.fileName}</strong>}{preview&&<small>{formatBytes(preview.bytes)}</small>}{reading&&<span role="status">Reading the file…</span>}</div>
      {error&&<p className="is-error" role="alert">{error}</p>}
      {preview&&<><fieldset disabled={reading||running}><legend>File</legend><div className="database-bar">
        {preview.format==='xlsx'?<label>Sheet<select value={options.sheet} onChange={event=>change({sheet:event.target.value})}>{preview.sheets.map(name=><option key={name}>{name}</option>)}</select></label>:<><label>Separator<select value={options.delimiter} onChange={event=>change({delimiter:event.target.value})}><option value=",">Comma</option><option value=";">Semicolon</option><option value="tab">Tab</option><option value="|">Vertical bar</option></select></label>
          <label>Encoding<select value={options.encoding} onChange={event=>change({encoding:event.target.value})}>{['utf-8','utf-16','windows-1254','windows-1252','iso-8859-9'].map(name=><option key={name}>{name}</option>)}</select></label></>}
        <label><input type="checkbox" checked={options.header} onChange={event=>change({header:event.target.checked})}/>First row has column names</label></div>
        <div className="database-table import-sample"><table aria-label="First rows of the file"><thead><tr>{preview.columns.map(column=><th key={column.name} scope="col">{column.name}</th>)}</tr></thead><tbody>{preview.rows.slice(0,8).map((row,index)=><tr key={index}>{row.map((cell,at)=><td key={at} title={cell??''}>{cell}</td>)}</tr>)}</tbody></table></div></fieldset>
      <fieldset disabled={running}><legend>Table</legend><div className="database-bar"><label>Schema<select value={owner} onChange={event=>{setOwner(event.target.value);setTable('')}}>{owners.map(name=><option key={name}>{name}</option>)}</select></label>
        <label>Table<input list="import-tables" value={table} placeholder="Choose a table" onChange={event=>setTable(event.target.value)}/><datalist id="import-tables">{names.map(name=><option key={name} value={name}/>)}</datalist></label>
        <span>or</span><label>New table<input value={newName} onChange={event=>setNewName(event.target.value)}/></label><button type="button" className="button-secondary" disabled={!newName.trim()} onClick={()=>onDraft(createTableDraft(owner,newName.trim(),preview.columns,preview.sampled,preview.more),newName.trim())}>Open CREATE TABLE draft</button></div>
        {table&&!known&&<p role="note">{owner}.{table} is not in the loaded table list. Refresh the explorer if it is new.</p>}
        {columns?.length>0&&<div className="database-table"><table aria-label="Column mapping"><thead><tr><th scope="col">File column</th><th scope="col">Example</th><th scope="col">Table column</th><th scope="col">Reading</th></tr></thead><tbody>{mapping.map((item,index)=>{const column=preview.columns[index];return <tr key={index}><td>{column?.name}</td><td>{preview.rows.find(row=>row[index]!=null)?.[index]}</td>
          <td><select aria-label={`Table column for ${column?.name}`} value={item.target} onChange={event=>patch(index,mappingFor(column,index,columns.find(entry=>entry.name===event.target.value)))}><option value="">Do not import</option>{columns.filter(entry=>entry.writable!==false).map(entry=><option key={entry.name} value={entry.name}>{entry.name} · {entry.type}</option>)}</select></td>
          <td>{isDateType(item.type)?<input aria-label={`Date format for ${item.target}`} list="import-formats" value={item.format} onChange={event=>patch(index,{format:event.target.value})}/>:isNumberType(item.type)?<label><input type="checkbox" checked={item.decimalComma} onChange={event=>patch(index,{decimalComma:event.target.checked})}/>Decimal comma</label>:item.target?<label><input type="checkbox" checked={item.trim} onChange={event=>patch(index,{trim:event.target.checked})}/>Trim spaces</label>:null}</td></tr>})}</tbody></table><datalist id="import-formats">{commonFormats.map(format=><option key={format} value={format}/>)}</datalist></div>}
        {[...problems,...warnings].map(text=><p key={text} role="note">{text}</p>)}</fieldset>
      <fieldset disabled={running}><legend>Rows that cannot be loaded</legend><div className="database-bar"><label><input type="radio" name="import-errors" checked={onError==='stop'} onChange={()=>setOnError('stop')}/>Stop and keep nothing</label><label><input type="radio" name="import-errors" checked={onError==='skip'} onChange={()=>setOnError('skip')}/>Skip them, up to</label><input type="number" aria-label="Most rows to skip" min="1" max="10000" value={maxErrors} disabled={onError!=='skip'} onChange={event=>setMaxErrors(event.target.value)}/></div></fieldset></>}
      {autoCommit&&<p role="note">Turn off auto-commit for this tab first: an import waits for your Commit or Rollback.</p>}
      {running&&<p role="status">{Number(progress.inserted).toLocaleString()} rows loaded{progress.failed?`, ${progress.failed} skipped`:''}…</p>}
      {result&&<div ref={node=>node?.scrollIntoView({block:'nearest'})} role="status"><p className={result.error?'is-error':'is-success'}>{result.error||`${Number(result.inserted).toLocaleString()} rows were loaded into ${owner}.${table} in ${formatMs(result.elapsedMs)}. Commit to keep them or Rollback to remove them.`}</p>{result.errors?.length>0&&<ul className="import-errors">{result.errors.slice(0,200).map((item,index)=><li key={index}><code>Line {item.line}</code> {item.message}</li>)}{result.failed>200&&<li>{result.failed-200} more</li>}</ul>}</div>}
    </div>
    <footer className="appearance-footer"><span/>{running?<button type="button" className="button-secondary" onClick={()=>sendNativeCommand('import.cancel',{tabId})}>Cancel import</button>:<button type="button" className="button-secondary" onClick={onClose}>Close</button>}<button type="button" className="button-primary" disabled={!preview||!known||!columns?.length||problems.length>0||running||reading||autoCommit||Boolean(result&&!result.error)} onClick={run}>Import into {table||'table'}</button></footer>
  </section></ModalBackdrop>;
}
