package fbsdb;

import java.sql.SQLException;
import java.util.*;

/** Conservative single SELECT classifier shared by evaluation and ROWID rereads. */
final class SelectOnlyGuard {
    static void check(String sql)throws SQLException {
        var words=new ArrayList<String>();int depth=0;boolean select=false,ended=false;
        for(int i=0;i<sql.length();) {
            char c=sql.charAt(i);if(Character.isWhitespace(c)){i++;continue;}
            if(sql.startsWith("--",i)){int end=sql.indexOf('\n',i);i=end<0?sql.length():end+1;continue;}
            if(sql.startsWith("/*",i)){int end=sql.indexOf("*/",i+2);if(end<0)throw invalid();i=end+2;continue;}
            if(ended)throw invalid();
            int q=(c=='q'||c=='Q')&&i+1<sql.length()&&sql.charAt(i+1)=='\''?2:(c=='n'||c=='N')&&i+2<sql.length()&&(sql.charAt(i+1)=='q'||sql.charAt(i+1)=='Q')&&sql.charAt(i+2)=='\''?3:0;
            if(q!=0){int at=i+q;if(at>=sql.length())throw invalid();char close=switch(sql.charAt(at)){case '['->']';case '{'->'}';case '('->')';case '<'->'>';default->sql.charAt(at);};int end=sql.indexOf(close+"'",at+1);if(end<0)throw invalid();i=end+2;continue;}
            if(c=='\''||c=='"'){char quote=sql.charAt(i++);boolean closed=false;while(i<sql.length()){if(sql.charAt(i++)!=quote)continue;if(i<sql.length()&&sql.charAt(i)==quote){i++;continue;}closed=true;break;}if(!closed)throw invalid();continue;}
            if(Character.isLetter(c)||c=='_'||c=='$'||c=='#'){int start=i++;while(i<sql.length()&&(Character.isLetterOrDigit(sql.charAt(i))||"_$#".indexOf(sql.charAt(i))>=0))i++;String word=sql.substring(start,i).toUpperCase(Locale.ROOT);words.add(word);if(depth==0&&word.equals("SELECT"))select=true;if(Set.of("INSERT","UPDATE","DELETE","MERGE","BEGIN","DECLARE","FUNCTION","PROCEDURE","INTO").contains(word))throw invalid();continue;}
            if(c==';')ended=true;if(c=='(')depth++;if(c==')'&&--depth<0)throw invalid();i++;
        }
        if(words.isEmpty()||!Set.of("SELECT","WITH").contains(words.getFirst())||!select||depth!=0)throw invalid();
    }
    private static SQLException invalid(){return new SQLException("Only one SELECT query can be run here. SELECT functions can still have side effects.");}
}
