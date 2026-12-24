// Compares two schema snapshots and writes the SQL that makes the target like the source. The result is only ever a draft.
import {quoteName as q} from './databaseToolsModel.js';

const byName=items=>new Map((items||[]).map(item=>[item.name,item]));
const list=columns=>`(${columns.map(q).join(', ')})`;
const same=(a,b)=>JSON.stringify(a)===JSON.stringify(b);
const plain=text=>text==null?null:String(text).replace(/\s+/g,' ').trim();

export function compareSchemas(source,target) {
  // References to the own schema count as the same place on both sides.
  const place=(snapshot,owner)=>owner===snapshot.owner?'':owner;
  const constraintShape=(snapshot,item)=>[item.type,item.columns,plain(item.condition),place(snapshot,item.refOwner)??null,item.refTable??null,item.refColumns,item.type==='R'?item.deleteRule:null,item.enabled];
  const indexShape=item=>[item.unique,item.type,item.columns.map(plain),item.visible];
  const items=[];
  const pair=(kind,left,right,differ,name=item=>item.name)=>{
    for(const [key,a] of left){const b=right.get(key);if(!b)items.push({kind,name:name(a),status:'missing',source:a,changes:[]});else{const changes=differ(a,b);items.push({kind,name:name(a),status:changes.length?'changed':'same',source:a,target:b,changes})}}
    for(const [key,b] of right)if(!left.has(key))items.push({kind,name:name(b),status:'extra',target:b,changes:[]});
  };
  pair('TABLE',byName(source.tables),byName(target.tables),(a,b)=>tableChanges(a,b,{source,target,constraintShape,indexShape}));
  const hash=(a,b)=>a.hash===b.hash&&(!a.columns||same(a.columns,b.columns))?[]:[{what:'text',text:'The definition differs.'}];
  pair('VIEW',byName(source.views),byName(target.views),hash);
  const sequence=['increment','min','max','cycle','order','cache'];
  pair('SEQUENCE',byName(source.sequences),byName(target.sequences),(a,b)=>sequence.filter(key=>a[key]!==b[key]).map(key=>({what:key,text:`${key}: ${b[key]} → ${a[key]}`})));
  const synonym=(snapshot,item)=>[place(snapshot,item.targetOwner),item.targetName,item.dbLink??null];
  pair('SYNONYM',byName(source.synonyms),byName(target.synonyms),(a,b)=>same(synonym(source,a),synonym(target,b))?[]:[{what:'target',text:`target: ${b.targetOwner}.${b.targetName} → ${a.targetOwner}.${a.targetName}`}]);
  const sources=snapshot=>new Map((snapshot.sources||[]).map(item=>[`${item.type}\n${item.name}`,item]));
  const left=sources(source),right=sources(target);
  for(const type of ['TYPE','TYPE BODY','FUNCTION','PROCEDURE','PACKAGE','PACKAGE BODY','TRIGGER']){const only=map=>new Map([...map].filter(([,item])=>item.type===type));pair(type,only(left),only(right),hash)}
  return items;
}

