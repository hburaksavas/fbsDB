package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

/** Conservative provenance fallback for JDBC drivers that omit base-table metadata. */
final class ResultSources {
    private record Token(String text,int depth,boolean identifier,boolean quoted,int start,int end){}
    private static List<Token> tokens(String sql) {
        var result=new ArrayList<Token>();int depth=0;
        for(int i=0;i<sql.length();) {
            int tokenStart=i;char c=sql.charAt(i);if(Character.isWhitespace(c)){i++;continue;}
            if(sql.startsWith("--",i)){int end=sql.indexOf('\n',i);i=end<0?sql.length():end+1;continue;}
            if(sql.startsWith("/*",i)){int end=sql.indexOf("*/",i+2);if(end<0)return List.of();i=end+2;continue;}
            int q=(c=='q'||c=='Q')&&i+1<sql.length()&&sql.charAt(i+1)=='\''?2:(c=='n'||c=='N')&&i+2<sql.length()&&(sql.charAt(i+1)=='q'||sql.charAt(i+1)=='Q')&&sql.charAt(i+2)=='\''?3:0;
            if(q!=0){int at=i+q;if(at>=sql.length())return List.of();char close=switch(sql.charAt(at)){case '['->']';case '{'->'}';case '('->')';case '<'->'>';default->sql.charAt(at);};int end=sql.indexOf(close+"'",at+1);if(end<0)return List.of();result.add(new Token("?",depth,false,false,tokenStart,end+2));i=end+2;continue;}
            if(c=='"'){var name=new StringBuilder();i++;boolean closed=false;while(i<sql.length()){char ch=sql.charAt(i++);if(ch=='"'){if(i<sql.length()&&sql.charAt(i)=='"'){name.append('"');i++;}else{closed=true;break;}}else name.append(ch);}if(!closed)return List.of();result.add(new Token(name.toString(),depth,true,true,tokenStart,i));continue;}
            if(c=='\''){i++;boolean closed=false;while(i<sql.length()){if(sql.charAt(i++)!='\'')continue;if(i<sql.length()&&sql.charAt(i)=='\''){i++;continue;}closed=true;break;}if(!closed)return List.of();result.add(new Token("?",depth,false,false,tokenStart,i));continue;}
            if(Character.isLetter(c)||"_$#".indexOf(c)>=0){int start=i++;while(i<sql.length()&&(Character.isLetterOrDigit(sql.charAt(i))||"_$#".indexOf(sql.charAt(i))>=0))i++;result.add(new Token(sql.substring(start,i).toUpperCase(Locale.ROOT),depth,true,false,tokenStart,i));continue;}
            if(c==')')depth--;result.add(new Token(String.valueOf(c),depth,false,false,tokenStart,i+1));if(c=='(')depth++;if(depth<0)return List.of();i++;
        }
        return depth==0?result:List.of();
    }
    static String replaceBinds(String sql,Map<String,String> replacements) {var result=new StringBuilder();var tokens=tokens(sql);int mark=0;for(int i=0;i+1<tokens.size();i++)if(tokens.get(i).text.equals(":")&&tokens.get(i+1).identifier&&!tokens.get(i+1).quoted){String name=replacements.get(tokens.get(i+1).text.toUpperCase(Locale.ROOT));if(name!=null){result.append(sql,mark,tokens.get(i).start).append(name);mark=tokens.get(i+1).end;i++;}}return result.append(sql.substring(mark)).toString();}
    static Map<String,Integer> bindPositions(String sql) {var result=new HashMap<String,Integer>();var tokens=tokens(sql);int position=0;for(int i=0;i+1<tokens.size();i++)if(tokens.get(i).text.equals(":")&&tokens.get(i+1).identifier&&!tokens.get(i+1).quoted){position++;result.putIfAbsent(tokens.get(i+1).text.toUpperCase(Locale.ROOT),position);}return result;}
    private record Source(String owner,String table,String column,boolean virtual,boolean generated){}
    private record Field(String label,Source source){}
    private record Table(String owner,String name){}

