import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync,readdirSync} from 'node:fs';
import {anchoredPoint,popupPoint,tooltipAnchor,tooltipPoint,unzoomedRect} from '../src/popupPosition.js';

const view={width:1000,height:600};
test('a menu opens at the pointer, on its other side near an edge, and stays inside the window',()=>{
  assert.deepEqual(popupPoint({x:100,y:80},{width:200,height:300},view),{left:100,top:80});
  assert.deepEqual(popupPoint({x:900,y:500},{width:200,height:300},view),{left:700,top:200});
  assert.deepEqual(popupPoint({x:100,y:300},{width:200,height:400},view),{left:100,top:194});
  assert.deepEqual(popupPoint({x:2,y:2},{width:200,height:900},view),{left:6,top:6});
});
test('a button menu flips above its button and never covers it when there is room',()=>{
  const size={width:200,height:200};
  assert.deepEqual(anchoredPoint({left:50,top:20,bottom:44},size,view),{left:50,top:48});
  assert.deepEqual(anchoredPoint({left:950,top:550,bottom:574},size,view),{left:792,top:346});
});
test('a tooltip sits at its control, and at the pointer on a large area',()=>{
  const button={left:100,right:130,top:200,bottom:224,width:30,height:24},size={width:80,height:20};
  assert.deepEqual(tooltipPoint(tooltipAnchor(button,{x:102,y:210}),size,view),{left:75,top:172});
  const area={left:0,right:1000,top:100,bottom:600,width:1000,height:500};
  assert.deepEqual(tooltipPoint(tooltipAnchor(area,{x:700,y:400}),size,view),{left:660,top:364});
  assert.equal(tooltipPoint({left:10,right:30,top:4,bottom:24},size,view).top,32);
});
test('screen pixels are converted by the interface scale',()=>{
  assert.deepEqual(unzoomedRect({left:125,top:250,right:250,bottom:375,width:125,height:125},1.25),{left:100,top:200,right:200,bottom:300,width:100,height:100});
});
test('popups are positioned only through the shared helper',()=>{
  for(const file of readdirSync('src').filter(name=>/\.jsx?$/.test(name)&&name!=='popupPosition.js')){
    const text=readFileSync('src/'+file,'utf8');
    assert.doesNotMatch(text,/style\.(left|top)\s*=\s*`\$\{Math\.max/,file+' places a popup without the interface scale');
    assert.doesNotMatch(text,/\b(left|top|x|y):[^,;}]*Math\.min\([^;}]*\b(innerWidth|innerHeight|documentElement\.clientWidth|documentElement\.clientHeight)-\d{2}/,file+' clamps a popup with a guessed size');
  }
});
test('the Monaco placement edits still match the installed version',async()=>{
  const {applyMonacoZoom,monacoZoomEdits}=await import('../scripts/build/monaco-interface-zoom.mjs');
  for(const file of Object.keys(monacoZoomEdits))applyMonacoZoom(file,readFileSync('node_modules/monaco-editor/esm/vs/'+file,'utf8'));
});
