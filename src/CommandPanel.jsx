import {Eraser,Play,Square} from 'lucide-react';
import {useEffect,useRef,useState} from 'react';

const suggestions=80;
// The transcript and input line of a command window. The tab's editor above it holds longer scripts.
export function CommandPanel({lines=[],prompt='SQL> ',question,running,blocked,connected,editorText,onSubmit,onRunEditor,onAnswer,onStop,onClear}) {
  const [text,setText]=useState(''),[answer,setAnswer]=useState(''),history=useRef([]),at=useRef(0),end=useRef(null),input=useRef(null),scroll=useRef(null),follow=useRef(true);
  useEffect(()=>{if(follow.current&&scroll.current)scroll.current.scrollTop=scroll.current.scrollHeight},[lines,question,running]);
  useEffect(()=>{if(!running)input.current?.focus()},[running]);
  useEffect(()=>{setAnswer('');if(question?.kind==='value')end.current?.focus()},[question]);
  const submit=()=>{if(running||blocked)return;if(text.trim()&&history.current.at(-1)!==text)history.current=[...history.current,text].slice(-suggestions);at.current=history.current.length;follow.current=true;onSubmit(text);setText('')};
  const recall=step=>{const next=at.current+step;if(next<0||next>history.current.length)return;at.current=next;setText(history.current[next]||'')};
  const keyDown=event=>{
    if(event.nativeEvent.isComposing)return;
    if(event.key==='Enter'&&!event.shiftKey&&!event.ctrlKey&&!event.altKey){event.preventDefault();submit()}
    else if(!text.includes('\n')&&!event.shiftKey&&!event.ctrlKey&&!event.altKey&&(event.key==='ArrowUp'||event.key==='ArrowDown')){event.preventDefault();recall(event.key==='ArrowUp'?-1:1)}
  };
  return <section className="command-window" aria-label="Command window">
    <div className="command-window-bar"><button type="button" className="button-secondary" disabled={running||blocked||!editorText.trim()} onClick={onRunEditor}><Play size={13}/>Run editor text</button>{running&&<button type="button" className="button-secondary danger" onClick={onStop}><Square size={13}/>Stop</button>}<button type="button" className="button-secondary" disabled={running||!lines.length} onClick={onClear}><Eraser size={13}/>Clear</button><span>{connected?'Type HELP for the commands.':'Connect this tab to run SQL.'}</span></div>
    <div className="command-window-lines" ref={scroll} tabIndex={0} role="log" aria-label="Command output" onScroll={event=>{const box=event.currentTarget;follow.current=box.scrollHeight-box.scrollTop-box.clientHeight<24}}>{lines.map((line,index)=><div key={index} className={`is-${line.kind}`}>{line.text||' '}</div>)}</div>
    {question?.kind==='ddl'?<div className="command-window-question" role="alertdialog" aria-label="Run DDL"><p>Oracle DDL commits before and after it runs and cannot be rolled back. Your answer covers all DDL of this input.</p><pre>{question.text}</pre><div><button type="button" className="button-secondary danger" onClick={()=>onAnswer(true)}>Run DDL</button><button type="button" className="button-secondary" autoFocus onClick={()=>onAnswer(false)}>Do not run</button></div></div>
      :question?<form className="command-window-input" onSubmit={event=>{event.preventDefault();onAnswer(answer)}}><label htmlFor="command-answer">{question.text}</label><input id="command-answer" ref={end} type={question.hidden?'password':'text'} autoComplete="off" spellCheck={false} value={answer} onChange={event=>setAnswer(event.target.value)}/></form>
      :<div className="command-window-input"><label htmlFor="command-input">{prompt}</label><textarea id="command-input" ref={input} aria-label="Command input" rows={Math.min(8,text.split('\n').length)} spellCheck={false} autoComplete="off" readOnly={running} placeholder={running?'Running…':''} value={text} onChange={event=>setText(event.target.value)} onKeyDown={keyDown}/></div>}
  </section>;
}
