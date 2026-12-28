import { useState } from 'react';
import { Bug, Play, ArrowDownToLine, ArrowRightToLine, ArrowUpFromLine, Square, X } from 'lucide-react';
import { ModalBackdrop } from './ModalBackdrop';

// FI-007: the debugger's controls, call stack and values while a run is active.
export function DebugPanel({ debug, onStep, onStop, onSelectFrame, watches, onAddWatch, onRemoveWatch, onSetValue }) {
  const [watch, setWatch] = useState('');
  if (!debug) return null;
  const paused = debug.status === 'paused';
  const status = debug.status === 'paused' ? `Paused at ${debug.location?.name || 'anonymous block'}${debug.location?.line ? ` line ${debug.location.line}` : ''}` : debug.status === 'starting' ? 'Starting…' : 'Running…';
  const steps = [['continue', 'Continue (F8)', Play], ['over', 'Step over (F10)', ArrowRightToLine], ['into', 'Step into (F11)', ArrowDownToLine], ['out', 'Step out (Shift+F11)', ArrowUpFromLine]];
  return <section className="debug-panel" role="region" aria-label="Debugger">
    <header><Bug size={14} /><strong role="status" aria-live="polite">{status}</strong>
      <div className="debug-panel-actions">{steps.map(([mode, label, Icon]) => <button type="button" key={mode} className="icon-button" aria-label={label} title={label} disabled={!paused} onClick={() => onStep(mode)}><Icon size={14} /></button>)}
        <button type="button" className="icon-button" aria-label="Stop debugging" title="Stop debugging: the call is aborted" onClick={onStop}><Square size={14} /></button></div>
    </header>
    {paused && debug.conditionError && <p className="debug-condition-error" role="alert">Paused because the condition of this breakpoint could not be evaluated. {debug.conditionError}</p>}
    {paused && <div className="debug-panel-body">
      <div className="debug-stack"><h3>Call stack</h3><ol aria-label="Call stack">{debug.frames.map(frame => <li key={frame.frame}><button type="button" aria-current={frame.frame === debug.selected ? 'true' : undefined} onClick={() => onSelectFrame(frame.frame)}>{frame.name ? `${frame.owner}.${frame.name}` : 'anonymous block'}<small>{frame.type === 'BLOCK' ? '' : `${frame.type.toLowerCase()} · `}line {frame.line}</small></button></li>)}</ol></div>
      <div className="debug-values"><h3>Values</h3>
        {debug.values === null ? <p className="muted">Reading values…</p> : debug.valuesError ? <p className="muted">{debug.valuesError}</p> : !debug.values.length ? <p className="muted">No readable variables here.</p> :
          <table aria-label="Variable values"><tbody>{debug.values.map(value => <tr key={value.name}><th scope="row">{value.name.toLowerCase()}</th><td className={value.state === 'value' ? '' : 'muted'}>{value.state === 'unavailable' ? 'not a single value; watch an element such as name(1)' : <DebugValue key={`${debug.selected} ${value.value}`} value={value} onSet={onSetValue} />}</td></tr>)}</tbody></table>}
        <h3>Watches</h3>
        {watches.length > 0 && <table aria-label="Watches"><tbody>{watches.map(expression => {
          const result = debug.watched?.find(item => item.expression === expression);
          return <tr key={expression}><th scope="row">{expression}</th><td className={result?.state === 'value' ? '' : 'muted'}>{!result ? debug.watched ? 'not available here' : '…' : result.state === 'value' ? result.value : result.state === 'null' ? 'NULL' : result.message}</td><td><button type="button" className="icon-button" aria-label={`Remove watch ${expression}`} onClick={() => onRemoveWatch(expression)}><X size={12} /></button></td></tr>;
        })}</tbody></table>}
        <form onSubmit={event => { event.preventDefault(); onAddWatch(watch); setWatch(''); }}><input aria-label="Add watch" placeholder="Add an expression, such as v_total * 2" spellCheck={false} value={watch} onChange={event => setWatch(event.target.value)} /></form>
      </div>
    </div>}
  </section>;
}

// A value that becomes an input when it is clicked. Enter sets it in the paused call.
function DebugValue({ value, onSet }) {
  const shown = value.state === 'null' ? 'NULL' : value.value, [text, setText] = useState(null), [error, setError] = useState(''), [busy, setBusy] = useState(false);
  // A long value arrives shortened, so editing it would cut it.
  if (value.fixed || shown?.length >= 4000) return shown;
  if (text === null) return <button type="button" className="debug-value" aria-label={`Change ${value.name.toLowerCase()}`} title="Change this value" onClick={() => setText(value.value ?? '')}>{shown || ' '}</button>;
  const save = async () => { if (busy) return; setBusy(true); const message = await onSet(value.name, text === '' ? null : text); setBusy(false); setError(message); if (!message) setText(null); };
  return <><input autoFocus aria-label={`New value of ${value.name.toLowerCase()}`} placeholder="NULL" spellCheck={false} readOnly={busy} value={text} onChange={event => setText(event.target.value)}
    onKeyDown={event => { if (event.key === 'Enter' && !event.nativeEvent.isComposing) { event.preventDefault(); save(); } else if (event.key === 'Escape') { event.stopPropagation(); setText(null); setError(''); } }} />{error && <small role="alert">{error}</small>}</>;
}

export function BreakpointConditionDialog({ prompt }) {
  const [text, setText] = useState(prompt?.condition || '');
  if (!prompt) return null;
  return <ModalBackdrop onClose={() => prompt.resolve(null)}>
    <form className="appearance-modal debug-condition" role="dialog" aria-modal="true" aria-label="Breakpoint condition" onSubmit={event => { event.preventDefault(); prompt.resolve(text); }}>
      <header className="appearance-header"><div><div className="eyebrow">BREAKPOINT · LINE {prompt.line}</div><h2>Pause only when</h2>
        <input autoFocus aria-label="Condition" placeholder="i > 100 AND v_name = 'ADA'" spellCheck={false} maxLength={2000} value={text} onChange={event => setText(event.target.value)} />
        <p>A PL/SQL condition on the variables of this unit. Leave it empty to pause every time. It takes effect with the next debug run.</p>
      </div></header>
      <footer className="appearance-footer"><button type="button" className="button-secondary" onClick={() => prompt.resolve(null)}>Cancel</button><button type="submit" className="button-primary">Save</button></footer>
    </form>
  </ModalBackdrop>;
}

export function DebugCompileDialog({ prompt }) {
  if (!prompt) return null;
  return <ModalBackdrop onClose={() => prompt.resolve(false)}>
    <section className="appearance-modal transaction-guard" role="alertdialog" aria-modal="true" aria-label="Compile for debugging">
      <header className="appearance-header"><div><div className="eyebrow">COMPILE FOR DEBUGGING</div><h2>Recompile {prompt.objects.length} unit{prompt.objects.length === 1 ? '' : 's'} with debug information?</h2>
        <p>Breakpoints need units compiled with debug information. These units are compiled with ALTER … COMPILE DEBUG in the database, for every session that uses them:</p>
        <ul>{prompt.objects.map(item => <li key={`${item.owner}.${item.name}.${item.type}`}><code>{item.owner}.{item.name}</code> ({item.type.toLowerCase()})</li>)}</ul>
        <p>Debug-compiled code runs a little slower. Compile them normally again when you are done.</p>
      </div></header>
      <footer className="appearance-footer"><button type="button" className="button-secondary" onClick={() => prompt.resolve(false)}>Cancel</button><button type="button" className="button-primary" onClick={() => prompt.resolve(true)}>Compile and debug</button></footer>
    </section>
  </ModalBackdrop>;
}
