import test from 'node:test';
import assert from 'node:assert/strict';
import { collectDrafts, draftKey } from '../src/storedDrafts.js';

// The key a second window of fbsDB 0.7.1 or older saved its unsaved SQL under.
const leftBy = name => `${draftKey}.${name}`;

function memoryStorage(entries) {
  const map = new Map(Object.entries(entries));
  return { get length() { return map.size; }, key: index => [...map.keys()][index] ?? null, getItem: key => map.has(key) ? map.get(key) : null, setItem: (key, value) => map.set(key, String(value)), removeItem: key => map.delete(key), map };
}

test('unsaved SQL of other windows joins the recovery offer once, without duplicates', () => {
  const file = (id, content) => ({ id, name: `${id}.sql`, path: null, content, dirty: true, connectionProfileId: null });
  const storage = memoryStorage({
    [draftKey]: JSON.stringify({ version: 1, savedAt: 1, activeTabId: 'a', files: [file('a', 'one')] }),
    [leftBy('w2')]: JSON.stringify({ version: 1, savedAt: 2, activeTabId: 'b', files: [file('b', 'two'), file('a', 'one')] }),
    'fbsdb.other': 'kept',
  });
  const recovery = collectDrafts(storage);
  assert.deepEqual(recovery.files.map(item => item.id), ['a', 'b']);
  assert.equal(storage.getItem(leftBy('w2')), null);
  assert.equal(storage.getItem('fbsdb.other'), 'kept');
  assert.deepEqual(collectDrafts(storage).files.map(item => item.id), ['a', 'b']);
});

const snapshot=(id,content,savedAt)=>JSON.stringify({
  version:1,savedAt,activeTabId:id,
  files:[{id,name:id+'.sql',dirty:true,content,session:{password:'not-a-draft-field'}}]
});

test('drafts of windows from several earlier launches are all recovered, without other fields',()=>{
  const storage=memoryStorage({
    [leftBy('old.second')]:snapshot('old','recover me',9),
    [leftBy('w3')]:snapshot('legacy','legacy draft',8)
  });
  assert.deepEqual(collectDrafts(storage).files.map(f=>f.id),['old','legacy']);
  assert.equal(storage.getItem(draftKey).includes('not-a-draft-field'),false);
});

test('a moved tab uses its newest saved text regardless of which window wrote it',()=>{
  for(const latest of ['main','second']){
    const storage=memoryStorage(Object.fromEntries(['main','second'].map(id=>[
      id==='main'?draftKey:leftBy(id),snapshot('same-tab',id,id===latest?20:10)
    ])));
    const result=collectDrafts(storage);
    assert.deepEqual(result.files.map(f=>f.content),[latest]);
    assert.equal(collectDrafts(storage).files[0].content,latest);
  }
});

test('quota failure returns a recovery offer without dropping either original snapshot',()=>{
  const storage=memoryStorage({
    [draftKey]:snapshot('a','one',10),
    [leftBy('second')]:snapshot('b','two',20)
  });
  const before=[...storage.map];
  storage.setItem=()=>{throw Error('Quota exceeded');};
  assert.deepEqual(collectDrafts(storage).files.map(f=>f.content),['one','two']);
  assert.deepEqual([...storage.map],before);
});

test('cleanup preserves malformed drafts and any snapshot changed during the merge',()=>{
  const child=leftBy('second'),invalid=leftBy('other');
  const storage=memoryStorage({[child]:snapshot('x','first',1),[invalid]:'{'});
  const write=storage.setItem;
  storage.setItem=(key,value)=>{write(key,value);write(child,snapshot('x','edited',2));};
  collectDrafts(storage);
  assert.equal(storage.getItem(child),snapshot('x','edited',2));
  assert.equal(storage.getItem(invalid),'{');
});

test('a blank peer created while recovery is pending does not replace or add a draft',()=>{
  const storage=memoryStorage({
    [draftKey]:snapshot('old-id','unsaved SQL',10),
    [leftBy('previous.second')]:JSON.stringify({version:1,savedAt:20,files:
      ['old-id','new-id'].map(id=>({id,name:'Query 1',content:'',path:null,dirty:false}))})
  });
  assert.deepEqual(collectDrafts(storage).files.map(f=>f.content),['unsaved SQL']);
});
