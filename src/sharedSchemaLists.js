// Tabs on the same connection and Oracle user show the same object list. They share one copy of it for as long as a tab
// holds it, so ten tabs on a database with 80,000 objects do not keep ten of them.
const lists = new Map();

export function sharedSchemaObjects({ objects = [], listKey, listVersion } = {}) {
  if (!listKey || !listVersion) return objects;
  const known = lists.get(listKey), held = known?.version === listVersion && known.objects.deref();
  if (held) return held;
  for (const [key, entry] of lists) if (!entry.objects.deref()) lists.delete(key);
  lists.set(listKey, { version: listVersion, objects: new WeakRef(objects) });
  return objects;
}