function tableChanges(a,b,{source,target,constraintShape,indexShape}) {
  const changes=[],left=byName(a.columns),right=byName(b.columns);
  for(const [name,column] of left){
    const old=right.get(name);if(!old){changes.push({what:'addColumn',column,text:`column ${name} is missing`});continue}
    if(column.virtual||old.virtual||column.identity||old.identity){
      const shape=item=>[item.type,plain(item.default),item.virtual,item.identity,item.nullable];
      if(!same(shape(column),shape(old)))changes.push({what:'manual',text:`column ${name}: the generated column differs`});
      continue;
    }
    if(column.type!==old.type)changes.push({what:'type',column,old,text:`column ${name}: ${old.type} → ${column.type}`});
    if(plain(column.default)!==plain(old.default)||column.defaultOnNull!==old.defaultOnNull)changes.push({what:'default',column,old,text:`column ${name}: default ${plain(old.default)??'none'} → ${plain(column.default)??'none'}`});
    if(column.nullable!==old.nullable)changes.push({what:'nullable',column,text:`column ${name}: ${column.nullable?'allows NULL':'NOT NULL'}`});
    if((column.comment||'')!==(old.comment||''))changes.push({what:'comment',column,text:`column ${name}: comment`});
  }
  for(const [name,column] of right)if(!left.has(name))changes.push({what:'dropColumn',column,text:`column ${name} exists only in the target`});
  if((a.comment||'')!==(b.comment||''))changes.push({what:'tableComment',text:'table comment'});
  if((a.temporary||null)!==(b.temporary||null)||a.partitioned!==b.partitioned)changes.push({what:'manual',text:'the table organization differs (temporary or partitioned)'});
  // Generated names differ between schemas, so such a constraint is known by what it does.
  const constraints=(snapshot,table)=>new Map(table.constraints.map(item=>[item.generated?'shape:'+JSON.stringify(constraintShape(snapshot,item)):'name:'+item.name,item]));
  diff(constraints(source,a),constraints(target,b),(x,y)=>same(constraintShape(source,x),constraintShape(target,y)),'Constraint',item=>`${constraintKind(item)} ${item.generated?list(item.columns):item.name}`,changes);
  diff(byName(a.indexes),byName(b.indexes),(x,y)=>same(indexShape(x),indexShape(y)),'Index',item=>`index ${item.name}`,changes);
  return changes;
}
function diff(left,right,equal,what,label,changes) {
  for(const [key,item] of left){const old=right.get(key);if(!old)changes.push({what:'add'+what,item,text:`${label(item)} is missing`});else if(!equal(item,old))changes.push({what:'replace'+what,item,old,text:`${label(item)} differs`})}
  for(const [key,item] of right)if(!left.has(key))changes.push({what:'drop'+what,item,text:`${label(item)} exists only in the target`});
}
const constraintKind=item=>({P:'primary key',U:'unique key',R:'foreign key',C:'check'})[item.type];

export function columnSql(column) {
  const parts=[q(column.name),column.type];
  if(column.virtual)return `${q(column.name)} ${column.type} GENERATED ALWAYS AS (${column.default}) VIRTUAL`;
  if(column.identity)parts.push(`GENERATED ${column.identity} AS IDENTITY`);
  else if(column.default!=null)parts.push(`DEFAULT ${column.defaultOnNull?'ON NULL ':''}${column.default}`);
  if(!column.nullable&&!column.identity&&!column.defaultOnNull)parts.push('NOT NULL');
  return parts.join(' ');
}
const literal=value=>`'${String(value??'').replaceAll("'","''")}'`;
const comment=text=>text.split('\n').map(line=>line?`-- ${line}`:'--').join('\n');

