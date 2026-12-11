package fbsdb;

import java.sql.SQLException;
import java.util.*;
import java.util.regex.*;

final class OracleSqlUnit {
    private static final String ID="(?:\"(?:[^\"]|\"\")+\"|[A-Za-z_$#][A-Za-z0-9_$#]*)";
    private static final Pattern FIRST=Pattern.compile("(?is)^\\s*(?:<<\\s*"+ID+"\\s*>>\\s*)?([A-Z]+)\\b");
    private static final Pattern CREATE=Pattern.compile("(?is)^\\s*CREATE\\s+(?:OR\\s+REPLACE\\s+)?(?:(?:NON)?EDITIONABLE\\s+)?(PACKAGE(?:\\s+BODY)?|PROCEDURE|FUNCTION|TRIGGER|TYPE(?:\\s+BODY)?)\\s+(?:("+ID+")\\s*\\.\\s*)?("+ID+")(?=\\s|\\(|$)");
    private static final Pattern ALTER=Pattern.compile("(?is)^\\s*ALTER\\s+(PACKAGE|PROCEDURE|FUNCTION|TRIGGER|TYPE)\\s+(?:("+ID+")\\s*\\.\\s*)?("+ID+")\\s+COMPILE\\b([\\s\\S]*)$");
    record Target(String owner,String name,String type){}
    static String mask(String sql,boolean literals) {
        char[] result=sql.toCharArray();
        for(int i=0;i<sql.length();) {
            int start=i,end=-1;boolean hide=false;char c=sql.charAt(i);
            if(sql.startsWith("--",i)){end=sql.indexOf('\n',i+2);if(end<0)end=sql.length();hide=true;}
            else if(sql.startsWith("/*",i)){end=sql.indexOf("*/",i+2);end=end<0?sql.length():end+2;hide=true;}
            else {
                int q=(c=='q'||c=='Q')&&i+1<sql.length()&&sql.charAt(i+1)=='\''?2:(c=='n'||c=='N')&&i+2<sql.length()&&(sql.charAt(i+1)=='q'||sql.charAt(i+1)=='Q')&&sql.charAt(i+2)=='\''?3:0;
                if(q>0){int at=i+q;if(at>=sql.length())end=sql.length();else {char close=switch(sql.charAt(at)){case '['->']';case '{'->'}';case '('->')';case '<'->'>';default->sql.charAt(at);};end=sql.indexOf(close+"'",at+1);end=end<0?sql.length():end+2;}hide=literals;}
                else if(c=='\''||c=='"'){char quote=c;end=i+1;while(end<sql.length()){if(sql.charAt(end++)!=quote)continue;if(end<sql.length()&&sql.charAt(end)==quote){end++;continue;}break;}hide=literals;}
            }
            if(end<0){i++;continue;}if(hide)for(int j=start;j<end;j++)if(result[j]!='\r'&&result[j]!='\n')result[j]=' ';i=end;
        }
        return new String(result);
    }
    static String verb(String sql){var first=FIRST.matcher(mask(sql,false));return first.find()?first.group(1).toUpperCase(Locale.ROOT):"";}
    static boolean ddl(String sql){return Set.of("CREATE","ALTER","DROP","TRUNCATE","RENAME","GRANT","REVOKE","COMMENT","AUDIT","NOAUDIT").contains(verb(sql));}
    static Target target(String sql) {
        String head=mask(sql,false);var match=CREATE.matcher(head);boolean create=match.find();if(!create){match=ALTER.matcher(head);if(!match.find())return null;}
        String type=match.group(1).toUpperCase(Locale.ROOT).replaceAll("\\s+"," ");if(!create&&Set.of("PACKAGE","TYPE").contains(type)&&Pattern.compile("(?i)\\bBODY\\b").matcher(match.group(4)).find())type+=" BODY";
        return new Target(match.group(2)==null?null:identifier(match.group(2)),identifier(match.group(3)),type);
    }
    private static String identifier(String value){return value.startsWith("\"")?value.substring(1,value.length()-1).replace("\"\"","\""):value.toUpperCase(Locale.ROOT);}
    static String normalize(String sql) {
        String statement=sql.strip().replaceFirst("(?:\\r?\\n)[ \\t]*/[ \\t]*$","").stripTrailing();String verb=verb(statement);Target target=target(statement);
        boolean block=Set.of("BEGIN","DECLARE").contains(verb)||verb.equals("CREATE")&&target!=null&&!target.type.equals("TYPE");
        if(!block){String masked=mask(statement,false).stripTrailing();if(masked.endsWith(";")){int at=masked.length()-1;statement=statement.substring(0,at)+" "+statement.substring(at+1);}}
        return statement.stripTrailing();
    }
    static String callBody(String sql){var first=FIRST.matcher(mask(sql,false));if(!first.find())return sql;return "BEGIN "+sql.substring(first.end()).strip()+"\n; END;";}
    static void reviewable(String sql)throws SQLException {
        String normalized=normalize(sql);if(sql.length()>4*1024*1024||!verb(normalized).equals("CREATE")||target(normalized)==null)throw new SQLException("Review requires one CREATE source declaration within the 4 MB review limit.");
        String masked=mask(normalized,true);if(Pattern.compile("(?m)^[ \\t]*/[ \\t]*\\r?$").matcher(masked).find())throw new SQLException("Compare one source declaration at a time.");
        var creates=Pattern.compile("(?i)\\bCREATE\\b").matcher(masked);int count=0;while(creates.find())count++;if(count!=1)throw new SQLException("Compare one source declaration at a time.");
    }
    private OracleSqlUnit(){}
}
