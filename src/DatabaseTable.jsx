import {useMemo,useState} from 'react';
import {sortRows} from './databaseToolsModel.js';

// A plain sortable table: columns are {id,label,number,render}. Rows need a stable id.
export function DatabaseTable({label,columns,rows,rowKey,selected,onSelect,rowClass,empty='Nothing to show.',initialSort=null}) {
  const [sort,setSort]=useState(initialSort),shown=useMemo(()=>sort?sortRows(rows,sort.id,sort.direction):rows,[rows,sort]);
  const header=column=>setSort(current=>current?.id!==column.id?{id:column.id,direction:column.number?'desc':'asc'}:current.direction===(column.number?'desc':'asc')?{id:column.id,direction:column.number?'asc':'desc'}:null);
  const choose=(event,row)=>{if(['Enter',' '].includes(event.key)&&event.target===event.currentTarget){event.preventDefault();onSelect(row)}else if(['ArrowDown','ArrowUp'].includes(event.key)&&event.target===event.currentTarget){event.preventDefault();event.currentTarget[event.key==='ArrowDown'?'nextElementSibling':'previousElementSibling']?.focus()}};
  if(!rows.length)return <p className="database-empty" role="status">{empty}</p>;
  return <div className="database-table"><table aria-label={label}><thead><tr>{columns.map(column=><th key={column.id} scope="col" className={column.number?'is-number':undefined} aria-sort={sort?.id===column.id?sort.direction==='asc'?'ascending':'descending':undefined}><button type="button" onClick={()=>header(column)}>{column.label}{sort?.id===column.id?sort.direction==='asc'?' ▲':' ▼':''}</button></th>)}</tr></thead>
    <tbody>{shown.map(row=>{const key=rowKey(row);return <tr key={key} className={`${rowClass?.(row)||''}${selected===key?' is-selected':''}`} {...(onSelect?{tabIndex:0,'aria-selected':selected===key,onClick:()=>onSelect(row),onKeyDown:event=>choose(event,row)}:{})}>{columns.map(column=><td key={column.id} className={column.number?'is-number':undefined} title={column.render?undefined:row[column.id]==null?undefined:String(row[column.id])}>{column.render?column.render(row):row[column.id]==null?'':String(row[column.id])}</td>)}</tr>})}</tbody></table></div>;
}
