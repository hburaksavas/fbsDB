import {useRef,useState} from 'react';
import {ModalBackdrop} from './ModalBackdrop';
import {useDialogFocus} from './ConnectionManager';
import {useDatabaseCommand} from './useDatabaseCommand.js';
import {DdlFilesPanel,InvalidPanel,JobsPanel,SearchPanel,SessionsPanel,StoragePanel,TopSqlPanel} from './DatabaseToolPanels.jsx';
import {SchemaComparePanel} from './SchemaComparePanel.jsx';
import {SchemaDiagramPanel} from './SchemaDiagramPanel.jsx';
import {databaseTools} from './databaseToolList.js';
import {sourceCreate} from './schemaCompare.js';

const sourceKinds=['PROCEDURE','FUNCTION','PACKAGE','PACKAGE BODY','TRIGGER','TYPE','TYPE BODY'];

const panels={sessions:SessionsPanel,topSql:TopSqlPanel,invalid:InvalidPanel,search:SearchPanel,jobs:JobsPanel,storage:StoragePanel,compare:SchemaComparePanel,diagram:SchemaDiagramPanel,ddl:DdlFilesPanel};
// Everything here works in its own Oracle session. Nothing runs in the tab's session or transaction.
export function DatabaseToolsDialog({initial,tabId,connectionName,production,owner,owners,tabs,onDraft,onClose}) {
  const ref=useRef(null);useDialogFocus(ref,onClose);
  const commands=useDatabaseCommand(),[tool,setTool]=useState(initial?.tool||'sessions'),[sqlId,setSqlId]=useState(null),Panel=panels[tool],current=databaseTools.find(item=>item.id===tool),[notice,setNotice]=useState('');
  const openObject=async item=>{
    setNotice('');
    try{
      const {sources:[source]}=await commands.call(tabId,'db.sources',{objects:[{owner:item.owner,name:item.name,type:item.type}]});if(!source?.text)throw Error(source?.error||'The source is unavailable.');
      onDraft(sourceKinds.includes(item.type)?`${sourceCreate(source.text,item.type,item.owner,item.name)}\n/\n`:source.text.trim()+'\n',item.name);
    }catch(error){setNotice(error.message)}
  };
  return <ModalBackdrop onClose={onClose}><section ref={ref} className="appearance-modal database-tools" role="dialog" aria-modal="true" aria-label="Database tools">
    <header className="appearance-header"><div><h2>Database tools</h2><p>{connectionName}{production?' · PRODUCTION':''} · uses its own session, apart from your tab's transaction</p></div></header>
    <div className="database-tools-body"><nav aria-label="Database tools">{databaseTools.map(item=><button type="button" key={item.id} aria-current={item.id===tool?'page':undefined} onClick={()=>{setSqlId(null);setTool(item.id)}}>{item.label}</button>)}</nav>
      <main aria-label={current.label}>{notice&&<p className="database-status is-error" role="alert">{notice}</p>}<Panel key={tool} {...commands} tabId={tabId} production={production} owner={initial?.owner||owner} owners={owners} tabs={tabs} table={initial?.table} term={initial?.term} sqlId={sqlId} onDraft={onDraft} onOpenObject={openObject} onShowSql={id=>{setSqlId(id);setTool('topSql')}}/></main></div>
    <footer className="appearance-footer"><span>{current.help}</span><button type="button" className="button-primary" onClick={onClose}>Close</button></footer>
  </section></ModalBackdrop>;
}
