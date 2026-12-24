import {useMemo,useRef,useState} from 'react';
import {ModalBackdrop} from './ModalBackdrop';
import {useDialogFocus} from './ConnectionManager';
import {compareResults,sharedColumns,suggestKey} from './resultComparison.js';

const labels={changed:'Different',removed:'Only in first',added:'Only in second',same:'Same'},SHOWN=500;
export function ResultCompareDialog({items,current,onClose}) {
  const ref=useRef(null);useDialogFocus(ref,onClose);
  const start=items.find(item=>item.result===current)||items[0],[first,setFirst]=useState(items.find(item=>item!==start).key),[second,setSecond]=useState(start.key);
  const a=items.find(item=>item.key===first).result,b=items.find(item=>item.key===second).result,shared=useMemo(()=>sharedColumns(a,b),[a,b]);
  const suggested=useMemo(()=>suggestKey(a,b,shared),[a,b,shared]),[chosen,setChosen]=useState(null),keys=chosen?.pair===`${first}|${second}`?chosen.names:suggested;
  const [shown,setShown]=useState(['changed','removed','added']),result=useMemo(()=>compareResults(a,b,keys),[a,b,keys]),visible=result.rows.filter(row=>shown.includes(row.status));
  const toggleKey=name=>setChosen({pair:`${first}|${second}`,names:keys.includes(name)?keys.filter(item=>item!==name):[...keys,name]});
  const only=(one,other)=>one.columns.map(column=>column.name).filter(name=>!other.columns.some(column=>column.name===name)),leftOnly=only(a,b),rightOnly=only(b,a);
  const pick=(label,value,change)=><label>{label}<select value={value} onChange={event=>change(event.target.value)}>{items.map(item=><option key={item.key} value={item.key}>{item.label} ({(item.result.rows?.length||0).toLocaleString()} rows)</option>)}</select></label>;
  return <ModalBackdrop onClose={onClose}><section ref={ref} className="appearance-modal result-compare" role="dialog" aria-modal="true" aria-label="Compare results">
    <header className="appearance-header"><div><h2>Compare results</h2><p>Compares loaded rows only. Nothing runs again.</p></div></header>
    <div className="result-chart-body"><div className="result-chart-controls">{pick('First',first,setFirst)}{pick('Second',second,setSecond)}</div>
      {(a.hasMore||b.hasMore)&&<p role="note"><strong>Not all rows are loaded</strong>, so a row can look missing although it exists. Load all rows first for a complete answer.</p>}
      {shared.length?<><div className="result-chart-series" role="group" aria-label="Columns that identify a row"><span>Match rows by</span>{shared.map(column=><label key={column.name}><input type="checkbox" checked={keys.includes(column.name)} onChange={()=>toggleKey(column.name)}/>{column.name}</label>)}</div>
      <div className="result-chart-series" role="group" aria-label="Rows to show"><span>Show</span>{Object.entries(labels).map(([id,label])=><label key={id}><input type="checkbox" checked={shown.includes(id)} onChange={()=>setShown(list=>list.includes(id)?list.filter(item=>item!==id):[...list,id])}/>{label} ({result.counts[id].toLocaleString()})</label>)}</div>
      {!keys.length&&<p role="alert">Choose at least one column that identifies a row.</p>}
      {result.duplicates>0&&<p role="note">These columns do not identify every row, so equal keys are paired in their order.</p>}
      {(leftOnly.length>0||rightOnly.length>0)&&<p role="note">{leftOnly.length?`Only in the first: ${leftOnly.join(', ')}. `:''}{rightOnly.length?`Only in the second: ${rightOnly.join(', ')}.`:''}</p>}
      {visible.length?<div className="database-table"><table aria-label="Differences"><thead><tr><th scope="col">Row</th>{result.shared.map(column=><th key={column.name} scope="col">{column.name}</th>)}</tr></thead><tbody>{visible.slice(0,SHOWN).map((row,index)=><tr key={index} data-status={row.status}><td>{labels[row.status]}</td>{result.shared.map((column,at)=>row.changed.includes(at)?<td key={at} className="is-changed" title={`${row.before[at]??'NULL'} → ${row.after[at]??'NULL'}`}><del>{row.before[at]??'NULL'}</del> <ins>{row.after[at]??'NULL'}</ins></td>:<td key={at} title={(row.after||row.before)[at]??undefined}>{(row.after||row.before)[at]}</td>)}</tr>)}</tbody></table></div>:keys.length>0&&<p role="status">{result.counts.changed+result.counts.removed+result.counts.added?'No row matches this choice.':'Both results hold the same rows.'}</p>}
      {visible.length>SHOWN&&<p role="note">Showing the first {SHOWN} of {visible.length.toLocaleString()} rows.</p>}</>:<p role="alert">The two results have no column name in common.</p>}
    </div><footer className="appearance-footer"><span/><button type="button" className="button-primary" onClick={onClose}>Close</button></footer>
  </section></ModalBackdrop>;
}
