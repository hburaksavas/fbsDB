package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

/** Conservative provenance fallback for JDBC drivers that omit base-table metadata. */
final class ResultSources {
    private record Token(String text,int depth,boolean identifier,boolean quoted,int start,int end){}
    private record Base(String name,boolean virtual,boolean generated){}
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
    static void enrich(SqlTab tab,String sql,List<JsonObject> columns) {
        try {
            var tokens=tokens(sql);if(tokens.isEmpty()||!tokens.getFirst().text.equals("SELECT")||tokens.getFirst().quoted)return;int from=-1,end=tokens.size();
            for(int i=1;i<tokens.size();i++)if(tokens.get(i).depth==0&&!tokens.get(i).quoted&&tokens.get(i).text.equals("FROM")){from=i;break;}if(from<0)return;
            for(int i=from+1;i<tokens.size();i++)if(tokens.get(i).depth==0&&!tokens.get(i).quoted&&Set.of("WHERE","ORDER","GROUP","HAVING","CONNECT","START","FETCH","OFFSET","FOR",";","UNION","INTERSECT","MINUS").contains(tokens.get(i).text)){end=i;break;}
            // Set operations can return rows from another source even when their labels match.
            for(var token:tokens)if(token.depth==0&&!token.quoted&&Set.of("UNION","INTERSECT","MINUS").contains(token.text))return;
            var source=tokens.subList(from+1,end);if(source.isEmpty()||!source.getFirst().identifier)return;String owner=null,table=source.getFirst().text,alias=table;int at=1;
            if(source.size()>2&&source.get(1).text.equals(".")&&source.get(2).identifier){owner=table;table=source.get(2).text;alias=table;at=3;}
            if(at<source.size()&&source.get(at).text.equals("AS"))at++;
            if(at<source.size()&&source.get(at).identifier){alias=source.get(at++).text;}if(at!=source.size())return;
            var metadata=new OracleMetadata(tab,new OracleMetadata.Operation());if(owner==null)owner=metadata.currentSchema();var base=new ArrayList<Base>();
            metadata.read("SELECT c.column_name,c.virtual_column,i.generation_type FROM all_tab_cols c LEFT JOIN all_tab_identity_cols i ON i.owner=c.owner AND i.table_name=c.table_name AND i.column_name=c.column_name WHERE c.owner=? AND c.table_name=? AND c.hidden_column='NO' ORDER BY c.column_id",List.of(owner,table),r->base.add(new Base(r.getString(1),"YES".equals(r.getString(2)),"ALWAYS".equals(r.getString(3)))));
            if(base.isEmpty())return;
            var projection=new ArrayList<List<Token>>();int start=1;if(start<from&&!tokens.get(start).quoted&&Set.of("ALL","DISTINCT","UNIQUE").contains(tokens.get(start).text))start++;
            int mark=start;for(int i=start;i<from;i++)if(tokens.get(i).depth==0&&tokens.get(i).text.equals(",")){projection.add(tokens.subList(mark,i));mark=i+1;}projection.add(tokens.subList(mark,from));
            var mapped=new ArrayList<Base>();for(var part:projection) {
                if(part.size()==1&&!part.getFirst().identifier&&part.getFirst().text.equals("*")||part.size()==3&&part.getFirst().text.equals(alias)&&part.get(1).text.equals(".")&&!part.get(2).identifier&&part.get(2).text.equals("*")){mapped.addAll(base);continue;}
                String name=null;int consumed=0;if(!part.isEmpty()&&part.getFirst().identifier){name=part.getFirst().text;consumed=1;if(part.size()>=3&&part.get(1).text.equals(".")&&part.get(2).identifier){if(!name.equals(alias)&&!name.equals(table)){mapped.add(null);continue;}name=part.get(2).text;consumed=3;}}
                boolean simple=consumed==part.size()||consumed+1==part.size()&&part.get(consumed).identifier||consumed+2==part.size()&&part.get(consumed).text.equals("AS")&&part.get(consumed+1).identifier;Base found=null;if(simple)for(var candidate:base)if(candidate.name.equals(name))found=candidate;mapped.add(found);
            }
            if(mapped.size()!=columns.size())return;
            for(int i=0;i<mapped.size();i++){var field=mapped.get(i);if(field==null)continue;var column=columns.get(i);column.addProperty("sourceSchema",owner);column.addProperty("sourceTable",table);column.addProperty("sourceColumn",field.name);column.addProperty("virtual",field.virtual);column.addProperty("identityAlways",field.generated);}
        }catch(SQLException|RuntimeException ignored){/* Unknown provenance keeps the result readable and editing unavailable. */}
    }
}
