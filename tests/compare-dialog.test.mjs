import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
test('comparing and restoring a saved version never write to disk',async()=>{
 const source=await readFile(new URL('../src/CompareDialog.jsx',import.meta.url),'utf8');
 assert.doesNotMatch(source,/file\.save|workspace\.createFile|file\.openPath|sql\.execute/);
 assert.match(source,/file\.history\.list/);assert.match(source,/file\.history\.read/);assert.match(source,/Changes the editor only; save to keep it/);
});
