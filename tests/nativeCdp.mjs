import assert from 'node:assert/strict';

// A fixture replaces parts of the Java host's page object. That object is created by a script of the page itself, so the
// fixture runs at the moment it is assigned, before the workbench reads it.
export const onHostReady = source => `(()=>{let host;Object.defineProperty(window,'fbsdbJavaHost',{configurable:true,get:()=>host,set(value){host=value;${source}}})})()`;

// match picks one window's page when several application windows are open.
export async function connectNativePage(endpoint, timeoutMs = 45000, match = () => true, urlPrefix = 'http://127.0.0.1:') {
  const deadline = Date.now() + timeoutMs;
  let target;
  while (Date.now() < deadline) {
    try {
      const targets = await (await fetch(`${endpoint}/json/list`, { signal: AbortSignal.timeout(2000) })).json();
      target = targets.find(item => item.type === 'page' && item.url.startsWith(urlPrefix) && match(item.url));
      if (target) break;
    } catch { /* The isolated host may still be starting. */ }
    await new Promise(resolve => setTimeout(resolve, 100));
  }
  assert.ok(target, 'The isolated native page did not start.');
  const socket = new WebSocket(target.webSocketDebuggerUrl), pending = new Map();
  let sequence = 0;
  await new Promise((resolve, reject) => { socket.addEventListener('open', resolve, { once: true }); socket.addEventListener('error', reject, { once: true }); });
  socket.addEventListener('message', event => {
    const message = JSON.parse(event.data);
    if (!message.id) return;
    const request = pending.get(message.id); pending.delete(message.id);
    if (request) { clearTimeout(request.timer); message.error ? request.reject(new Error(message.error.message)) : request.resolve(message.result); }
  });
  socket.addEventListener('close', () => {
    for (const request of pending.values()) { clearTimeout(request.timer); request.reject(new Error('Native debugger disconnected.')); }
    pending.clear();
  });
  const api = {
    call(method, params = {}) {
      return new Promise((resolve, reject) => {
        const id = ++sequence;
        const timer = setTimeout(() => { pending.delete(id); reject(new Error(`Debugger timeout: ${method} ${String(params.expression ?? '').slice(0, 240)}`)); }, 15000);
        pending.set(id, { resolve, reject, timer });
        socket.send(JSON.stringify({ id, method, params }));
      });
    },
    async evaluate(expression) {
      const result = await api.call('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
      if (result.exceptionDetails) throw new Error(result.exceptionDetails.exception?.description || result.exceptionDetails.text);
      return result.result?.value;
    },
    async until(expression, label = expression, timeout = 15000) {
      const end = Date.now() + timeout;
      while (Date.now() < end) {
        const error = await api.evaluate(`document.querySelector('.application-error pre')?.textContent`);
        assert.ok(!error, error);
        if (await api.evaluate(`Boolean(${expression})`)) return;
        await new Promise(resolve => setTimeout(resolve, 100));
      }
      throw new Error(`Timed out: ${label}`);
    },
    async click(selector) {
      assert.ok(await api.evaluate(`(() => { const element = document.querySelector(${JSON.stringify(selector)}); if (!element || element.disabled) return false; element.focus(); element.click(); return true; })()`), `Missing/enabled control: ${selector}`);
      await api.frame();
    },
    // Runs a command by its palette label: Ctrl+P, type the label, Enter.
    async paletteCommand(label) {
      await api.key('p', 2); await api.until(`document.querySelector('.ide-command-palette')`, 'Command palette');
      await api.evaluate(`(()=>{const input=document.querySelector('.ide-command-palette input');Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(input,${JSON.stringify(label)});input.dispatchEvent(new Event('input',{bubbles:true}));input.focus()})()`);
      await api.until(`document.querySelector('.ide-palette-results [role="option"] b')?.textContent===${JSON.stringify(label)}`, `Palette command: ${label}`);
      await api.key('Enter');
    },
    async textClick(selector, text) {
      assert.ok(await api.evaluate(`(() => { const element = [...document.querySelectorAll(${JSON.stringify(selector)})].find(element => element.textContent.trim() === ${JSON.stringify(text)}); if (!element || element.disabled) return false; element.focus(); element.click(); return true; })()`), `Missing/enabled control: ${text}`);
      await api.frame();
    },
    // A hidden window can stop animation frames, so waiting for a frame must not depend on one arriving.
    frame: () => api.evaluate('new Promise(resolve => { setTimeout(resolve, 250); requestAnimationFrame(() => requestAnimationFrame(resolve)); })'),
    async key(key, modifiers = 0) {
      const code = /^[a-z]$/i.test(key) ? `Key${key.toUpperCase()}` : key;
      const windowsVirtualKeyCode = { Shift:16,Control:17,Alt:18,Meta:91,Enter: 13, Escape: 27, Tab: 9,Home:36,End:35,PageUp:33,PageDown:34,ArrowLeft:37,ArrowUp:38,ArrowRight:39,ArrowDown:40 }[key] || (/^F\d+$/.test(key)?111+Number(key.slice(1)):key.toUpperCase().charCodeAt(0));
      await api.call('Input.dispatchKeyEvent', { type: 'keyDown', key, code, text:key==='Enter'?'\r':undefined, windowsVirtualKeyCode, modifiers });
      await api.call('Input.dispatchKeyEvent', { type: 'keyUp', key, code, windowsVirtualKeyCode, modifiers });
      await api.frame();
    },
    close() { socket.close(); },
  };
  await api.call('Page.enable'); await api.call('Runtime.enable');
  // Suites run side by side and Windows gives focus to one window only. Each page behaves as the focused one, as it would alone.
  await api.call('Emulation.setFocusEmulationEnabled', { enabled: true });
  // The target can be listed under its address while about:blank is still shown; a reload then would stay there.
  await api.until(`location.href !== 'about:blank' && document.readyState !== 'loading'`, 'Initial navigation', 45000);
  return api;
}
