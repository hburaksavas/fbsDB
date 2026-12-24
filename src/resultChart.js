// Turns result rows into chart data and scales. Values stay the ones in the grid; nothing is sent to Oracle.

export const chartTypes=[['bar','Bars'],['line','Lines'],['area','Area'],['scatter','Points']];
export const chartLimits={bar:60,line:2000,area:2000,scatter:2000};
// Points need colours that differ in every pair; the palette guarantees that for three only.
export const seriesLimit=type=>type==='scatter'?3:type==='area'?1:8;
const numericType=type=>/NUMBER|FLOAT|DOUBLE|INT|DECIMAL|REAL/i.test(type||'')&&!/INTERVAL/i.test(type||'');
const timeType=type=>/^(DATE|TIMESTAMP)/i.test(type||'');
export function numberOf(value) {
  if(typeof value==='number')return Number.isFinite(value)?value:null;
  if(typeof value!=='string'||!/^\s*[+-]?(\d+\.?\d*|\.\d+)(e[+-]?\d+)?\s*$/i.test(value))return null;
  return Number(value);
}
export const labelOf=value=>value==null?'(null)':typeof value==='object'?value.kind==='temporal'?value.value.replace('T',' ').replace(/ 00:00:00(\.0+)?$/,''):'(object)':String(value);
export function timeOf(value) {
  const text=typeof value==='object'?value?.value:value,match=/^(\d{4})-(\d{2})-(\d{2})(?:[ T](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d+))?)?)?/.exec(text||'');
  return match?Date.UTC(+match[1],match[2]-1,+match[3],+(match[4]||0),+(match[5]||0),+(match[6]||0),Math.floor(Number('0.'+(match[7]||0))*1000)):null;
}
export function chartColumns(columns) {
  return columns.map((column,index)=>({index,name:column.name,numeric:numericType(column.type),time:timeType(column.type)}));
}
export function suggestChart(columns) {
  const list=chartColumns(columns),values=list.filter(column=>column.numeric),time=list.find(column=>column.time),text=list.find(column=>!column.numeric&&!column.time);
  const x=time||text||values[0]||list[0],ys=values.filter(column=>column!==x).slice(0,1);
  return {type:time?'line':text?'bar':values.length>1?'scatter':'bar',x:x?.index??0,ys:ys.map(column=>column.index),aggregate:text||time?'sum':'none'};
}
const reduce={sum:values=>values.reduce((a,b)=>a+b,0),avg:values=>values.reduce((a,b)=>a+b,0)/values.length,min:values=>values.reduce((a,b)=>Math.min(a,b)),max:values=>values.reduce((a,b)=>Math.max(a,b)),count:values=>values.length};

export function chartData(rows,columns,{type,x,ys,aggregate}) {
  const info=chartColumns(columns),series=ys.slice(0,seriesLimit(type)),column=info[x];
  if(!column||!series.length)return {points:[],series:[],scale:'category',skipped:0,total:0};
  const scale=type==='bar'?'category':column.time?'time':column.numeric?'number':'category',place=value=>scale==='time'?timeOf(value):scale==='number'?numberOf(value):labelOf(value);
  const points=[],groups=new Map();let skipped=0;
  for(const row of rows){
    const at=place(row[x]);if(at==null){skipped++;continue}
    const values=series.map(index=>aggregate==='count'?row[index]==null?null:1:numberOf(row[index]));
    if(values.every(value=>value==null)){skipped++;continue}
    if(aggregate==='none'){points.push({x:at,label:labelOf(row[x]),values});continue}
    let group=groups.get(at);if(!group)groups.set(at,group={x:at,label:labelOf(row[x]),lists:series.map(()=>[])});
    values.forEach((value,index)=>{if(value!=null)group.lists[index].push(value)});
  }
  for(const group of groups.values())points.push({x:group.x,label:group.label,values:group.lists.map(list=>list.length?reduce[aggregate](list):null)});
  if(scale!=='category'&&type!=='scatter')points.sort((a,b)=>a.x-b.x);
  const total=points.length;
  return {points:points.slice(0,chartLimits[type]),series:series.map(index=>({index,name:columns[index].name})),scale,skipped,total};
}
export function niceTicks(low,high,count=5) {
  if(low===high){const pad=Math.abs(low)||1;low-=low>0?Math.min(pad,low):pad;high+=pad}
  const rough=(high-low)/count,power=10**Math.floor(Math.log10(rough)),step=[1,2,5,10].map(value=>value*power).find(value=>value>=rough),ticks=[];
  for(let at=Math.floor(low/step);at<=Math.ceil(high/step);at++)ticks.push(Number((at*step).toPrecision(12)));
  return ticks;
}
// Bars and areas show size by their length, so their axis always includes zero.
export function valueTicks(points,type) {
  const values=points.flatMap(point=>point.values).filter(value=>value!=null);if(!values.length)return [0,1];
  let low=Infinity,high=-Infinity;for(const value of values){low=Math.min(low,value);high=Math.max(high,value)}
  return niceTicks(type==='bar'||type==='area'?Math.min(0,low):low,type==='bar'||type==='area'?Math.max(0,high):high);
}
export function formatTick(value,ticks) {
  const largest=Math.max(...ticks.map(Math.abs));
  if(largest>=10000)for(const [size,unit] of [[1e12,'T'],[1e9,'B'],[1e6,'M'],[1e3,'K']])if(largest>=size)return value===0?'0':`${Number((value/size).toFixed(2)).toLocaleString('en-US')}${unit}`;
  return value.toLocaleString('en-US',{maximumFractionDigits:6});
}
export function formatTime(value,span) {
  const text=new Date(value).toISOString();return span>=3*86400000?text.slice(0,10):span>=86400000?text.slice(5,16).replace('T',' '):text.slice(11,19);
}