    static void enrich(SqlTab tab,String sql,List<JsonObject> columns) {
        try {
            var tokens=tokens(sql);
            if(tokens.isEmpty()||!Set.of("SELECT","WITH").contains(tokens.getFirst().text))return;
            var resolver=new Resolver(tab);
            var fields=resolver.resolve(tokens,Map.of(),0);
            if(fields.size()!=columns.size())return;
            for(int i=0;i<fields.size();i++) {
                var field=fields.get(i);
                var column=columns.get(i);
                var source=field.source;
                if(source==null||!field.label.equals(text(column,"name","")))continue;
                column.addProperty("sourceSchema",source.owner);
                column.addProperty("sourceTable",source.table);
                column.addProperty("sourceColumn",source.column);
                column.addProperty("virtual",source.virtual);
                column.addProperty("identityAlways",source.generated);
            }
        }catch(SQLException ignored){/* A failed metadata read must leave the query readable. */}
    }

    private static boolean is(List<Token> tokens,int i,String value) {
        return i>=0&&i<tokens.size()&&!tokens.get(i).quoted&&tokens.get(i).text.equals(value);
    }
    private static int closing(List<Token> tokens,int start) {
        for(int i=start+1;i<tokens.size();i++)if(tokens.get(i).depth==tokens.get(start).depth&&is(tokens,i,")"))return i;
        return -1;
    }
    private static final class Resolver {
        private final OracleMetadata metadata;
        private final String current;
        private final Map<Table,List<Field>> cache=new HashMap<>();
        Resolver(SqlTab tab)throws SQLException {
            var operation=new OracleMetadata.Operation();
            operation.deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(12);
            metadata=new OracleMetadata(tab,operation);
            current=metadata.currentSchema();
        }
        private List<Field> base(String owner,String table,boolean allowPublic,int hops)throws SQLException {
            Table key=new Table(owner,table);
            if(cache.containsKey(key))return cache.get(key);
            if(cache.size()>=32||hops>=8)return List.of();
            var fields=new ArrayList<Field>();
            metadata.read("""
                SELECT c.column_name,c.virtual_column,i.generation_type FROM all_tab_cols c
                LEFT JOIN all_tab_identity_cols i ON i.owner=c.owner AND i.table_name=c.table_name AND i.column_name=c.column_name
                WHERE c.owner=? AND c.table_name=? AND c.hidden_column='NO' ORDER BY c.column_id
                """,List.of(owner,table),r->fields.add(new Field(r.getString(1),
                    new Source(owner,table,r.getString(1),"YES".equals(r.getString(2)),"ALWAYS".equals(r.getString(3))))));
            if(!fields.isEmpty()){cache.put(key,fields);return fields;}
            String[] target=new String[3];
            metadata.read("""
                SELECT table_owner,table_name,db_link FROM all_synonyms WHERE synonym_name=? AND owner IN (?,?)
                ORDER BY CASE WHEN owner=? THEN 0 ELSE 1 END FETCH FIRST 1 ROW ONLY
                """,List.of(table,owner,allowPublic?"PUBLIC":owner,owner),r->{
                    target[0]=r.getString(1);target[1]=r.getString(2);target[2]=r.getString(3);
                });
            if(target[0]==null||target[1]==null||target[2]!=null)return List.of();
            return base(target[0],target[1],false,hops+1);
        }

