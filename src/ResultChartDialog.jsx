import {useEffect,useMemo,useRef,useState} from 'react';
import {ModalBackdrop} from './ModalBackdrop';
import {useDialogFocus} from './ConnectionManager';
import {chartColumns,chartData,chartTypes,formatTick,formatTime,niceTicks,seriesLimit,suggestChart,valueTicks} from './resultChart.js';

const W=920,H=420,L=64,R=24,T=16,B=64;
const full=value=>value==null?'no value':value.toLocaleString('en-US',{maximumFractionDigits:10});
// Colours follow the chosen column, not its position, so removing one series never repaints another.
export function ResultChartDialog({rows,columns,hasMore,filtered,onClose}) {
  const ref=useRef(null),frame=useRef(null);useDialogFocus(ref,onClose);
  const list=useMemo(()=>chartColumns(columns),[columns]),[settings,setSettings]=useState(()=>suggestChart(columns)),[slots,setSlots]=useState(()=>suggestChart(columns).ys),[active,setActive]=useState(null);
  const {type,x,ys,aggregate}=settings,limit=seriesLimit(type),change=next=>{setActive(null);setSettings(current=>({...current,...next}))};
  const data=useMemo(()=>chartData(rows,columns,settings),[rows,columns,settings]),{points,series,scale}=data;
  const toggle=index=>{const next=ys.includes(index)?ys.filter(item=>item!==index):[...ys,index].slice(-limit);setSlots(current=>{const kept=current.map(item=>next.includes(item)?item:null);for(const item of next)if(!kept.includes(item)){const free=kept.indexOf(null);if(free<0)kept.push(item);else kept[free]=item}return kept});change({ys:next})};
  useEffect(()=>{if(ys.length>limit)change({ys:ys.slice(0,limit)})},[ys.length,limit]);
  const color=index=>`var(--chart-${Math.max(0,slots.indexOf(index))%8+1})`;
  const ticks=valueTicks(points,type),low=ticks[0],high=ticks.at(-1),y=value=>T+(H-T-B)*(1-(value-low)/(high-low||1)),width=W-L-R,band=width/Math.max(1,points.length);
  let first=0,last=1,xTicks=[];
  if(scale!=='category'&&points.length){
    first=Infinity;last=-Infinity;for(const point of points){first=Math.min(first,point.x);last=Math.max(last,point.x)}
    if(scale==='number'){xTicks=niceTicks(first,last,7);first=xTicks[0];last=xTicks.at(-1)}
    else{if(first===last){first-=43200000;last+=43200000}xTicks=Array.from({length:6},(_,index)=>first+(last-first)*index/5)}
  }
  const at=(point,index)=>scale==='category'?L+band*(index+.5):L+width*(point.x-first)/(last-first||1);
  const barWidth=Math.min(24,Math.max(1,(band*.8-2*(series.length-1))/Math.max(1,series.length))),every=Math.max(1,Math.ceil(points.length/10)),labelWidth=Math.max(6,Math.floor(band*every/7.4));
  const path=slot=>{let open=false,text='';points.forEach((point,index)=>{const value=point.values[slot];if(value==null){open=false;return}text+=`${open?'L':'M'} ${at(point,index).toFixed(1)} ${y(value).toFixed(1)} `;open=true});return text};
  // One area per unbroken run, so a gap in the data stays a gap.
  const areas=slot=>{const runs=[];let run=[];points.forEach((point,index)=>{if(point.values[slot]==null){if(run.length)runs.push(run);run=[]}else run.push([at(point,index),y(point.values[slot])])});if(run.length)runs.push(run);return runs.map(items=>`M ${items[0][0]} ${y(0)} ${items.map(([a,b])=>`L ${a} ${b}`).join(' ')} L ${items.at(-1)[0]} ${y(0)} Z`)};
  const bar=(left,value)=>{const top=Math.min(y(value),y(0)),height=Math.abs(y(value)-y(0)),r=Math.min(4,barWidth/2,height),bottom=top+height;return value>=0?`M ${left} ${bottom} V ${top+r} Q ${left} ${top} ${left+r} ${top} H ${left+barWidth-r} Q ${left+barWidth} ${top} ${left+barWidth} ${top+r} V ${bottom} Z`:`M ${left} ${top} V ${bottom-r} Q ${left} ${bottom} ${left+r} ${bottom} H ${left+barWidth-r} Q ${left+barWidth} ${bottom} ${left+barWidth} ${bottom-r} V ${top} Z`};
  const point=active==null?null:points[active];
  const move=event=>{
    const box=frame.current.getBoundingClientRect(),px=(event.clientX-box.left)/box.width*W,py=(event.clientY-box.top)/box.height*H;let best=null,distance=Infinity;
    points.forEach((item,index)=>{const dx=at(item,index)-px,away=type==='scatter'?Math.min(...item.values.map(value=>value==null?Infinity:dx*dx+(y(value)-py)**2)):dx*dx;if(away<distance){distance=away;best=index}});
    setActive(type==='scatter'&&distance>1600?null:best);
  };
  const key=event=>{const step={ArrowRight:1,ArrowLeft:-1}[event.key];if(!step&&!['Home','End'].includes(event.key))return;event.preventDefault();setActive(current=>event.key==='Home'?0:event.key==='End'?points.length-1:Math.max(0,Math.min(points.length-1,(current??(step>0?-1:points.length))+step)))};
  const save=()=>{
    const copy=frame.current.cloneNode(true),from=[frame.current,...frame.current.querySelectorAll('*')],to=[copy,...copy.querySelectorAll('*')];
    from.forEach((node,index)=>{const style=getComputedStyle(node);for(const name of ['fill','fill-opacity','stroke','stroke-width','font-family','font-size'])to[index].style.setProperty(name,style.getPropertyValue(name));to[index].removeAttribute('class')});
    copy.querySelectorAll('[data-hover]').forEach(node=>node.remove());copy.setAttribute('xmlns','http://www.w3.org/2000/svg');copy.setAttribute('width',W);copy.setAttribute('height',H);copy.style.background=getComputedStyle(ref.current).backgroundColor;
    const url=URL.createObjectURL(new Blob([new XMLSerializer().serializeToString(copy)],{type:'image/svg+xml'})),link=document.createElement('a');link.href=url;link.download='result-chart.svg';link.click();setTimeout(()=>URL.revokeObjectURL(url),0);
  };
  const title=`${series.map(item=>item.name).join(', ')} by ${columns[x]?.name}`,swatch=item=><i className={type==='line'?'is-line':''} style={{background:color(item.index)}}/>;
  return <ModalBackdrop onClose={onClose}><section ref={ref} className="appearance-modal result-chart" role="dialog" aria-modal="true" aria-label="Chart the result">
    <header className="appearance-header"><div><h2>Chart the result</h2><p>Drawn from the {rows.length.toLocaleString()} rows in the grid{filtered?' that match its filters':''}{hasMore?'. More rows exist in Oracle; load them to include them':''}.</p></div></header>
    <div className="result-chart-body"><div className="result-chart-controls"><label>Chart<select value={type} onChange={event=>change({type:event.target.value,aggregate:event.target.value==='scatter'?'none':type==='scatter'?'sum':aggregate})}>{chartTypes.map(([id,label])=><option key={id} value={id}>{label}</option>)}</select></label>
      <label>Across<select value={x} onChange={event=>change({x:Number(event.target.value)})}>{list.map(column=><option key={column.index} value={column.index}>{column.name}</option>)}</select></label>
      <label>Rows with the same value<select value={aggregate} onChange={event=>change({aggregate:event.target.value})}><option value="none">Drawn one by one</option><option value="sum">Sum</option><option value="avg">Average</option><option value="min">Smallest</option><option value="max">Largest</option><option value="count">Count</option></select></label>
      <button type="button" className="button-secondary" disabled={!points.length} onClick={save}>Save as SVG</button></div>
      <div className="result-chart-series" role="group" aria-label={`Values, at most ${limit}`}><span>Values</span>{list.filter(column=>column.numeric||aggregate==='count').map(column=><label key={column.index}><input type="checkbox" checked={ys.includes(column.index)} onChange={()=>toggle(column.index)}/>{column.name}</label>)}</div>
      {series.length>1&&<div className="result-chart-legend" aria-label="Legend">{series.map(item=><span key={item.index}>{swatch(item)}{item.name}</span>)}</div>}
      {points.length?<div className="result-chart-plot"><svg ref={frame} viewBox={`0 0 ${W} ${H}`} role="img" aria-label={title} tabIndex={0} onPointerMove={move} onPointerLeave={()=>setActive(null)} onKeyDown={key} onBlur={()=>setActive(null)}>
        {ticks.map(tick=><g key={tick}><line className={tick===0?'chart-base':'chart-grid'} x1={L} x2={W-R} y1={y(tick)} y2={y(tick)}/><text x={L-8} y={y(tick)+4} textAnchor="end">{formatTick(tick,ticks)}</text></g>)}
        {scale==='category'?points.map((item,index)=>index%every?null:<text key={index} x={at(item,index)} y={H-B+20} textAnchor="middle">{item.label.length>labelWidth?`${item.label.slice(0,labelWidth-1)}…`:item.label}</text>):xTicks.map((tick,index)=><text key={tick} x={L+width*(tick-first)/(last-first||1)+(index===xTicks.length-1?R-2:0)} y={H-B+20} textAnchor={index===xTicks.length-1?'end':'middle'}>{scale==='time'?formatTime(tick,last-first):formatTick(tick,xTicks)}</text>)}
        <text x={L+width/2} y={H-14} textAnchor="middle">{columns[x]?.name}</text>
        {point&&type!=='bar'&&type!=='scatter'&&<line data-hover className="chart-cross" x1={at(point,active)} x2={at(point,active)} y1={T} y2={H-B}/>}
        {series.map((item,slot)=><g key={item.index} style={{color:color(item.index)}}>
          {type==='bar'&&points.map((entry,index)=>entry.values[slot]==null?null:<path key={index} className="chart-fill" opacity={active!=null&&active!==index?.55:1} d={bar(at(entry,index)-(series.length*barWidth+(series.length-1)*2)/2+slot*(barWidth+2),entry.values[slot])}/>)}
          {type==='area'&&areas(slot).map((d,index)=><path key={index} className="chart-wash" d={d}/>)}{(type==='line'||type==='area')&&<path className="chart-line" d={path(slot)}/>}
          {(type==='scatter'||points.length===1&&type!=='bar')&&points.map((entry,index)=>entry.values[slot]==null?null:<circle key={index} className="chart-dot" cx={at(entry,index)} cy={y(entry.values[slot])} r={active===index?6:4}/>)}
          {type!=='bar'&&type!=='scatter'&&point&&point.values[slot]!=null&&<circle data-hover className="chart-dot" cx={at(point,active)} cy={y(point.values[slot])} r="4"/>}</g>)}
      </svg>{point&&<div className="result-chart-tip" role="status" style={{left:`${at(point,active)/W*100}%`,transform:`translateX(${at(point,active)>W/2?'calc(-100% - 12px)':'12px'})`}}><small>{point.label}</small>{series.map((item,slot)=><span key={item.index}><i className="is-line" style={{background:color(item.index)}}/><strong>{full(point.values[slot])}</strong> {item.name}</span>)}</div>}</div>
      :<p role="status">{ys.length?'No row has a value that can be drawn with these columns.':'Choose at least one numeric column.'}</p>}
      {data.total>points.length&&<p role="note">Showing the first {points.length.toLocaleString()} of {data.total.toLocaleString()} values. Filter or sort the grid to choose others.</p>}
      {data.skipped>0&&<p role="note">{data.skipped.toLocaleString()} rows are left out because they have no number to draw.</p>}
      {points.length>0&&<details><summary>Show the values as a table</summary><div className="database-table"><table aria-label={title}><thead><tr><th scope="col">{columns[x]?.name}</th>{series.map(item=><th key={item.index} scope="col" className="is-number">{item.name}</th>)}</tr></thead><tbody>{points.slice(0,500).map((item,index)=><tr key={index}><td>{item.label}</td>{item.values.map((value,slot)=><td key={slot} className="is-number">{value==null?'':full(value)}</td>)}</tr>)}</tbody></table></div></details>}
    </div><footer className="appearance-footer"><span/><button type="button" className="button-primary" onClick={onClose}>Close</button></footer>
  </section></ModalBackdrop>;
}
