import test from 'node:test';
import assert from 'node:assert/strict';
import {postExecutionActions} from '../src/postExecution.js';
test('notifications require the threshold and respect focus modes',()=>{
 assert.deepEqual(postExecutionActions({elapsedMs:12000,focused:true,attention:'unfocused'}),{attention:false});
 assert.deepEqual(postExecutionActions({elapsedMs:12000,focused:false,attention:'unfocused'}),{attention:true});
 assert.deepEqual(postExecutionActions({elapsedMs:9999,focused:false,attention:'always'}),{attention:false});
 assert.deepEqual(postExecutionActions({elapsedMs:0,focused:true,attention:'always',thresholdSeconds:0}),{attention:true});
 assert.deepEqual(postExecutionActions({}),{attention:false});
});
import {formatElapsed,taskbarProgressState} from '../src/postExecution.js';
test('taskbar state is indeterminate while running and shows an unseen failure afterwards',()=>{
 assert.equal(taskbarProgressState({running:true,failedUnseen:true}),'indeterminate');
 assert.equal(taskbarProgressState({failedUnseen:true}),'error');
 assert.equal(taskbarProgressState({}),'none');
});
test('elapsed time is human readable',()=>{
 assert.equal(formatElapsed(450),'0 s');assert.equal(formatElapsed(12400),'12 s');assert.equal(formatElapsed(125000),'2 min 5 s');assert.equal(formatElapsed(3900000),'1 h 5 min');
});
