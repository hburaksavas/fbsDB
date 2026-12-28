import {useRef,useState} from 'react';
import {ModalBackdrop} from './ModalBackdrop';
import {useDialogFocus} from './ConnectionManager';
import {bindTypes} from './bindDefinitions';
import {trialRowLimit} from './subqueryTrial';

// Runs a selected expression or subquery once with temporary binds. Nothing runs until Evaluate is pressed, and calls that may have side
// effects need a second confirmation. The rows stay in this window and never reach the result grid.
export function EvaluateDialog({plan,state,onEvaluate,onClose}) {
  const ref=useRef(null);useDialogFocus(ref,onClose);
  const [values,setValues]=useState({}),[confirmed,setConfirmed]=useState(false);
  const query=plan.kind==='query',risky=plan.calls.length>0,busy=state?.running;
  const set=(name,patch)=>setValues(current=>({...current,[name]:{type:'VARCHAR2',value:'',...current[name],...patch}}));
  const text=cell=>cell==null?'NULL':String(cell),timing=state?.rows&&`${state.elapsedMs} ms${state.transactionPending?' · transaction pending':''}`;
  return <ModalBackdrop onClose={onClose}><section ref={ref} className={`appearance-modal quick-eval-dialog${query?' evaluate-query':''}`} role="dialog" aria-modal="true" aria-label="Evaluate selection">
   <header className="appearance-header"><div><h2>Evaluate selection</h2><p>{query?`Runs the selected query once in this tab's session, only when you press Evaluate. At most ${trialRowLimit} rows are shown here.`:<>Runs <code>SELECT (expression) FROM dual</code> in this tab's session, only when you press Evaluate.</>}</p></div></header>
   <pre className="quick-eval-expression" aria-label={query?'Subquery':'Expression'}>{query?plan.sql:plan.expression}</pre>
   {plan.binds.map(name=><label key={name} className="quick-eval-bind">:{name}<select aria-label={`Type of :${name}`} value={values[name]?.type||'VARCHAR2'} onChange={event=>set(name,{type:event.target.value})}>{bindTypes.filter(type=>!['CLOB','REFCURSOR'].includes(type)).map(type=><option key={type}>{type}</option>)}</select><input aria-label={`Value of :${name}`} value={values[name]?.value||''} onChange={event=>set(name,{value:event.target.value})}/></label>)}
   {risky&&<div className="quick-eval-warning" role="alert"><p>The selection calls {plan.calls.map(name=><code key={name}>{name}</code>).reduce((all,part,index)=>index?[...all,', ',part]:[part],[])}. Oracle cannot tell whether these have side effects: they run in your current session and transaction and may change data.</p><label><input type="checkbox" aria-label="Confirm the call may have side effects" checked={confirmed} onChange={event=>setConfirmed(event.target.checked)}/>I understand and want to run it</label></div>}
   {state?.error&&<p role="alert" className="quick-eval-error">{state.error}</p>}
   {state?.rows&&(query
     ?<div className="trial-table" role="region" aria-label="Evaluation result"><table><thead><tr>{(state.columns||[]).map((column,index)=><th key={index}>{column.name}</th>)}</tr></thead><tbody>{state.rows.map((row,index)=><tr key={index}>{row.map((cell,at)=><td key={at}>{text(cell)}</td>)}</tr>)}</tbody></table><small>{state.rows.length} row{state.rows.length===1?'':'s'}{state.truncated?` (limited to ${trialRowLimit})`:''} · {timing}</small></div>
     :<div className="quick-eval-result" role="status" aria-label="Evaluation result"><b>{state.columns?.[0]?.name||'RESULT'}</b><output>{text(state.rows[0]?.[0])}</output><small>{timing}</small></div>)}
   <footer className="appearance-footer"><button type="button" className="button-secondary" onClick={onClose}>Close</button><button type="button" className="button-primary" disabled={busy||(risky&&!confirmed)} onClick={()=>onEvaluate(values)}>{busy?'Evaluating…':'Evaluate'}</button></footer>
  </section></ModalBackdrop>;
}
