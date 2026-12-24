// Finds code that runs but probably does not do what was meant. Each check prefers silence to a false alarm; none of them asks Oracle.
const upper=token=>token&&!token.quoted&&token.kind==='identifier'?token.value.toUpperCase():token?.value;
const starts=new Set([undefined,';','/','BEGIN','THEN','ELSE','LOOP']);
const notVariables=new Set(['PROCEDURE','FUNCTION','CURSOR','TYPE','SUBTYPE','PRAGMA','BEGIN','END','FORWARD','LANGUAGE','EXTERNAL','NULL','NOT','SELECT','WITH','NEW','OLD']);

export function inspectOracle(source,allTokens) {
  const found=[],add=(token,message)=>found.push({token,message}),tokens=allTokens.filter(token=>token.kind!=='comment'),word=index=>tokens[index]?.kind==='string'?undefined:upper(tokens[index]);
  const statementEnd=index=>{let end=index;while(end<tokens.length&&!(tokens[end].value===';'&&tokens[end].kind==='symbol'))end++;return end};
  for(let at=0;at<tokens.length;at++){
    const token=tokens[at],value=word(at);
    if((value==='UPDATE'||value==='DELETE')&&token.kind==='identifier'&&!token.quoted&&starts.has(at?word(at-1)??'text':undefined)&&tokens[at+1]?.kind==='identifier'&&!(value==='UPDATE'&&word(at+1)==='SET')){
      const end=statementEnd(at),words=[];for(let i=at;i<end;i++)if(tokens[i].depth===token.depth)words.push(word(i));
      if(!words.includes('WHERE')&&(value==='DELETE'||words.includes('SET'))&&!words.includes('/'))add(token,`This ${value} has no WHERE clause and changes every row of the table.`);
    }
    if(value==='WHEN'&&word(at+1)==='OTHERS'&&word(at+2)==='THEN'&&word(at+3)==='NULL'&&tokens[at+4]?.value===';'&&['END','WHEN'].includes(word(at+5)))add(tokens[at+1],'WHEN OTHERS THEN NULL hides every error, including ones nobody expected. Log it, raise it again or name the exception.');
    if(value==='NOT'&&word(at+1)==='IN'&&tokens[at+2]?.value==='('&&word(at+3)==='SELECT')add(tokens[at+1],'NOT IN with a subquery returns no rows as soon as the subquery yields one NULL. NOT EXISTS does not have this trap.');
    if(value==='LIKE'&&tokens[at+1]?.kind==='string'&&/^[nN]?'%[^%]/.test(tokens[at+1].value))add(tokens[at+1],'A pattern that begins with % cannot use a normal index range scan; every value is read.');
    if(value==='FROM')commaJoin(tokens,word,at,add);
  }
  unusedVariables(tokens,word,add);
  return found.map(({token,message})=>({start:token.start,end:token.end,message,severity:'warning',source:'SQL inspection'}));
}
// FROM a, b without any WHERE. Table functions, subqueries and laterals are left alone because they may refer to each other.
function commaJoin(tokens,word,at,add) {
  const depth=tokens[at].depth;let select=at-1;
  while(select>=0&&!(tokens[select].depth===depth&&(word(select)==='SELECT'||tokens[select].value===';'))&&tokens[select].depth>=depth)select--;
  if(word(select)!=='SELECT'||tokens[select]?.depth!==depth)return;
  let comma=null;
  for(let i=at+1;i<tokens.length;i++){
    const token=tokens[i];if(token.depth<depth||token.value===';'||token.value===')'&&token.depth===depth)break;
    if(token.value==='('||token.value==='/'||['WHERE','JOIN','LATERAL','APPLY','CONNECT','START','MODEL'].includes(word(i)))return;
    if(['GROUP','ORDER','HAVING','UNION','MINUS','INTERSECT','FETCH','FOR'].includes(word(i)))break;
    if(token.value===',')comma??=token;
  }
  if(comma)add(comma,'These tables are combined without a join condition, so every row of one meets every row of the other.');
}
// A local name that occurs once in the whole text is declared and never used.
function unusedVariables(tokens,word,add) {
  const uses=new Map();for(const token of tokens)if(token.kind==='identifier')uses.set(token.quoted?token.value:token.value.toUpperCase(),(uses.get(token.quoted?token.value:token.value.toUpperCase())||0)+1);
  let header=null;
  for(let at=0;at<tokens.length;at++){
    const value=word(at);
    if(['PROCEDURE','FUNCTION','TRIGGER'].includes(value)&&!['END','DROP','ALTER'].includes(word(at-1)))header=value;
    else if(value==='PACKAGE')header=word(at+1)==='BODY'?value:null;
    else if(value===';')header=null;
    const section=value==='DECLARE'||header&&(value==='IS'||value==='AS');if(!section)continue;
    header=null;
    for(at++;at<tokens.length;){
      const first=tokens[at],name=word(at);if(first.kind!=='identifier'||['BEGIN','END','PROCEDURE','FUNCTION'].includes(name)){at--;break}
      let end=at;while(end<tokens.length&&!(tokens[end].value===';'&&tokens[end].kind==='symbol'))end++;
      if(end===tokens.length)return;
      if(!notVariables.has(name)&&tokens[at+1]?.kind==='identifier'&&uses.get(first.quoted?first.value:name)===1)add(first,`${first.value} is declared but never used.`);
      at=end+1;
    }
  }
}
