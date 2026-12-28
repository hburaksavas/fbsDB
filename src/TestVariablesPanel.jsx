import {Bug,Play} from 'lucide-react';
import {sensitiveBindName} from './bindDefinitions';
import {testTypes} from './testWindow';

const placeholders={NUMBER:'1234.56',DATE:'YYYY-MM-DD HH:mm:ss',TIMESTAMP:'YYYY-MM-DD HH:mm:ss.fff'};

// The variables of a test window. Values stay here between runs; the result column shows what each variable held when the block ended.
export function TestVariablesPanel({variables,busy,connected,debugging,outputLines,onType,onValue,onRun,onDebug,onOutput}) {
  return <form className="test-variables" aria-label="Test variables" onSubmit={event=>{event.preventDefault();if(connected&&!busy)onRun()}}>
    <div className="test-variables-bar"><button className="button-primary" disabled={!connected||busy}><Play size={13}/>Run</button><button type="button" className="button-secondary" disabled={!connected||busy||debugging} onClick={onDebug}><Bug size={13}/>Debug</button>{outputLines>0&&<button type="button" className="button-secondary" onClick={onOutput}>DBMS_OUTPUT ({outputLines})</button>}<span>{connected?'An empty value is NULL. Values are not saved.':'Connect this tab to run the block.'}</span></div>
    {variables.length?<div className="test-variables-table"><table><thead><tr><th scope="col">Variable</th><th scope="col">Type</th><th scope="col">Value</th><th scope="col">After the run</th></tr></thead><tbody>{variables.map(item=>{
      const secret=sensitiveBindName(item.name),cursor=item.type==='REFCURSOR';
      return <tr key={item.name}>
        <th scope="row">:{item.name}</th>
        <td><select aria-label={`Type of :${item.name}`} disabled={busy} value={item.type} onChange={event=>onType(item.name,event.target.value)}>{testTypes.map(type=><option key={type}>{type}</option>)}</select></td>
        <td>{item.type==='CLOB'?<textarea aria-label={`Value of :${item.name}`} rows={2} disabled={busy} value={item.value} onChange={event=>onValue(item.name,event.target.value)}/>:<input aria-label={`Value of :${item.name}`} type={secret?'password':'text'} autoComplete="off" spellCheck={false} disabled={busy||cursor} placeholder={cursor?'Rows open in Results':placeholders[item.type]||''} value={cursor?'':item.value} onChange={event=>onValue(item.name,event.target.value)}/>}</td>
        <td className={item.changed?'is-changed':undefined}>{item.ran?<output aria-label={`Result of :${item.name}`} title={secret?undefined:item.result??'NULL'}>{item.result==null?'(NULL)':secret?'••••••':item.result}</output>:null}</td>
      </tr>})}</tbody></table></div>
      :<p className="test-variables-empty">Write binds such as :p_id in the block, and they are listed here.</p>}
  </form>;
}
