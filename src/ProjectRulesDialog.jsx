import {useEffect,useRef,useState} from 'react';
import {ModalBackdrop} from './ModalBackdrop';
import {useDialogFocus} from './ConnectionManager';
import {sendNativeCommand,subscribeNativeMessages} from './nativeBridge';
import {defaultProjectRules,projectOptions} from './projectRules';
import {bindTypes} from './bindDefinitions';
import {pathKey} from './workspaceTree';

export function ProjectRulesDialog({root,onClose,onSaved,profiles=[]}) {
  const [state,setState]=useState({busy:true,rules:null,revision:null,error:''});
  const request=useRef(null),saving=useRef(false),ref=useRef(null);
  const close=()=>{if(!saving.current)onClose()};useDialogFocus(ref,close);
  useEffect(()=>{
    const unsubscribe=subscribeNativeMessages(message=>{
      if(message.requestId!==request.current)return;
      if(message.type==='workspace.projectRules'&&pathKey(message.root)===pathKey(root)){
        setState({...message.snapshot,busy:false,error:''});
        if(saving.current){saving.current=false;onSaved(message.snapshot.rules)}
      } else if(message.type.endsWith('.error')||message.type==='error'){
        saving.current=false;setState(current=>({...current,busy:false,error:message.message||'Project rules could not be loaded or saved.'}));
      }
    });
    request.current=sendNativeCommand('workspace.projectRules',{root});
    return unsubscribe;
  },[root]);
  function update(patch){setState(current=>({...current,rules:{...current.rules,...patch},error:''}))}
  function save(event){event.preventDefault();saving.current=true;setState(current=>({...current,busy:true,error:''}));request.current=sendNativeCommand('workspace.projectRules.save',{root,rules:{...state.rules,testPatterns:state.rules.testPatterns.map(value=>value.trim()).filter(Boolean)},revision:state.revision})}
  const rules=state.rules;
  const project=projectOptions(rules),updateProject=patch=>update({project:{...project,...patch}});
  const available=[...profiles,...project.connectionIds.filter(id=>!profiles.some(profile=>profile.id.toLowerCase()===id.toLowerCase())).map(id=>({id,name:id+' (profile unavailable)'}))];

  return <ModalBackdrop onClose={close}><section ref={ref} className="appearance-modal project-rules-dialog" role="dialog" aria-modal="true" aria-label="Project rules">
    <header className="appearance-header"><h2>Project rules</h2></header>
    <p>Shared with this workspace. Source declarations and connection context still determine package identity. Saving rules never runs SQL.</p>
    {state.error&&<p role="alert">{state.error}</p>}
    {!rules?<p role="status">{state.busy?'Loading project rules…':'Close and reopen to retry.'}</p>:<form onSubmit={save}>
      <fieldset disabled={state.busy}><legend>Source file associations</legend>{rules.associations.map((item,index)=><div className="project-rule-row" key={index}>
        <input aria-label={`Extension ${index+1}`} value={item.extension} onChange={event=>update({associations:rules.associations.map((value,at)=>at===index?{...value,extension:event.target.value}:value)})}/>
        <select aria-label={`Source type ${index+1}`} value={item.type} onChange={event=>update({associations:rules.associations.map((value,at)=>at===index?{...value,type:event.target.value}:value)})}>{['SQL','PACKAGE','PACKAGE BODY','PROCEDURE','FUNCTION','TRIGGER'].map(type=><option key={type}>{type}</option>)}</select>
        <button type="button" aria-label={`Remove association ${index+1}`} disabled={item.extension==='.sql'} onClick={()=>update({associations:rules.associations.filter((_,at)=>at!==index)})}>Remove</button>
      </div>)}<button type="button" disabled={rules.associations.length>=32} onClick={()=>update({associations:[...rules.associations,{extension:'.ext',type:'SQL'}]})}>Add association</button></fieldset>
      <fieldset disabled={state.busy}><legend>Package path pairs</legend><p>Optional workspace-relative paths with {'{name}'}. Example: packages/spec/{'{name}'}.pks ↔ packages/body/{'{name}'}.pkb. A declared object name must also match.</p>
        {rules.packagePairs.map((pair,index)=><div className="project-rule-row" key={index}><input aria-label={`Specification path ${index+1}`} placeholder="spec/{name}.pks" value={pair.specification} onChange={event=>update({packagePairs:rules.packagePairs.map((value,at)=>at===index?{...value,specification:event.target.value}:value)})}/><input aria-label={`Body path ${index+1}`} placeholder="body/{name}.pkb" value={pair.body} onChange={event=>update({packagePairs:rules.packagePairs.map((value,at)=>at===index?{...value,body:event.target.value}:value)})}/><button type="button" aria-label={`Remove path pair ${index+1}`} onClick={()=>update({packagePairs:rules.packagePairs.filter((_,at)=>at!==index)})}>Remove</button></div>)}
        <button type="button" disabled={rules.packagePairs.length>=16} onClick={()=>update({packagePairs:[...rules.packagePairs,{specification:'spec/{name}.pks',body:'body/{name}.pkb'}]})}>Add path pair</button></fieldset>
      <fieldset disabled={state.busy}><legend>Related test files</legend><label>One relative path per line. {'{name}'} is the declared package name; optional {'{directory}/'} is its source folder.<textarea aria-label="Test path patterns" rows={4} value={rules.testPatterns.join('\n')} onChange={event=>update({testPatterns:event.target.value.split('\n')})}/></label></fieldset>
      <fieldset disabled={state.busy}><legend>Project areas</legend>{Object.entries(project.areas).map(([area,path])=><label key={area}>{area}<input aria-label={`Project ${area} folder`} value={path} onChange={event=>updateProject({areas:{...project.areas,[area]:event.target.value}})}/></label>)}<p>Relative folders in this workspace. Use Explorer to create missing folders.</p></fieldset>
      <fieldset disabled={state.busy}><legend>Project connections</legend><p>References to saved profiles. Opening or saving the project does not connect or execute SQL.</p>{available.map(profile=><label key={profile.id}><input type="checkbox" aria-label={`Project connection ${profile.id}`} checked={project.connectionIds.includes(profile.id)} onChange={event=>updateProject({connectionIds:event.target.checked?[...project.connectionIds,profile.id]:project.connectionIds.filter(id=>id!==profile.id),defaultConnectionId:!event.target.checked&&project.defaultConnectionId===profile.id?null:project.defaultConnectionId})}/>{profile.name||profile.id}</label>)}<label>Default profile<select aria-label="Default project connection" value={project.defaultConnectionId||''} onChange={event=>updateProject({defaultConnectionId:event.target.value||null})}><option value="">Choose at connection time</option>{project.connectionIds.map(id=><option key={id} value={id}>{available.find(profile=>profile.id===id)?.name||id}</option>)}</select></label></fieldset>
      <fieldset disabled={state.busy}><legend>Project bind variables</legend><p>Reusable parameter definitions. Values are entered fresh in the execution form.</p>{project.variables.map((variable,index)=><div className="project-rule-row" key={index}><input aria-label={`Project variable name ${index+1}`} value={variable.name} onChange={event=>updateProject({variables:project.variables.map((item,at)=>at===index?{...item,name:event.target.value}:item)})}/><select aria-label={`Project variable type ${index+1}`} value={variable.type} onChange={event=>updateProject({variables:project.variables.map((item,at)=>at===index?{...item,type:event.target.value}:item)})}>{bindTypes.map(type=><option key={type}>{type}</option>)}</select><input aria-label={`Project variable description ${index+1}`} value={variable.description} onChange={event=>updateProject({variables:project.variables.map((item,at)=>at===index?{...item,description:event.target.value}:item)})}/><label><input type="checkbox" aria-label={`Project variable required ${index+1}`} checked={variable.required} onChange={event=>updateProject({variables:project.variables.map((item,at)=>at===index?{...item,required:event.target.checked}:item)})}/>Required</label><button type="button" onClick={()=>updateProject({variables:project.variables.filter((_,at)=>at!==index)})}>Remove</button></div>)}<button type="button" disabled={project.variables.length>=128} onClick={()=>updateProject({variables:[...project.variables,{name:'PARAM',type:'VARCHAR2',required:false,description:''}]})}>Add project variable</button></fieldset>
      <fieldset disabled={state.busy}><legend>Project run defaults</legend><p>Apply explicitly with “Use project run defaults” or “New project SQL file”. Transaction mode is controlled separately.</p><label>Timeout (seconds, 0 = unlimited)<input type="number" aria-label="Project query timeout" min="0" max="86400" value={project.run.timeoutSeconds} onChange={event=>updateProject({run:{...project.run,timeoutSeconds:Number(event.target.value)}})}/></label><label>Rows per page<select aria-label="Project page size" value={project.run.pageSize} onChange={event=>updateProject({run:{...project.run,pageSize:Number(event.target.value)}})}>{[100,500,1000,5000,10000].map(size=><option key={size} value={size}>{size}</option>)}</select></label><label><input type="checkbox" checked={project.run.continueOnError} onChange={event=>updateProject({run:{...project.run,continueOnError:event.target.checked}})}/>Continue after script statement errors by default</label></fieldset>
      <footer className="appearance-footer"><button type="button" disabled={state.busy} onClick={()=>{const defaults=structuredClone(defaultProjectRules);update({...defaults,project:{...projectOptions(defaults),dictionary:project.dictionary}})}}>Use defaults</button><button type="button" disabled={state.busy} onClick={close}>Cancel</button><button className="button-primary" disabled={state.busy}>Save project rules</button></footer>
    </form>}
    {!rules&&<footer className="appearance-footer"><button onClick={close}>Close</button></footer>}
  </section></ModalBackdrop>;
}
