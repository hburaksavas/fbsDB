// Monaco mixes screen pixels (getBoundingClientRect, innerWidth) with style pixels when it places suggestions, hovers,
// parameter hints and quick fixes. With the interface scale, a CSS zoom on the root element, they appear away from the caret.
// This converts those calculations only; mouse handling already accounts for the zoom. Each edit must match exactly once
// or as often as stated, so a Monaco update that changes the code stops the build instead of bringing the fault back.
const zoom = '(document.documentElement.currentCSSZoom||1)';
const helpers = `
const __fbsBox=r=>{const z=${zoom};return {left:r.left/z,top:r.top/z,right:r.right/z,bottom:r.bottom/z,width:r.width/z,height:r.height/z}};
const __fbsArea=a=>{const z=${zoom};return {width:a.width/z,height:a.height/z}};
`;
const position = [/(?<!function )getDomNodePagePosition\((this\.\w+(?:\.domNode|\.getDomNode\(\))|editorDomNode)\)/g, '__fbsBox(getDomNodePagePosition($1))'];
const area = [/getClientArea\(((?:this\.[\w.]+(?:\(\))?\.|editorDomNode\.)?(?:ownerDocument|elDocument)\.body|elDocument\.body)\)/g, '__fbsArea(getClientArea($1))'];
const rect = [/(\w+)\.getBoundingClientRect\(\)/g, '__fbsBox($1.getBoundingClientRect())'];

export const monacoZoomEdits = {
  'editor/browser/viewParts/contentWidgets/contentWidgets.js': [[...position, 1], [...area, 1], [...rect, 1]],
  'editor/browser/viewParts/overlayWidgets/overlayWidgets.js': [[...position, 1]],
  'editor/contrib/hover/browser/resizableContentWidget.js': [[...position, 2], [...area, 1]],
  'editor/contrib/hover/browser/contentHoverWidget.js': [[...area, 1]],
  'editor/contrib/hover/browser/glyphHoverWidget.js': [[...position, 1]],
  'editor/contrib/rename/browser/renameWidget.js': [[...position, 1], [...area, 1]],
  'editor/contrib/suggest/browser/suggestWidget.js': [[...position, 1], [...area, 1]],
  'editor/contrib/suggest/browser/suggestWidgetDetails.js': [[...area, 1], [...rect, 2]],
  'editor/contrib/codeAction/browser/codeActionController.js': [
    [/editorCoords\.left \+ cursorCoords\.left/g, `editorCoords.left + cursorCoords.left * ${zoom}`, 1],
    [/editorCoords\.top \+ cursorCoords\.top \+ cursorCoords\.height/g, `editorCoords.top + (cursorCoords.top + cursorCoords.height) * ${zoom}`, 1],
  ],
  'base/browser/ui/contextview/contextview.js': [
    [/getTotal(Width|Height)\(this\.view\)/g, `getTotal$1(this.view) * ${zoom}`, 2],
    [/\$\{(top|left) - \((this\.useFixedPosition \? [^:]+ : containerPosition\.\w+)\) \+/g, `\${($1 - ($2)) / ${zoom} +`, 2],
  ],
  'platform/hover/browser/hoverWidget.js': [
    [/getDomNodeZoomLevel\(e\)/g, `getDomNodeZoomLevel(e) / ${zoom}`, 1],
    [/this\._targetWindow\.innerHeight/g, `(this._targetWindow.innerHeight / ${zoom})`, 4],
  ],
};

export function applyMonacoZoom(file, code) {
  let result = code;
  for (const [pattern, replacement, count] of monacoZoomEdits[file]) {
    const found = result.match(pattern)?.length || 0;
    if (found !== count) throw new Error(`Monaco's ${file} changed: ${pattern} matched ${found} times instead of ${count}. Review popup placement at an interface scale other than 100%.`);
    result = result.replace(pattern, replacement);
  }
  return result + helpers;
}

export function monacoInterfaceZoom() {
  const seen = new Set(), files = Object.keys(monacoZoomEdits);
  return {
    name: 'fbsdb-monaco-interface-zoom',
    apply: 'build',
    transform(code, id) {
      const path = id.replace(/\\/g, '/').split('?')[0], file = files.find(name => path.endsWith(`/monaco-editor/esm/vs/${name}`));
      if (!file) return null;
      seen.add(file);
      return { code: applyMonacoZoom(file, code), map: null };
    },
    buildEnd(error) {
      const missing = files.filter(file => !seen.has(file));
      if (!error && missing.length) this.error(`Monaco files were not found for popup placement: ${missing.join(', ')}`);
    },
  };
}
