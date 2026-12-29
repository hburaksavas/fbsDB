// Finds TNS aliases by what a person remembers of them: words from the alias, host, service or file name, in any order.
const fileName = source => String(source || '').split(/[\\/]/).at(-1);
export const aliasTarget = alias => `${alias.host || ''}${alias.port ? `:${alias.port}` : ''}${alias.service ? `/${alias.service}` : ''}`;
export const sameAlias = (a, b) => Boolean(a && b) && a.id === b.id && a.source === b.source;

export function filterAliases(aliases, query) {
  // Not the Turkish rules of a Turkish system: DEV_FINANCE has to match "dev_finance".
  const words = String(query || '').toLowerCase().split(/\s+/).filter(Boolean);
  if (!words.length) return aliases;
  const ranked = [[], [], []];
  for (const alias of aliases) {
    const id = String(alias.id).toLowerCase(), text = `${id} ${aliasTarget(alias)} ${fileName(alias.source)}`.toLowerCase();
    if (words.every(word => text.includes(word))) ranked[id.startsWith(words[0]) ? 0 : words.every(word => id.includes(word)) ? 1 : 2].push(alias);
  }
  return ranked.flat();
}
