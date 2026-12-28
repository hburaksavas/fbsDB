package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import static fbsdb.Contract.*;

/**
 * Conditions, watches and new values of a paused PL/SQL call. DBMS_DEBUG reads and writes single variables only, so an
 * expression is computed by the debugger's own session from copies of the variables it names. Functions called in it
 * therefore see that session, not the paused one.
 */
final class DebugExpressions {
    private static final String STEP="[A-Za-z][A-Za-z0-9_$#]{0,127}(?:\\s*\\(\\s*-?\\d{1,9}\\s*\\))?";
    /** A variable, a record field or an element with a fixed number: total, r.name, list(3).name. */
    static final Pattern PATH=Pattern.compile(STEP+"(?:\\."+STEP+"){0,3}");
    private static final Pattern USED=Pattern.compile("(?<![A-Za-z0-9_$#.%])"+PATH.pattern());
    private final Connection session;
    private final Pattern number;
    private record Value(int status,String text){}

    DebugExpressions(Connection target,Connection session)throws SQLException {
        this.session=session;
        // Work done by a function in an expression is never kept.
        session.setAutoCommit(false);
        String decimal=".";
        // Values cross as text, so both sessions must write numbers and dates the same way.
        try(var read=target.createStatement();var write=session.createStatement()) {
            read.setQueryTimeout(5);write.setQueryTimeout(5);
            try(var r=read.executeQuery("SELECT parameter,value FROM nls_session_parameters WHERE parameter IN ('NLS_NUMERIC_CHARACTERS','NLS_DATE_LANGUAGE','NLS_DATE_FORMAT','NLS_TIMESTAMP_FORMAT','NLS_TIMESTAMP_TZ_FORMAT','NLS_SORT','NLS_COMP')")) {
                while(r.next()) {
                    if(r.getString(1).equals("NLS_NUMERIC_CHARACTERS"))decimal=r.getString(2).substring(0,1);
                    write.execute("ALTER SESSION SET "+r.getString(1)+"='"+r.getString(2).replace("'","''")+"'");
                }
            }
        }
        number=Pattern.compile("-?(?:0|[1-9]\\d*)?(?:"+Pattern.quote(decimal)+"\\d+)?");
    }

    static void check(String expression)throws SQLException {
        String code=OracleSqlUnit.mask(expression,true);
        if(code.isBlank()&&expression.isBlank())throw new SQLException("Write an expression.");
        if(expression.length()>2000)throw new SQLException("The expression is too long.");
        if(code.matches("(?s).*[;:?{}].*"))throw new SQLException("Write one PL/SQL expression, without a semicolon or bind variables.");
    }

    private Value read(String name,int frame)throws SQLException {
        try(var c=session.prepareCall("DECLARE v VARCHAR2(32767); BEGIN ? := DBMS_DEBUG.GET_VALUE(?, ?, v, NULL); ? := v; END;")) {
            c.setQueryTimeout(10);c.registerOutParameter(1,Types.INTEGER);c.registerOutParameter(4,Types.VARCHAR);
            c.setString(2,name);c.setInt(3,frame);c.execute();
            return new Value(c.getInt(1),c.getString(4));
        }
    }

    /** Null when the value was set, otherwise the reason. */
    String assign(String name,String value,int frame)throws SQLException {
        if(!PATH.matcher(name).matches())return "This variable cannot be changed.";
        if(value!=null&&value.length()>4000)return "The value is too long.";
        try(var c=session.prepareCall("BEGIN ? := DBMS_DEBUG.SET_VALUE(?, ?); END;")) {
            c.setQueryTimeout(10);c.registerOutParameter(1,Types.INTEGER);c.setInt(2,frame);
            // Oracle converts the text to the variable's type with the session's NLS formats.
            c.setString(3,name+" := "+(value==null||value.isEmpty()?"NULL":"'"+value.replace("'","''")+"'")+";");
            c.execute();
            return switch(c.getInt(1)) {
                case 0 -> null;
                case 5,7 -> "The value does not fit the type of "+name.toLowerCase(Locale.ROOT)+". Write numbers and dates as this session shows them.";
                case 6 -> name.toLowerCase(Locale.ROOT)+" cannot be NULL.";
                case 17 -> "Oracle cannot change this variable: it is an IN parameter or a type such as CLOB.";
                case 18,19,40 -> "This element does not exist or is not a single value.";
                default -> "Oracle did not change the value (DBMS_DEBUG status "+c.getInt(1)+").";
            };
        }
    }

