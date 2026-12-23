import React from 'react';
import {createRoot} from 'react-dom/client';
import {SqlResultsView} from '../src/SqlResultsView';

const columns = Array.from({length:24}, (_,i)=>({name:'COLUMN_'+i,type:'NUMBER'}));
const rows = Array.from({length:1000}, (_,r)=>columns.map((_,c)=>r*100+c));
createRoot(document.querySelector('#root')).render(
  <div className="desktop-shell">
    <div className="editor-results-stack">
      <div className="editor-workspace"/>
      <div className="panel-resizer resize-results"/>
      <section className="result-panel" data-collapsed="false">
        <div className="result-header">Results</div>
        <div className="result-set-tabs"><input placeholder="Search results"/><button>Latest</button></div>
        <SqlResultsView result={{columns,rows,executedSql:'select * from example'}} region={{}}/>
      </section>
    </div>
  </div>
);
