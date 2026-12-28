package fbsdb;

import com.google.gson.*;
import oracle.jdbc.OracleCallableStatement;
import oracle.jdbc.OracleTypes;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class PlsqlExecution {
    private static int sqlType(String type)throws SQLException {return switch(type){case "NUMBER"->Types.NUMERIC;case "VARCHAR2"->Types.VARCHAR;case "NVARCHAR2"->Types.NVARCHAR;case "DATE","TIMESTAMP"->Types.TIMESTAMP;case "CLOB"->Types.CLOB;case "REFCURSOR"->OracleTypes.CURSOR;default->throw new SQLException("Unsupported bind type "+type);};}
    static JsonObject run(SqlTab tab,String sql,JsonObject data,java.util.function.Consumer<JsonObject> progress)throws SQLException {
        long start=System.nanoTime();int timeout=SqlTab.timeout(data,60);
        var parameters=data.get("parameters") instanceof JsonArray a?a:new JsonArray();var output=new JsonArray();
        // Each bind occurs once on the wire. Repeated Oracle placeholders share a block-local variable.
        var sourcePositions=ResultSources.bindPositions(sql);var variables=new LinkedHashMap<String,String>();var wire=new JsonArray();var declarations=new StringBuilder();var before=new StringBuilder();var after=new StringBuilder();String prefix="FBS_"+UUID.randomUUID().toString().replace("-","").substring(0,12);int ordinal=0;
        for(var value:parameters){var item=value.getAsJsonObject();String name=text(item,"name","").replaceFirst("^:","").toUpperCase(Locale.ROOT),type=text(item,"type","VARCHAR2").toUpperCase(Locale.ROOT),mode=text(item,"direction","IN");sqlType(type);if(!sourcePositions.containsKey(name)||variables.containsKey(name)||!Set.of("IN","OUT","IN OUT").contains(mode)||!name.matches("[A-Z][A-Z0-9_$#]{0,127}"))throw new SQLException("Invalid or duplicate PL/SQL bind name or direction.");if(!mode.equals("IN")&&type.equals("CLOB"))throw new SQLException("CLOB OUT binds are unavailable.");if(!mode.equals("OUT")&&type.equals("REFCURSOR"))throw new SQLException("A REFCURSOR bind can only be OUT.");String local=prefix+"_"+ordinal++,wireIn=local+"_IN",wireOut=local+"_OUT";variables.put(name,local);String declaration=switch(type){case "VARCHAR2"->"VARCHAR2(32767)";case "NVARCHAR2"->"NVARCHAR2(16383)";case "REFCURSOR"->"SYS_REFCURSOR";default->type;};declarations.append(local).append(' ').append(declaration).append(";\n");if(!mode.equals("OUT")){before.append(local).append(" := :").append(wireIn).append(";\n");wire.add(object("name",wireIn,"type",type,"direction","IN","value",item.get("value")));}if(!mode.equals("IN")){after.append(':').append(wireOut).append(" := ").append(local).append(";\n");wire.add(object("name",wireOut,"type",type,"direction","OUT","originalName",text(item,"name","").replaceFirst("^:","")));}}
        if(!sourcePositions.keySet().equals(variables.keySet()))throw new SQLException("Provide every PL/SQL bind before executing.");
        if(!parameters.isEmpty()){String body=ResultSources.replaceBinds(sql,variables).stripTrailing();sql="DECLARE\n"+declarations+"BEGIN\n"+before+body+(body.endsWith(";")?"":";")+"\n"+after+"END;";parameters=wire;}
        // Enable a bounded Oracle output buffer for this connection before running the explicit block.
        tab.control("BEGIN DBMS_OUTPUT.ENABLE(2000000); END;",5);
        var statement=tab.connection.prepareCall(sql).unwrap(OracleCallableStatement.class);var results=tab.new CallResults(statement,data);boolean complete=false;
        try {
            statement.setQueryTimeout(timeout);var seen=new HashSet<String>();var positions=ResultSources.bindPositions(sql);
            for(var value:parameters) {
                var item=value.getAsJsonObject();String name=text(item,"name","").replaceFirst("^:",""),type=text(item,"type","VARCHAR2").toUpperCase(Locale.ROOT),mode=text(item,"direction","IN");
                if(!name.matches("[A-Za-z][A-Za-z0-9_$#]{0,127}")||!positions.containsKey(name.toUpperCase(Locale.ROOT))||!seen.add(name.toUpperCase(Locale.ROOT))||!Set.of("IN","OUT","IN OUT").contains(mode))throw new SQLException("Invalid or duplicate PL/SQL bind name or direction.");
                int jdbcType=sqlType(type);if(!mode.equals("IN")){if(type.equals("CLOB"))throw new SQLException("CLOB OUT binds are unavailable.");statement.registerOutParameterAtName(name,jdbcType);}
                if(!mode.equals("OUT")) {
                    String text=text(item,"value",null);if(text==null)statement.setNullAtName(name,jdbcType);
                    else switch(type){case "NUMBER"->statement.setBigDecimalAtName(name,new BigDecimal(text));case "DATE","TIMESTAMP"->statement.setTimestampAtName(name,Timestamp.valueOf(text.length()==10?text+" 00:00:00":text.replace('T',' ')));case "CLOB"->statement.setClobAtName(name,new java.io.StringReader(text),text.length());case "NVARCHAR2"->statement.setNStringAtName(name,text);default->statement.setStringAtName(name,text);}
                }
            }
            tab.active=statement;tab.checkScriptCancellation();tab.pending=true;
            try {
                if(tab.debugger.armed())tab.debugger.execute(statement,progress);
                else statement.execute();
            } catch(SQLException failure) {
                // A failed call can also have committed earlier work itself.
                tab.settlePending(failure);
                throw failure;
            }
            var out=new JsonArray();for(var value:parameters){var item=value.getAsJsonObject();if(text(item,"direction","IN").equals("IN"))continue;String name=text(item,"name","").replaceFirst("^:",""),type=text(item,"type","VARCHAR2").toUpperCase(Locale.ROOT);int index=positions.get(name.toUpperCase(Locale.ROOT));if(type.equals("REFCURSOR"))continue;Object result=switch(type){case "NUMBER"->{var number=statement.getBigDecimal(index);yield number==null?null:number.toPlainString();}case "DATE","TIMESTAMP"->{var date=statement.getTimestamp(index);yield date==null?null:object("kind","temporal","oracleType",type,"value",java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(date.toLocalDateTime()));}case "NVARCHAR2"->statement.getNString(index);default->statement.getString(index);};out.add(object("name",text(item,"originalName",name),"type",type,"value",result));}
            tab.refreshPending();
            // First pages are read before an automatic Commit, which would empty temporary tables and end FOR UPDATE cursors.
            for(var value:parameters){var item=value.getAsJsonObject();if(!text(item,"type","").equalsIgnoreCase("REFCURSOR"))continue;int index=positions.get(text(item,"name","").toUpperCase(Locale.ROOT));results.add(text(item,"originalName",text(item,"name","")),false,()->statement.getCursor(index));}
            results.addImplicit();
            try(var read=tab.connection.prepareCall("BEGIN DBMS_OUTPUT.GET_LINE(?,?); END;")) {
                tab.active=read;read.setQueryTimeout(5);read.registerOutParameter(1,Types.VARCHAR);read.registerOutParameter(2,Types.INTEGER);long characters=0;
                while(output.size()<10000){read.execute();if(read.getInt(2)!=0)break;String line=read.getString(1);output.add(line==null?"":line);characters+=line==null?0:line.length();if(characters>=2000000){output.add("[Output display limit reached]");break;}}
            }
            if(tab.autoCommit&&tab.pending)tab.commitStatement(data,progress);
            var reply=object("type","sql.result","columns",List.of(),"rows",List.of(),"rowsAffected",-1,"returnedRows",0,"elapsedMs",(System.nanoTime()-start)/1000000,"profileId",tab.profileId,"transactionPending",tab.pending,"autoCommit",tab.autoCommit,"output",output,"outParameters",out);
            if(!results.items.isEmpty())reply.add("cursorResults",results.items);
            complete=true;return reply;
        }catch(SQLException e){if(tab.pending)tab.autoCommit=false;if(e.getErrorCode()==1013)return object("type","sql.cancelled","complete",true,"active",false,"transactionPending",tab.pending);throw e;}
        finally{
            tab.active=null;
            // On a lost connection closing fails too, and must not replace the failure that matters.
            try{if(!complete)results.discard();results.release();}catch(SQLException e){if(!tab.connectionLost(e))throw e;}
        }
    }
}
