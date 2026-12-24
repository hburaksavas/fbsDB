import {lazy,Suspense} from 'react';

const DiffEditor=lazy(()=>import('./monacoEditor.js').then(module=>({default:module.DiffEditor})));

// Read-only side-by-side SQL comparison, shared by the comparison window and the review before a compile.
export function SourceDiff({left,right,theme}) {
  return <Suspense fallback={<p role="status">Loading comparison…</p>}><DiffEditor original={left} modified={right} language="sql" theme={theme} options={{readOnly:true,originalEditable:false,automaticLayout:true,minimap:{enabled:false},renderSideBySide:true,scrollBeyondLastLine:false}}/></Suspense>;
}
