import {Feedback} from './Feedback';
import { useMemo, useState } from "react";
import { comparePlans, makePlanTree, planAdvice } from "./explainPlanModel.js";
import { formatBytes, formatSeconds } from "./databaseToolsModel.js";
import { Activity, ChevronDown, ChevronRight, FileText, GitBranch, GitCompare, ListTree } from "lucide-react";

function PlanNodeCard({ node, selected, onSelect }) {
  const category = /TABLE ACCESS|INDEX|TABLE FULL|INDEX FAST/i.test(node.operation) ? "source" : /JOIN|HASH|NESTED LOOPS|MERGE JOIN/i.test(node.operation) ? "join" : "result";
  return <button className={`explain-node-card plan-node-${category}${selected ? " selected" : ""}`} onClick={() => onSelect(node.id)} aria-pressed={selected}>
    <span className="explain-node-operation">{node.operation}{node.options ? ` · ${node.options}` : ""}</span>
    {node.object && <span className="explain-node-object">{node.object}</span>}
    <span className="explain-node-metrics"><span>Cost <b>{node.cost ?? "—"}</b></span><span>Rows <b>{node.rows ?? "—"}</b></span></span>
  </button>;
}

function DiagramBranch({ node, selectedId, onSelect, ancestors = new Set() }) {
  if (ancestors.has(String(node.id))) return null;
  const nextAncestors = new Set(ancestors).add(String(node.id));
  return <div className="explain-diagram-branch">
    <PlanNodeCard node={node} selected={String(selectedId) === String(node.id)} onSelect={onSelect} />
    {!!node.children.length && <div className="explain-diagram-children">{node.children.map(child => <DiagramBranch key={child.id} node={child} selectedId={selectedId} onSelect={onSelect} ancestors={nextAncestors} />)}</div>}
  </div>;
}

function NestedStep({ node, depth, selectedId, onSelect, ancestors = new Set() }) {
  if (ancestors.has(String(node.id))) return null;
  const nextAncestors = new Set(ancestors).add(String(node.id));
  const title = `${node.operation}${node.options ? ` · ${node.options}` : ""}${node.object ? ` · ${node.object}` : ""}`;
  return <details className={`explain-step${String(selectedId) === String(node.id) ? " selected" : ""}`} open={depth < 1}>
    <summary onClick={() => onSelect(node.id)}>{node.children.length ? <ChevronDown className="step-open-icon" size={14} /> : <ChevronRight size={14} />}<span>{title}</span><small>Cost {node.cost ?? "—"} · Rows {node.rows ?? "—"}</small></summary>
    {node.children.length > 0 && <div className="explain-step-children">{node.children.map(child => <NestedStep key={child.id} node={child} depth={depth + 1} selectedId={selectedId} onSelect={onSelect} ancestors={nextAncestors} />)}</div>}
  </details>;
}

function PlanChanges({ difference }) {
  if (!difference) return <p role="status">These plans are too large to compare.</p>;
  return <div className="explain-plan-changes" aria-label="Changes since the previous plan"><p>{difference.same ? "The steps are the same as in the previous plan of this tab." : "Compared with the previous plan of this tab."} Cost {difference.costBefore ?? "—"} → {difference.costAfter ?? "—"}</p>{difference.rows.map((row, index) => <div key={index} data-kind={row.kind}><span>{row.kind === "gone" ? "−" : row.kind === "new" ? "+" : ""}</span><span>{row.text}</span><span>{row.kind === "same" ? row.before === row.after ? `cost ${row.after ?? "—"}` : `cost ${row.before ?? "—"} → ${row.after ?? "—"}` : `cost ${row.before ?? row.after ?? "—"}`}</span></div>)}</div>;
}

