// Where unsaved SQL is kept between launches.
import { draftSnapshot, parseDraftSnapshot } from './draftRecovery.js';

export const draftKey = 'fbsdb.sqlDrafts';

// Up to 0.7.1 a tab could be moved to another window, and each window saved its unsaved SQL under
// its own key. What such a window left behind joins the recovery offer once, without duplicates.
export function collectDrafts(storage) {
  const main = draftKey;
  const keys = [main];
  for (let index = 0; index < storage.length; index++) {
    const key = storage.key(index);
    if (!key?.startsWith(main+'.')) continue;
    keys.push(key);
  }
  const files = new Map(), consumed = new Map();
  let activeTabId = null, savedAt = 0;
  for (const key of keys) {
    const raw = storage.getItem(key);
    let data; try { data = JSON.parse(raw); } catch { continue; }
    if (data?.version !== 1 || !Array.isArray(data.files)) continue;
    const time = Number.isFinite(data.savedAt) ? data.savedAt : 0;
    let valid = true;
    for (const file of data.files) {
      if (typeof file?.id !== 'string' || typeof file.name !== 'string' || typeof file.content !== 'string') {
        valid = false; continue;
      }
      if (key !== main && !file.dirty && !file.path && !file.content.trim()) continue;
      const previous = files.get(file.id);
      if (!previous || time > previous.time || (time === previous.time && file.dirty && !previous.file.dirty))
        files.set(file.id, {file,time});
    }
    if (key !== main && valid) consumed.set(key,raw);
    activeTabId ??= data.activeTabId;
    savedAt = Math.max(savedAt,time);
  }
  if (!consumed.size) return parseDraftSnapshot(storage.getItem(main));
  const merged = JSON.stringify(draftSnapshot([...files.values()].map(entry=>entry.file),activeTabId,null,savedAt));
  // A quota failure must leave the source snapshots recoverable on the next launch.
  try {
    storage.setItem(main,merged);
    for (const [key,raw] of consumed) if (storage.getItem(key) === raw) storage.removeItem(key);
  } catch {
    // Still offer all readable drafts in memory.
  }
  return parseDraftSnapshot(merged);
}
