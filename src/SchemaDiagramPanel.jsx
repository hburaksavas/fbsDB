import {useCallback,useEffect,useMemo,useRef,useState} from 'react';
import {OwnerSelect,RequestStatus,useRequest} from './DatabaseToolPanels.jsx';
import {diagramLimit,layoutDiagram,neighborhood} from './schemaDiagram.js';

export function SchemaDiagramPanel(props) {
  const request=useRequest(props),{start}=request,[owner,setOwner]=useState(props.owner),[focus,setFocus]=useState(props.table||''),[depth,setDepth]=useState(1),[mode,setMode]=useState('keys'),[zoom,setZoom]=useState(1),[hover,setHover]=useState(null),svg=useRef(null);
  useEffect(()=>{start('db.snapshot',{owner},{keep:false})},[start,owner]);
  const all=request.data?.tables||[],known=all.some(table=>table.name===focus),tables=useMemo(()=>known?neighborhood(all,focus,depth):all,[all,focus,depth,known]),shown=tables.slice(0,diagramLimit);
  const plan=useMemo(()=>shown.length?layoutDiagram(shown,mode):null,[tables,mode]);
  const linked=useMemo(()=>new Set(hover&&plan?[hover,...plan.lines.flatMap(line=>line.from===hover?[line.to]:line.to===hover?[line.from]:[])]:[]),[hover,plan]);
  const save=useCallback(()=>{
    // The saved file stands alone, so the theme's colours are written into it.
    const copy=svg.current.cloneNode(true),from=[svg.current,...svg.current.querySelectorAll('*')],to=[copy,...copy.querySelectorAll('*')];
    from.forEach((node,index)=>{const style=getComputedStyle(node);for(const name of ['fill','stroke','stroke-width','font-family','font-size','font-weight','opacity'])to[index].style.setProperty(name,style.getPropertyValue(name));to[index].removeAttribute('class');to[index].removeAttribute('tabindex')});
    copy.setAttribute('xmlns','http://www.w3.org/2000/svg');copy.setAttribute('width',plan.width);copy.setAttribute('height',plan.height);copy.style.background=getComputedStyle(svg.current.parentElement).backgroundColor;
    const url=URL.createObjectURL(new Blob([new XMLSerializer().serializeToString(copy)],{type:'image/svg+xml'})),link=document.createElement('a');link.href=url;link.download=`${owner}${focus?`-${focus}`:''}-diagram.svg`;link.click();setTimeout(()=>URL.revokeObjectURL(url),0);
  },[plan,owner,focus]);
  return <><div className="database-bar"><OwnerSelect owners={props.owners} value={owner} onChange={value=>{setOwner(value);setFocus('')}}/><label>Around table<select value={known?focus:''} onChange={event=>setFocus(event.target.value)}><option value="">All tables</option>{all.map(table=><option key={table.name}>{table.name}</option>)}</select></label>
    {known&&<label>Distance<select value={depth} onChange={event=>setDepth(Number(event.target.value))}>{[1,2,3,4].map(value=><option key={value} value={value}>{value} foreign key{value>1?'s':''}</option>)}</select></label>}<label>Columns<select value={mode} onChange={event=>setMode(event.target.value)}><option value="keys">Keys</option><option value="all">All</option><option value="names">None</option></select></label>
    <label>Size<select value={zoom} onChange={event=>setZoom(Number(event.target.value))}>{[0.5,0.75,1,1.25,1.5].map(value=><option key={value} value={value}>{value*100}%</option>)}</select></label><button type="button" className="button-secondary" disabled={!plan} onClick={save}>Save as SVG</button></div>
    <RequestStatus request={request}/>{request.data&&!all.length&&<p className="database-empty" role="status">{owner} has no tables that this account can see.</p>}
    {tables.length>shown.length&&<p role="note">Showing {shown.length} of {tables.length} tables. Choose a table to see its surroundings.</p>}
    {plan&&<div className="schema-diagram" tabIndex={0} role="group" aria-label={`Diagram of ${shown.length} tables of ${owner}`}><svg ref={svg} viewBox={`0 0 ${plan.width} ${plan.height}`} width={plan.width*zoom} height={plan.height*zoom} role="img" aria-label={`${shown.length} tables and ${plan.lines.length} foreign keys`}>
      {plan.lines.map((line,index)=><g key={index} className={`diagram-line${hover?line.from===hover||line.to===hover?' is-near':' is-far':''}`}><title>{`${line.name}: ${line.from} (${line.columns.join(', ')}) → ${line.to} (${line.refColumns.join(', ')})`}</title><path d={line.path}/>
        {!line.unique&&<path d={`M ${line.x1} ${line.y1-5} L ${line.x1+line.side*9} ${line.y1} L ${line.x1} ${line.y1+5}`}/>}{line.optional&&<circle cx={line.x1+line.side*14} cy={line.y1} r="3"/>}</g>)}
      {plan.boxes.map(box=><g key={box.name} className={`diagram-table${box.name===focus?' is-focus':''}${hover&&!linked.has(box.name)?' is-far':''}`} transform={`translate(${box.x} ${box.y})`} onMouseEnter={()=>setHover(box.name)} onMouseLeave={()=>setHover(null)} onDoubleClick={()=>setFocus(box.name)}>
        <rect width={box.width} height={box.height} rx="4"/><text className="diagram-name" x="10" y="19">{box.name.length*8+20>box.width?`${box.name.slice(0,Math.floor((box.width-30)/8))}…`:box.name}<title>{box.name}</title></text>{box.rows.length>0&&<line x1="0" x2={box.width} y1={plan.head} y2={plan.head}/>}
        {box.rows.map((row,index)=>{const y=plan.head+index*plan.row+14;return <g key={row.name}><text x="10" y={y} className={row.key?'diagram-key':undefined}>{row.name}{row.required&&!row.key?' *':''}</text><text x={box.width-10} y={y} textAnchor="end" className="diagram-type">{row.key?'PK ':''}{row.foreign?'FK ':''}{row.type}</text></g>})}</g>)}
    </svg></div>}
    {plan&&<p className="database-summary">The fork marks the table that holds the foreign key; a circle means the reference may be empty. * is a required column. Double-click a table to see only its surroundings.</p>}
  </>;
}