export function ExplainPlanView({ result, loading = false, error = "", mode = "diagram", onModeChange, previous = null }) {
  const roots = useMemo(() => makePlanTree(result), [result]);
  const [selectedId, setSelectedId] = useState(null), [copied, setCopied] = useState(false);
  const advice = useMemo(() => planAdvice(roots), [roots]);
  const difference = useMemo(() => mode === "changes" && previous ? comparePlans(makePlanTree(previous), roots) : null, [mode, previous, roots]);
  const text = result?.text?.join("\n") || "";
  const view = mode === "text" && !text || mode === "changes" && !previous ? "diagram" : mode;
  const modes = [["diagram", "Diagram", GitBranch], ["nested", "Nested steps", ListTree], ...(text ? [["text", "Oracle text", FileText]] : []), ...(previous ? [["changes", "Changes", GitCompare]] : [])];
  const copy = async () => { await navigator.clipboard.writeText(text); setCopied(true); setTimeout(() => setCopied(false), 1500); };
  const nodes = useMemo(() => {
    const all = [];
    const visit = (node, ancestors = new Set()) => {
      if (ancestors.has(String(node.id))) return;
      all.push(node);
      const next = new Set(ancestors).add(String(node.id));
      node.children.forEach(child => visit(child, next));
    };
    roots.forEach(root => visit(root));
    return all;
  }, [roots]);
  const selected = nodes.find(node => String(node.id) === String(selectedId)) || roots[0] || null;

  if (loading) return <div className="explain-plan-empty"><Activity size={20} className="connection-progress-spinner" /><b>Building execution plan…</b><span>Oracle is preparing the plan for the current statement.</span></div>;
  if (error) return <Feedback title="Execution plan unavailable">{error}</Feedback>;
  if(result?.planKind==='runtime')return <section className="runtime-cursor-plan" aria-label="Executed cursor plan"><header><strong>Executed cursor plan · SQL ID {result.sqlId}</strong><p>Oracle cursor cache · ALLSTATS LAST · all child cursors. Last-execution statistics may reflect another session; this is not a measurement limited to this run.</p><p>Actual row and timing statistics are shown only when collected by Oracle. This action does not rerun SQL, collect new statistics or change session settings.</p></header><pre>{result.lines?.join('\n')||'No cached plan is available for this SQL ID.'}</pre></section>;
  if (!roots.length) return <div className="explain-plan-empty"><GitBranch size={20} /><b>No plan steps returned</b><span>Run Explain Plan for the current SQL statement.</span></div>;

  return <section className="explain-plan-view" aria-label="Execution plan">
    <header className="explain-plan-toolbar"><div><strong>Execution plan</strong><span>{nodes.length} steps · estimated cost {roots[0]?.cost ?? "—"}</span></div><div className="explain-plan-mode" role="group" aria-label="Execution plan view">
      {modes.map(([id, label, Icon]) => <button key={id} className={view === id ? "active" : ""} onClick={() => onModeChange?.(id)} aria-pressed={view === id}><Icon size={14} /> {label}</button>)}
      {text && <button onClick={copy}>{copied ? "Copied" : "Copy"}</button>}
    </div></header>
    {advice.length > 0 && <ul className="explain-plan-advice" aria-label="Things to check in this plan">{advice.map((item, index) => <li key={index} data-level={item.level}><button onClick={() => setSelectedId(item.id)}><b>{item.level === "warning" ? "Check" : "Note"} · step {item.id}</b> {item.text}</button></li>)}</ul>}
    <div className={`explain-plan-workspace ${view === "diagram" ? "diagram-mode" : "nested-mode"}`}>
      <div className="explain-plan-scroll">
        {view === "text" ? <pre className="explain-plan-text">{text}</pre> : view === "changes" ? <PlanChanges difference={difference} /> : view === "diagram" ? <div className="explain-diagram-canvas">{roots.map(root => <DiagramBranch key={root.id} node={root} selectedId={selected?.id} onSelect={setSelectedId} />)}</div> : <div className="explain-nested-list">{roots.map(root => <NestedStep key={root.id} node={root} depth={0} selectedId={selected?.id} onSelect={setSelectedId} />)}</div>}
      </div>
      <aside className="explain-plan-details"><div className="explain-plan-details-heading"><span>SELECTED STEP</span><b>{selected.operation}</b>{selected.object && <small>{selected.object}</small>}</div>
        <div className="explain-plan-detail-metrics"><div><span>Options</span><b>{selected.options ?? "—"}</b></div><div><span>Estimated cost</span><b>{selected.cost ?? "—"}</b></div><div><span>Estimated rows</span><b>{selected.rows ?? "—"}</b></div><div><span>Estimated size</span><b>{formatBytes(selected.bytes) || "—"}</b></div>{selected.seconds != null && <div><span>Estimated time</span><b>{formatSeconds(selected.seconds)}</b></div>}{selected.ioCost != null && <div><span>I/O cost</span><b>{selected.ioCost}</b></div>}{selected.temp != null && <div><span>Temporary space</span><b>{formatBytes(selected.temp)}</b></div>}{selected.partitionStart != null && <div><span>Partitions</span><b>{selected.partitionStart} – {selected.partitionStop}</b></div>}</div>
        {selected.access && <div className="explain-plan-predicate"><span>Finds rows by</span><code>{selected.access}</code></div>}{selected.filter && <div className="explain-plan-predicate"><span>Then keeps rows where</span><code>{selected.filter}</code></div>}
      </aside>
    </div>
    <footer className="explain-plan-legend"><span><i className="plan-legend-source" /> Data access</span><span><i className="plan-legend-join" /> Join</span><span><i className="plan-legend-result" /> Result / other</span><small>Estimates from Oracle’s optimizer; actual runtime can differ.</small></footer>
  </section>;
}