// sourceTexts: Map from "TYPE\nNAME" to the PL/SQL text read from the source schema.
export function syncScript(items,source,target,sourceTexts=new Map()) {
  const owner=q(target.owner),name=item=>`${owner}.${q(item)}`,early=[],main=[],late=[],risky=[],notes=[];
  const mapped=other=>other===source.owner?target.owner:other;
  const constraintSql=item=>{
    const named=item.generated?'':`CONSTRAINT ${q(item.name)} `,state=item.enabled?'':' DISABLE';
    if(item.type==='C')return `${named}CHECK (${item.condition})${state}`;
    if(item.type==='R')return `${named}FOREIGN KEY ${list(item.columns)} REFERENCES ${q(mapped(item.refOwner))}.${q(item.refTable)} ${list(item.refColumns)}${item.deleteRule&&item.deleteRule!=='NO ACTION'?` ON DELETE ${item.deleteRule}`:''}${state}`;
    return `${named}${item.type==='P'?'PRIMARY KEY':'UNIQUE'} ${list(item.columns)}${state}`;
  };
  const indexSql=(table,item)=>{
    if(!/^(FUNCTION-BASED )?(NORMAL|BITMAP)(\/REV)?$/.test(item.type)){notes.push(`Index ${item.name} on ${table} has the type ${item.type}; create it by hand.`);return null}
    return `CREATE ${item.unique?'UNIQUE ':/BITMAP/.test(item.type)?'BITMAP ':''}INDEX ${name(item.name)} ON ${name(table)} (${item.columns.join(', ')})${/\/REV$/.test(item.type)?' REVERSE':''}${item.visible?'':' INVISIBLE'};`;
  };
  const push=(target,sql)=>{if(sql)target.push(sql)};
  const createTable=table=>{
    const inline=table.constraints.filter(item=>item.type!=='R');
    push(early,`CREATE ${table.temporary?'GLOBAL TEMPORARY ':''}TABLE ${name(table.name)} (\n  ${[...table.columns.map(columnSql),...inline.map(constraintSql)].join(',\n  ')}\n)${table.temporary?` ON COMMIT ${/SESSION/.test(table.temporary)?'PRESERVE':'DELETE'} ROWS`:''};`);
    if(table.partitioned)notes.push(`Table ${table.name} is partitioned in the source; the draft creates it without partitions.`);
    if(table.comment)early.push(`COMMENT ON TABLE ${name(table.name)} IS ${literal(table.comment)};`);
    for(const column of table.columns)if(column.comment)early.push(`COMMENT ON COLUMN ${name(table.name)}.${q(column.name)} IS ${literal(column.comment)};`);
    for(const index of table.indexes)push(main,indexSql(table.name,index));
    for(const item of table.constraints)if(item.type==='R')late.push(`ALTER TABLE ${name(table.name)} ADD ${constraintSql(item)};`);
  };
  const alterTable=item=>{
    const table=item.name,alter=`ALTER TABLE ${name(table)}`;
    for(const change of item.changes){
      const {column}=change,part=change.item;
      if(change.what==='addColumn'){early.push(`${alter} ADD (${columnSql(column)});`);if(!column.nullable&&column.default==null&&!column.identity)notes.push(`${table}.${column.name} is NOT NULL without a default: adding it fails while the table has rows.`)}
      else if(change.what==='type'){early.push(`${alter} MODIFY (${q(column.name)} ${column.type});`);notes.push(`${table}.${column.name} changes from ${change.old.type} to ${column.type}: this fails when stored values do not fit.`)}
      else if(change.what==='default')early.push(`${alter} MODIFY (${q(column.name)} DEFAULT ${column.default==null?'NULL':`${column.defaultOnNull?'ON NULL ':''}${column.default}`});`);
      else if(change.what==='nullable')early.push(`${alter} MODIFY (${q(column.name)} ${column.nullable?'NULL':'NOT NULL'});`);
      else if(change.what==='comment')early.push(`COMMENT ON COLUMN ${name(table)}.${q(column.name)} IS ${literal(column.comment)};`);
      else if(change.what==='tableComment')early.push(`COMMENT ON TABLE ${name(table)} IS ${literal(item.source.comment)};`);
      else if(change.what==='dropColumn')risky.push(`${alter} DROP COLUMN ${q(column.name)};`);
      else if(change.what==='manual')notes.push(`${table}: ${change.text}. Change it by hand.`);
      else if(change.what==='addConstraint')(part.type==='R'?late:main).push(`${alter} ADD ${constraintSql(part)};`);
      else if(change.what==='replaceConstraint'){early.push(`${alter} DROP CONSTRAINT ${q(change.old.name)};`);(part.type==='R'?late:main).push(`${alter} ADD ${constraintSql(part)};`)}
      else if(change.what==='dropConstraint')risky.push(`${alter} DROP CONSTRAINT ${q(part.name)};`);
      else if(change.what==='addIndex')push(main,indexSql(table,part));
      else if(change.what==='replaceIndex'){const sql=indexSql(table,part);if(sql)main.push(`DROP INDEX ${name(change.old.name)};`,sql)}
      else if(change.what==='dropIndex')risky.push(`DROP INDEX ${name(part.name)};`);
    }
  };
  const code=[];
  for(const item of items){
    if(item.status==='same')continue;
    if(item.status==='extra'){
      const base=item.kind.replace(' BODY','');
      if(item.kind.endsWith(' BODY')&&items.some(other=>other.kind===base&&other.name===item.name&&other.status==='extra'))continue;
      risky.push(`DROP ${item.kind} ${name(item.name)};`);continue;
    }
    const wanted=item.source;
    if(item.kind==='TABLE'){if(item.status==='missing')createTable(wanted);else alterTable(item)}
    else if(item.kind==='SEQUENCE'){
      const options=`INCREMENT BY ${wanted.increment} MINVALUE ${wanted.min} MAXVALUE ${wanted.max} ${wanted.cycle?'CYCLE':'NOCYCLE'} ${wanted.cache?`CACHE ${wanted.cache}`:'NOCACHE'} ${wanted.order?'ORDER':'NOORDER'}`;
      early.unshift(`${item.status==='missing'?'CREATE':'ALTER'} SEQUENCE ${name(item.name)} ${options};`);
    }
    else if(item.kind==='SYNONYM')main.push(`CREATE OR REPLACE SYNONYM ${name(item.name)} FOR ${wanted.targetOwner?`${q(mapped(wanted.targetOwner))}.`:''}${q(wanted.targetName)}${wanted.dbLink?`@${wanted.dbLink}`:''};`);
    else if(item.kind==='VIEW')code.push(`CREATE OR REPLACE FORCE VIEW ${name(item.name)} ${wanted.columns?.length?`${list(wanted.columns)} `:''}AS\n${wanted.text};`);
    else {
      const text=sourceTexts.get(`${item.kind}\n${item.name}`);
      if(!text){notes.push(`The source of ${item.kind} ${item.name} could not be read.`);continue}
      code.push(`${sourceCreate(text,item.kind,target.owner,item.name)}\n/`);
      if(mentions(text,source.owner,target.owner))notes.push(`${item.kind} ${item.name} names the schema ${source.owner} in its text; check it.`);
    }
    if(item.kind==='VIEW'&&mentions(` AS ${wanted.text}`,source.owner,target.owner))notes.push(`VIEW ${item.name} names the schema ${source.owner} in its text; check it.`);
  }
  const section=(title,statements)=>statements.length?`-- ${title}\n${statements.join('\n\n')}\n`:'';
  return [`-- Changes ${target.owner} to match ${source.owner}.\n-- Draft: nothing has been executed. Read it before you run it.`,
    notes.length?comment(`Check first:\n${notes.map(note=>`  * ${note}`).join('\n')}`):'',
    section('Sequences, tables and columns',early),section('Constraints, indexes and synonyms',main),section('Foreign keys',late),section('Views and PL/SQL',code),
    risky.length?`-- Only in ${target.owner}. Remove the comment marks to drop them; dropped data cannot be restored by this script.\n${risky.map(comment).join('\n')}\n`:''].filter(Boolean).join('\n\n');
}
function mentions(text,owner,target){return owner!==target&&new RegExp(`(?<![\\w$#"])"?${owner.replace(/[.*+?^${}()|[\]\\]/g,'\\$&')}"?\\s*\\.`,'i').test(text.slice(Math.max(0,text.search(/\s(?:IS|AS|RETURN|BEFORE|AFTER|\()/i))))}
// ALL_SOURCE keeps the text from the type name on. The object name gets the target schema in front, replacing any earlier one.
export function sourceCreate(text,kind,owner,name) {
  const part='(?:"[^"]+"|[\\p{L}][\\p{L}\\p{N}_$#]*)',head=new RegExp(`^\\s*(?:(?:NON)?EDITIONABLE\\s+)?${kind.replace(' ','\\s+')}\\s+(?:${part}\\s*\\.\\s*)?${part}`,'iu');
  return `CREATE OR REPLACE ${text.replace(head,()=>`${kind} ${q(owner)}.${q(name)}`).trimEnd()}`;
}