    boolean holds(String condition,JsonElement types)throws SQLException {
        return "1".equals(compute(condition,types,0,"IF (%s) THEN result := '1'; END IF;"));
    }

    String show(String expression,JsonElement types,int frame)throws SQLException {
        check(expression);
        if(PATH.matcher(expression.strip()).matches()) {
            var value=read(expression.strip(),frame);
            if(value.status==0)return value.text;
            if(value.status==32)return null;
            if(value.status==18||value.status==19||value.status==40)throw new SQLException("Not a single value. Name a field or an element, such as r.name or list(1).");
        }
        try{return compute(expression,types,frame,"result := %s;");}
        catch(SQLSyntaxErrorException failure) { // Before Oracle 23 a condition has no text form.
            return compute(expression,types,frame,"DECLARE b BOOLEAN := %s; BEGIN result := CASE WHEN b THEN 'TRUE' WHEN NOT b THEN 'FALSE' END; END;");
        }
    }

    private String compute(String expression,JsonElement types,int frame,String form)throws SQLException {
        check(expression);
        String source=OracleSqlUnit.mask(expression,false);
        var names=new LinkedHashMap<String,String>();var values=new ArrayList<String>();
        var declare=new StringBuilder("DECLARE result VARCHAR2(32767); ");var body=new StringBuilder();int at=0;
        var used=USED.matcher(OracleSqlUnit.mask(expression,true));
        while(used.find()) {
            String path=used.group().toUpperCase(Locale.ROOT);
            if(!names.containsKey(path)) {
                var value=read(path,frame);
                if(value.status!=0&&value.status!=32)names.put(path,null); // A function, keyword or literal.
                else {
                    String copy="fbsdb_v"+values.size();names.put(path,copy);values.add(value.text);
                    String type=type(path,types,value.text);
                    declare.append(copy).append(' ').append(type).append(type.equals("BOOLEAN")?" := CASE ? WHEN 'TRUE' THEN TRUE WHEN 'FALSE' THEN FALSE END; ":" := ?; ");
                }
            }
            if(names.get(path)!=null){body.append(source,at,used.start()).append(names.get(path));at=used.end();}
        }
        body.append(source.substring(at));
        try(var c=session.prepareCall(declare+"BEGIN "+form.formatted(body)+" ? := result; END;")) {
            c.setQueryTimeout(10);
            for(int i=0;i<values.size();i++)c.setString(i+1,values.get(i));
            c.registerOutParameter(values.size()+1,Types.VARCHAR);c.execute();
            return c.getString(values.size()+1);
        }catch(SQLException e) {
            String message=Objects.toString(e.getMessage(),"");
            var detail=Pattern.compile("PLS-\\d{5}: [^\\n]*").matcher(message);
            message=detail.find()?detail.group():message.lines().findFirst().orElse("");
            for(var name:names.entrySet())if(name.getValue()!=null)message=message.replaceAll("(?i)\\b"+name.getValue()+"\\b",java.util.regex.Matcher.quoteReplacement(name.getKey()));
            throw e.getErrorCode()==6550?new SQLSyntaxErrorException(message,e.getSQLState(),6550,e):new SQLException(message,e.getSQLState(),e.getErrorCode(),e);
        }finally{if(!session.isClosed())session.rollback();}
    }

    private String type(String path,JsonElement types,String value) {
        String declared=types instanceof JsonObject known?text(known,path,"").toUpperCase(Locale.ROOT):"";
        if(declared.matches("BOOLEAN|DATE"))return declared;
        if(declared.matches("(NUMBER|NUMERIC|DEC|DECIMAL|INT|INTEGER|SMALLINT|REAL|FLOAT|DOUBLE PRECISION|(PLS|BINARY|SIMPLE)_INTEGER|(NATURAL|POSITIVE)N?|SIGNTYPE|(BINARY|SIMPLE)_(FLOAT|DOUBLE))\\b.*"))return "NUMBER";
        if(declared.matches("N?(VAR)?CHAR2?\\b.*")||value==null)return "VARCHAR2(32767)";
        // The type is not known, as with %TYPE: something that reads as a number compares as one.
        return !value.isEmpty()&&!value.equals("-")&&number.matcher(value).matches()?"NUMBER":"VARCHAR2(32767)";
    }
}
