// Window attention only fires for runs that reach the threshold; "unfocused" waits for the user to be elsewhere.
export function postExecutionActions({ elapsedMs = 0, focused = true, attention = 'off', thresholdSeconds = 10 } = {}) {
  const long = elapsedMs >= Math.max(0, thresholdSeconds) * 1000;
  const wants = mode => long && (mode === 'always' || (mode === 'unfocused' && !focused));
  return { attention: wants(attention) };
}

// Running queries have no meaningful percentage, so the taskbar only shows indeterminate or a failure left unseen.
export function taskbarProgressState({ running = false, failedUnseen = false } = {}) {
  return running ? 'indeterminate' : failedUnseen ? 'error' : 'none';
}

export function formatElapsed(ms) {
  const total = Math.max(0, Math.round(ms / 1000));
  if (total < 60) return `${total} s`;
  const minutes = Math.floor(total / 60), seconds = total % 60;
  return minutes < 60 ? `${minutes} min ${seconds} s` : `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}
