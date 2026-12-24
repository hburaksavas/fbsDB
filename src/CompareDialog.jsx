import {useEffect,useRef,useState} from 'react';
import {ModalBackdrop} from './ModalBackdrop';
import {useDialogFocus} from './ConnectionManager';
import {SourceDiff} from './SourceDiff';
import {comparisonSummary,placeSources,readDroppedFiles} from './compareSources';
import {sendNativeCommand,subscribeNativeMessages} from './nativeBridge';

const size=bytes=>bytes<1024?`${bytes} B`:`${(bytes/1024).toFixed(bytes<10240?1:0)} KB`;

// Compares two of: editor text, clipboard, dropped files and earlier saved versions of the open file (path). Nothing is opened, saved or
// executed. Restoring a version only edits the editor (undoable). initial.history starts with the newest saved version on the left.
export function CompareDialog({initial,path,editorText,theme,onRestore,onClose}) {
  const ref=useRef(null);useDialogFocus(ref,onClose);
  const requests=useRef(new Map());
  const [sources,setSources]=useState({left:initial.left,right:initial.right}),[notice,setNotice]=useState(initial.notice||''),[dragging,setDragging]=useState(false);
  const [versions,setVersions]=useState(null),[reading,setReading]=useState(null);
  const readVersion=entry=>{setReading(entry);requests.current.set('read',sendNativeCommand('file.history.read',{path,id:entry.id}));requests.current.set('entry',entry)};
  useEffect(()=>{
    if(!path)return;
    const unsubscribe=subscribeNativeMessages(message=>{
      if(message.type!=='file.history'||requests.current.get(message.operation)!==message.requestId)return;
      requests.current.delete(message.operation);
      if(message.operation==='list'){const entries=message.entries||[];setVersions(entries);if(initial.history&&entries.length)readVersion(entries[0]);return}
      const entry=requests.current.get('entry');setReading(null);
      if(message.content==null){setNotice('This version could not be read.');return}
      setSources(current=>({...current,left:{label:`Saved ${new Date(entry.savedAt).toLocaleString()}`,text:message.content,versionId:entry.id}}));
    });
    requests.current.set('list',sendNativeCommand('file.history.list',{path}));
    return unsubscribe;
  },[path]);
  // A source chosen by hand wins over a version that is still being read.
  const choose=update=>{requests.current.delete('read');setReading(null);setNotice('');setSources(update)};
  const drop=async event=>{
    event.preventDefault();setDragging(false);
    const {accepted,rejected}=await readDroppedFiles(event.dataTransfer?.files);
    if(accepted.length)choose(current=>placeSources(current,accepted));
    setNotice(rejected.map(item=>`${item.name}: ${item.reason}`).join(' '));
  };
  const useClipboard=async side=>{try{const text=await navigator.clipboard.readText();choose(current=>({...current,[side]:{label:'Clipboard',text}}))}catch{setNotice('The clipboard could not be read.')}};
  const swap=()=>choose(current=>({left:current.right,right:current.left}));
  const version=[sources.left,sources.right].find(source=>source?.versionId);
  return <ModalBackdrop onClose={onClose}><section ref={ref} className={`appearance-modal compare-dialog${dragging?' dragging':''}`} role="dialog" aria-modal="true" aria-label="Compare sources" onDragOver={event=>{event.preventDefault();setDragging(true)}} onDragLeave={()=>setDragging(false)} onDrop={drop}>
   <header className="appearance-header"><div><h2>Compare</h2><p>Drop one or two text files here, or use the editor text, the clipboard{path?' or an earlier saved version':''}. Comparing never opens, saves or executes anything.</p></div></header>
   <div className="compare-controls">
    {['left','right'].map(side=><div key={side} className="compare-side"><b>{side==='left'?'Left':'Right'}: {sources[side]?.label||'empty'}</b><span><button type="button" className="button-secondary" onClick={()=>choose(current=>({...current,[side]:{label:'Current editor',text:editorText}}))}>Editor</button><button type="button" className="button-secondary" onClick={()=>useClipboard(side)}>Clipboard</button></span></div>)}
    <button type="button" className="button-secondary" disabled={!sources.left&&!sources.right} onClick={swap}>Swap sides</button>
   </div>
   <p className="compare-summary" role="status">{reading?'Loading version…':comparisonSummary(sources.left,sources.right)}</p>
   {notice&&<p className="compare-summary" role="alert">{notice}</p>}
   <div className={`compare-body${path?' with-versions':''}`}>
    {path&&<section className="compare-versions" aria-label="Local history"><h3>Saved versions</h3><ol>{versions===null?<li><p role="status">Reading history…</p></li>:versions.length?versions.map(entry=><li key={entry.id}><button type="button" aria-pressed={(reading?.id||version?.versionId)===entry.id} onClick={()=>readVersion(entry)}><b>{new Date(entry.savedAt).toLocaleString()}</b><small>{size(entry.bytes)}</small></button></li>):<li><p>No earlier versions yet. A version is kept each time a changed file is saved.</p></li>}</ol><p>Kept privately on this computer, not in the workspace or Git.</p></section>}
    <div className="compare-editor">{sources.left&&sources.right?<SourceDiff key={`${sources.left.label}|${sources.right.label}`} left={sources.left.text} right={sources.right.text} theme={theme}/>:<div className="compare-drop" aria-label="Drop files here">Drop files here</div>}</div>
   </div>
   <footer className="appearance-footer">{version&&<button type="button" className="button-secondary" title="Changes the editor only; save to keep it" onClick={()=>{try{onRestore(version.text)}catch(failure){setNotice(failure.message)}}}>Restore this version in the editor</button>}<button type="button" className="button-primary" onClick={onClose}>Close</button></footer>
  </section></ModalBackdrop>;
}
