import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { aliasTarget, filterAliases, sameAlias } from './tnsAliasFilter.js';

const SHOWN = 200;

// A text field that shows the chosen alias and filters the list while typing. Leaving it without a choice keeps the old one.
export function TnsAliasPicker({ aliases, selected, onSelect }) {
  const id = useId(), list = useRef(null), input = useRef(null);
  const [query, setQuery] = useState(null), [active, setActive] = useState(0);
  const open = query !== null;
  const matches = useMemo(() => open ? filterAliases(aliases, query) : [], [aliases, open, query]);
  const shown = matches.slice(0, SHOWN), current = Math.min(active, shown.length - 1);
  const show = () => { if (open) return; setQuery(''); setActive(Math.max(0, aliases.findIndex(alias => sameAlias(alias, selected)))); };
  const close = () => setQuery(null);
  const choose = alias => { if (!alias) return; if (!sameAlias(alias, selected)) onSelect(alias); close(); };
  // A name typed in full counts as chosen when the field is left.
  const leave = () => { const named = open && query ? aliases.filter(alias => alias.id.toLowerCase() === query.trim().toLowerCase()) : []; if (named.length === 1) choose(named[0]); else close(); };
  // Closed, the whole name is selected, so typing starts a new search instead of adding to it.
  useEffect(() => { if (!open && document.activeElement === input.current) input.current.select(); }, [open, selected]);
  useEffect(() => { if (open) list.current?.scrollIntoView({ block: 'nearest' }); }, [open]);
  useEffect(() => { if (open) list.current?.querySelector('[aria-selected="true"]')?.scrollIntoView({ block: 'nearest' }); }, [open, current, query]);
  const key = event => {
    if (event.key === 'Escape') { if (open) { event.preventDefault(); close(); } return; }
    if (event.key === 'Enter') { if (open) { event.preventDefault(); choose(shown[current]); } return; }
    const step = { ArrowDown: 1, ArrowUp: -1, PageDown: 8, PageUp: -8 }[event.key];
    if (!step) return;
    event.preventDefault();
    if (open) setActive(Math.max(0, Math.min(shown.length - 1, current + step))); else show();
  };
  return <div className="tns-alias-picker">
    <label htmlFor={`${id}-input`}>TNS alias</label>
    <input ref={input} id={`${id}-input`} role="combobox" autoComplete="off" spellCheck={false} aria-expanded={open} aria-controls={open ? `${id}-list` : undefined} aria-autocomplete="list"
      aria-activedescendant={open && shown.length ? `${id}-${current}` : undefined} data-escape-local={open ? '' : undefined}
      placeholder={open && selected ? selected.id : 'Type an alias, host or service'} value={open ? query : selected?.id || ''}
      onClick={show} onChange={event => { setQuery(event.target.value); setActive(0); }} onKeyDown={key} onBlur={leave} onFocus={event => event.target.select()} />
    {open && <div ref={list} className="tns-alias-popup">
      <div id={`${id}-list`} role="listbox" aria-label="TNS aliases">{shown.map((alias, index) =>
        <div key={JSON.stringify([alias.id, alias.source])} id={`${id}-${index}`} role="option" aria-selected={index === current} data-chosen={sameAlias(alias, selected) || undefined} title={alias.source}
          onMouseDown={event => event.preventDefault()} onClick={() => { choose(alias); input.current?.focus(); }}><b>{alias.id}</b><small>{aliasTarget(alias)}{alias.duplicate ? ` · ${alias.source}` : ''}</small></div>)}</div>
      <p role="status">{!aliases.length ? 'No aliases found.' : !matches.length ? `No alias matches “${query}”.` : matches.length > SHOWN ? `First ${SHOWN} of ${matches.length} aliases. Type to narrow them down.` : `${matches.length} of ${aliases.length} aliases`}</p>
    </div>}
  </div>;
}
