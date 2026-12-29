(() => {
  const events = new EventTarget();
  const client = crypto.randomUUID();
  const endpoint = new URL('./bridge/' + client, document.baseURI);
  const params = new URL(document.baseURI).searchParams;
  const token = params.get('desktop');
  const windowId = params.get('window');
  if (token && windowId === 'second') window.__fbsdbWindow = {id:'second',label:'Window 2'};
  if (token && /^window-\d+$/.test(windowId)) window.__fbsdbWindow = {id:windowId,label:'Window '+windowId.slice(7)};
  const opened = fetch(endpoint, { method: 'PUT', ...(token ? {headers:{'X-Fbsdb-Window':token}} : {}) }).then(response => response.ok, () => false);
  let expired = false;
  const heartbeat = setInterval(async () => {
    if (expired || !await opened) return;
    try {
      const response = await fetch(endpoint, { method: 'PATCH' });
      if (response.status === 410) expired = true;
    } catch { /* Temporary transport loss is retried by the next heartbeat, never by replaying SQL. */ }
  }, 15000);
  window.fbsdbJavaHost = {
    draftGroup: token ? params.get('draftGroup') : null,
    acceptTransfer(expectedClient, message) {
      return !expired && client === expectedClient && message?.type === 'window.incoming'
        && this.receiveTransfer?.(message) === true;
    },
    addEventListener: events.addEventListener.bind(events),
    removeEventListener: events.removeEventListener.bind(events),
    async postMessage(body) {
      const request = JSON.parse(body);
      if (request.command === 'ui.setZoom') {
        const factor = request.payload?.factor;
        if (Number.isFinite(factor) && factor >= 0.8 && factor <= 1.5) {
          document.documentElement.style.zoom = String(factor);
          // Viewport units ignore the zoom; popups divide by this to stay inside the window.
          document.documentElement.style.setProperty('--interface-zoom', String(factor));
          window.dispatchEvent(new Event('resize'));
        }
      }
      let completedSteps = 0, failedSteps = 0;
      try {
        if (!await opened) throw new Error('Could not start a Java host session.');
        if (expired) throw new Error('Java host session expired. Reload and reconnect; previous operation outcomes may be unconfirmed.');
        const response = await fetch(endpoint, {
          method: 'POST', headers: { 'Content-Type': 'application/json', Accept: 'application/x-ndjson' }, body
        });
        if (response.status === 410) expired = true;
        if (!response.ok) throw new Error(expired ? 'Java host session expired. Reload and reconnect; previous operation outcomes may be unconfirmed.' : 'Java host returned HTTP ' + response.status + '. Operation outcome could not be confirmed.');
        const publish = data => {
          if (request.command === 'script.execute' && data.type === 'script.step' && ['Succeeded','Failed','Cancelled'].includes(data.status)) {
            completedSteps++; if (data.status === 'Failed') failedSteps++;
          }
          events.dispatchEvent(new MessageEvent('message', { data }));
        };
        if (response.headers?.get('content-type')?.startsWith('application/x-ndjson')) {
          const reader = response.body.getReader(), decoder = new TextDecoder();
          let pending = '', parts = [], ended = false;
          try {
            while (true) {
              const { value, done } = await reader.read();
              const text = done ? decoder.decode() : decoder.decode(value, { stream: true });
              // A large object list is one line in hundreds of chunks: join them once, when the line is complete.
              parts.push(text);
              if (!done && !text.includes('\n')) continue;
              pending += parts.join(''); parts = [];
              let newline;
              while ((newline = pending.indexOf('\n')) >= 0) {
                const line = pending.slice(0, newline); pending = pending.slice(newline + 1);
                if (line.trim()) {
                  if (ended) throw new Error('Java host sent a reply after completion.');
                  const packet = JSON.parse(line);
                  if (packet.end === true) ended = true;
                  if (packet.data !== undefined) publish(packet.data);
                  else if (!ended) throw new Error('Java host sent an invalid stream frame.');
                }
              }
              if (ended) { if (pending.trim()) throw new Error('Java host sent data after completion.'); await reader.cancel().catch(() => {}); break; }
              if (done) throw new Error('Java host reply ended before its final frame.');
            }
          } finally { reader.releaseLock(); }
        } else for (const data of await response.json()) publish(data);
      } catch (error) {
        events.dispatchEvent(new MessageEvent('message', { data: {
          type: request.command === 'result.export' ? 'result.exportComplete' : 'host.error', requestId: request.id, tabId: request.tabId,
          message: 'Java host operation outcome could not be confirmed. ' + error.message,
          ...(request.command === 'result.export' ? { success: false, consumed: true, resultId: request.payload?.resultId } : {}),
          ...(expired ? { connected: false, transactionPending: false } : {})
        }}));
        if (request.command === 'script.execute') events.dispatchEvent(new MessageEvent('message', { data: {
          type: 'script.completed', requestId: request.id, tabId: request.tabId,
          completed: completedSteps, failed: failedSteps, cancelled: true,
          transactionPending: !expired
        }}));
      }
    }
  };
  if (token) window.addEventListener('fbsdb-close-requested', () => {
    events.dispatchEvent(new MessageEvent('message', {data:{type:'window.closeRequested'}}));
  });
  if (token) window.addEventListener('fbsdb-windows-changed', () => {
    window.fbsdbJavaHost.postMessage(JSON.stringify({type:'command',id:crypto.randomUUID(),tabId:'window',command:'window.state',payload:{}}));
  });
  window.addEventListener('pagehide', event => {
    if (!event.persisted) {
      clearInterval(heartbeat);
      opened.then(ok => ok && fetch(endpoint, { method: 'DELETE', keepalive: true })).catch(() => {});
    }
  });
})();
