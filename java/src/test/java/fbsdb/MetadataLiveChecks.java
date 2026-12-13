package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class MetadataLiveChecks {
    static void run(Connection setup,String user)throws Exception {
        String suffix=UUID.randomUUID().toString().replace("-","").substring(0,12).toUpperCase(Locale.ROOT), table="FBSM_"+suffix, type="FBST_"+suffix, pkg="FBSP_"+suffix;
        var tab=new SqlTab();tab.connection=setup;var metadata=new OracleMetadata(tab,new OracleMetadata.Operation());
        try(var statement=setup.createStatement()) {
            try {
                statement.executeUpdate("CREATE TABLE "+table+" (n NUMBER PRIMARY KEY, v VARCHAR2(30), calculated NUMBER GENERATED ALWAYS AS (n+1) VIRTUAL)");
                statement.executeUpdate("CREATE TYPE "+type+" AS OBJECT (n NUMBER, v VARCHAR2(30))");
                statement.executeUpdate("ALTER SESSION SET PLSCOPE_SETTINGS='IDENTIFIERS:ALL'");
                statement.executeUpdate("CREATE PACKAGE "+pkg+" AS TYPE rec IS RECORD(n NUMBER,v VARCHAR2(30)); TYPE items IS TABLE OF rec; PROCEDURE ping(p_n IN NUMBER); END;");
                statement.executeUpdate("CREATE PACKAGE BODY "+pkg+" AS PROCEDURE ping(p_n IN NUMBER) IS BEGIN NULL; END; END;");
                var target=object("owner",user,"name",table,"objectType","TABLE","epoch",1);
                var details=metadata.dispatch("schema.tableDetails",target).getAsJsonObject("item").getAsJsonArray("details");
                require(details.toString().contains("PRIMARY KEY")&&details.toString().contains("Index ·"),"table constraints and indexes");
                for(String kind:List.of("TYPE","PACKAGE")){
                    var item=metadata.dispatch("schema.objectDetails",object("owner",user,"name",kind.equals("TYPE")?type:pkg,"objectType",kind)).getAsJsonObject("item");
                    require(item.get("details").toString().contains(kind.equals("TYPE")?"Type code":"Body"),"object properties "+kind);
                }
                var draft=metadata.dispatch("completion.objectDraftMetadata",target).getAsJsonObject("result");require(draft.getAsJsonArray("columns").size()==3,"draft columns");require(draft.getAsJsonArray("columns").get(0).getAsJsonObject().get("primaryKey").getAsBoolean(),"draft primary key");require(!draft.getAsJsonArray("columns").get(2).getAsJsonObject().get("writable").getAsBoolean(),"virtual column not writable");
                var analysis=metadata.dispatch("completion.objectAnalysis",target).getAsJsonObject("result");require(text(analysis,"ddl","").contains(table),"analysis DDL");require(!analysis.get("truncated").getAsBoolean(),"analysis not truncated");
                var objectType=metadata.dispatch("completion.metadata",object("owner",user,"name",type,"objectType","TYPE")).getAsJsonObject("result");require(objectType.getAsJsonArray("columns").size()==2,"object type attributes");
                var packageMetadata=metadata.dispatch("completion.metadata",object("owner",user,"name",pkg,"objectType","PACKAGE")).getAsJsonObject("result");require(packageMetadata.getAsJsonArray("types").size()==2,"package record and collection types");
                var scope=metadata.dispatch("completion.plscope",object("owner",user,"name",pkg,"objectType","PACKAGE","member","PING")).getAsJsonObject("result");require(text(scope,"settings","").contains("IDENTIFIERS:ALL")&&!scope.getAsJsonArray("references").isEmpty(),"PL/Scope references");
                System.out.println("Passed live object analysis/DDL, PK/virtual draft metadata, SQL type attributes, package record/collection fields and PL/Scope references.");
            } finally {
                for(String sql:List.of("DROP PACKAGE "+pkg,"DROP TYPE "+type+" FORCE","DROP TABLE "+table+" PURGE"))try{statement.executeUpdate(sql);}catch(SQLException e){if(!Set.of(4043,942).contains(e.getErrorCode()))throw e;}
            }
        }
    }
    private static void require(boolean condition,String message){if(!condition)throw new AssertionError(message);}
}
