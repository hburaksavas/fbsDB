import {useState} from 'react';
import {aliasTarget,filterAliases} from './tnsAliasFilter.js';
import {RefreshCw,FilePlus2,FileCode2,Search,TriangleAlert} from 'lucide-react';
import {isNativeHost,sendNativeCommand} from './nativeBridge';
export function TnsSourcesSettings({aliases=[]}){
 const [query,setQuery]=useState(''),matches=filterAliases(aliases,query),filtering=Boolean(query.trim());
 const sources=[...new Set(matches.map(alias=>alias.source))];
 return <section className="connection-tns"><header><strong>TNS sources</strong><div><button className="button-secondary" disabled={!isNativeHost} onClick={()=>sendNativeCommand('connection.list')}><RefreshCw size={13}/>Refresh</button><button className="button-secondary" disabled={!isNativeHost} onClick={()=>sendNativeCommand('tns.add')}><FilePlus2 size={13}/>Add TNS file</button></div></header>{aliases.length>0&&<label className="explorer-search"><Search size={13}/><input aria-label="Filter TNS aliases" placeholder="Filter by alias, host or service" value={query} onChange={event=>setQuery(event.target.value)}/></label>}<div className="connection-tns-list">{sources.map(source=><details key={source} open><summary title={source}><FileCode2 size={14}/><span>{source.split(/[\\/]/).at(-1)}<small>{source}</small></span><b>{matches.filter(alias=>alias.source===source).length}</b></summary><table><thead><tr><th>Alias</th><th>Target</th></tr></thead><tbody>{matches.filter(alias=>alias.source===source).map(alias=><tr key={alias.id}><td>{alias.id}{alias.duplicate&&<TriangleAlert size={12} aria-label="Duplicate alias"/>}</td><td>{aliasTarget(alias)}</td></tr>)}</tbody></table></details>)}{!sources.length&&<p className="connection-manager-hint">{filtering?'No alias matches this filter.':'No TNS sources'}</p>}</div></section>;
}
