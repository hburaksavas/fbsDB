// Monaco 0.55.1 carries its own copy of DOMPurify 3.2.7, which has known faults. Hovers and other Markdown go through the
// current release instead. Remove this when Monaco ships a fixed copy; the build stops if the file it replaces is gone.
export function monacoDompurify() {
  let replaced = false;
  return {
    name: 'fbsdb-monaco-dompurify',
    enforce: 'pre',
    transform(code, id) {
      if (!id.replace(/\\/g, '/').split('?')[0].endsWith('/monaco-editor/esm/vs/base/browser/dompurify/dompurify.js')) return null;
      replaced = true;
      return { code: "export { default } from 'dompurify';", map: null };
    },
    buildEnd(error) { if (!error && this.meta?.watchMode === false && !replaced) this.error("Monaco's bundled DOMPurify was not found, so it was not replaced."); },
  };
}