        private static final Set<String> END=Set.of("WHERE","ORDER","GROUP","HAVING","CONNECT","START","FETCH","OFFSET","FOR",";");
        private static final Set<String> JOIN=Set.of("INNER","LEFT","RIGHT","FULL","OUTER","CROSS","JOIN");
        private static final Set<String> UNSAFE=Set.of("UNION","INTERSECT","MINUS","EXCEPT","PIVOT","UNPIVOT","MATCH_RECOGNIZE","MODEL","NATURAL","USING");
        List<Field> resolve(List<Token> ts,Map<String,List<Field>> inherited,int depth)throws SQLException {
            if(ts.isEmpty()||depth>8)return List.of();
            int select=0;
            var ctes=new HashMap<>(inherited);
            if(is(ts,0,"WITH")) {
                int i=1;
                while(i<ts.size()) {
                    if(!ts.get(i).identifier||!is(ts,i+1,"AS")||!is(ts,i+2,"("))return List.of();
                    int end=closing(ts,i+2);
                    if(end<0)return List.of();
                    var fields=resolve(ts.subList(i+3,end),ctes,depth+1);
                    if(fields.isEmpty())return List.of();
                    ctes.put(ts.get(i).text,fields);
                    i=end+1;
                    if(!is(ts,i,","))break;
                    i++;
                }
                select=i;
            }
            if(!is(ts,select,"SELECT"))return List.of();
            int from=-1,end=ts.size();
            for(int i=select+1;i<ts.size();i++) {
                Token t=ts.get(i);
                if(t.depth!=depth||t.quoted)continue;
                if(UNSAFE.contains(t.text))return List.of();
                if(from<0&&t.text.equals("FROM"))from=i;
                else if(from>=0&&END.contains(t.text)&&end==ts.size())end=i;
            }
            if(from<0)return List.of();
            if(depth==0&&!hasDirectProjection(ts,select+1,from))return List.of();
            var sources=new LinkedHashMap<String,List<Field>>();
            int i=from+1;
            while(i<end) {
                String alias="";
                List<Field> fields;
                if(is(ts,i,"(")) {
                    int last=closing(ts,i);
                    if(last<0||last>=end)return List.of();
                    fields=resolve(ts.subList(i+1,last),ctes,depth+1);
                    i=last+1;
                }else {
                    if(!ts.get(i).identifier)return List.of();
                    String name=ts.get(i++).text;
                    if(is(ts,i,".")&&i+1<end&&ts.get(i+1).identifier) {
                        String owner=name;
                        name=ts.get(i+1).text;i+=2;
                        fields=base(owner,name,false,0);
                    }else fields=ctes.containsKey(name)?ctes.get(name):base(current,name,true,0);
                    alias=name;
                }
                if(fields.isEmpty())return List.of();
                if(is(ts,i,"AS"))i++;
                if(i<end&&ts.get(i).identifier&&(ts.get(i).quoted||!JOIN.contains(ts.get(i).text)&&!is(ts,i,"ON")))
                    alias=ts.get(i++).text;
                if(sources.putIfAbsent(alias,fields)!=null)return List.of();
                if(is(ts,i,"ON")){
                    i++;
                    while(i<end){
                        var t=ts.get(i);
                        if(t.depth==depth&&!t.quoted&&(JOIN.contains(t.text)||t.text.equals(",")))break;
                        i++;
                    }
                }
                if(i==end)break;
                if(is(ts,i,",")){i++;continue;}
                while(i<end&&!ts.get(i).quoted&&JOIN.contains(ts.get(i).text)&&!is(ts,i,"JOIN"))i++;
                if(!is(ts,i,"JOIN"))return List.of();
                i++;
            }
            int first=select+1;
            if(is(ts,first,"ALL")||is(ts,first,"DISTINCT")||is(ts,first,"UNIQUE"))first++;
            var projection=new ArrayList<Field>();
            for(int at=first;at<=from;at++){
                if(at==from||ts.get(at).depth==depth&&is(ts,at,",")){
                    project(ts.subList(first,at),sources,projection);
                    first=at+1;
                }
            }
            return projection;
        }

        private static boolean hasDirectProjection(List<Token> ts,int start,int end) {
            if(is(ts,start,"ALL")||is(ts,start,"DISTINCT")||is(ts,start,"UNIQUE"))start++;
            for(int i=start;i<end;i++){
                if(i!=start&&!(ts.get(i-1).depth==0&&is(ts,i-1,",")))continue;
                if(is(ts,i,"*")||ts.get(i).identifier&&!is(ts,i+1,"("))return true;
            }
            return false;
        }

        private void project(List<Token> part,Map<String,List<Field>> sources,List<Field> output) {
            int n=part.size();
            if(n==0)return;
            int at=0;
            Collection<List<Field>> candidates=sources.values();
            if(n>=3&&part.get(0).identifier&&is(part,1,".")){
                candidates=List.of(sources.getOrDefault(part.get(0).text,List.of()));at=2;
            }
            if(n==at+1&&is(part,at,"*")){
                candidates.forEach(output::addAll);return;
            }
            var token=part.get(at);
            boolean alias=n==at+2&&part.get(n-1).identifier||n==at+3&&is(part,at+1,"AS")&&part.get(n-1).identifier;
            String label=alias?part.get(n-1).text:token.text;
            Source source=null;
            if(token.identifier&&(n==at+1||alias)){
                int matches=0;
                for(var fields:candidates)for(var f:fields)if(f.label.equals(token.text)){source=f.source;matches++;}
                if(matches!=1)source=null;
            }
            output.add(new Field(label,source));
        }
    }
}
