package fbsdb;

import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static fbsdb.Contract.*;

/** Review capabilities are single-use, short-lived and owned by one physical tab connection. */
final class SourceReviews {
    private record Pending(String sqlHash,String version,long at,Connection connection){}
    private final LinkedHashMap<String,Pending> reviews=new LinkedHashMap<>();
    private final SqlTab tab;
    private final java.util.function.LongSupplier clock;
    SourceReviews(SqlTab tab){this(tab,System::nanoTime);}
    SourceReviews(SqlTab tab,java.util.function.LongSupplier clock){this.tab=tab;this.clock=clock;}
    private static String hash(String value){return SourceFiles.version(value.getBytes(StandardCharsets.UTF_8));}
    private OracleMetadata reader(){return new OracleMetadata(tab,new OracleMetadata.Operation());}
    JsonObject snapshot(String sql)throws SQLException {
        var target=OracleSqlUnit.target(sql);if(target==null)throw new SQLException("A source declaration is required.");if(tab.connection==null)throw new SQLException("Connect this source tab before comparing with Oracle.");
        var read=reader();String[] context={null,null,null};read.read("SELECT SYS_CONTEXT('USERENV','CURRENT_SCHEMA'),SYS_CONTEXT('USERENV','SESSION_USER'),SYS_CONTEXT('USERENV','CON_NAME'),SYS_CONTEXT('USERENV','CURRENT_EDITION_NAME') FROM dual",List.of(),r->{context[0]=target.owner()==null?r.getString(1):target.owner();context[1]=r.getString(2);context[2]=Objects.toString(r.getString(3),"")+"/"+Objects.toString(r.getString(4),"");},5);
        if(context[0]==null)throw new SQLException("Oracle context is unavailable.");String[] objectVersion={null};
        read.read("SELECT object_id,TO_CHAR(last_ddl_time,'YYYY-MM-DD HH24:MI:SS'),status FROM all_objects WHERE owner=? AND object_name=? AND object_type=?",List.of(context[0],target.name(),target.type()),r->objectVersion[0]=r.getString(1)+":"+r.getString(2)+":"+r.getString(3));
        if(objectVersion[0]==null&&!context[0].equals(context[1]))throw new SQLException("The target is absent or inaccessible in this schema. Its source cannot be reviewed safely.");
        var source=new StringBuilder();if(objectVersion[0]!=null){read.read("SELECT text FROM all_source WHERE owner=? AND name=? AND type=? ORDER BY line",List.of(context[0],target.name(),target.type()),r->{source.append(r.getString(1));if(source.length()>4*1024*1024)throw new SQLException("The database source exceeds the review limit.");});if(source.isEmpty())throw new SQLException("The object exists, but its source is unavailable. Compilation review is blocked.");}
        String identity=new Gson().toJson(Arrays.asList(context[0],target.name(),target.type(),context[2],objectVersion[0],source.toString()));
        return object("owner",context[0],"name",target.name(),"type",target.type(),"source",source.toString(),"exists",objectVersion[0]!=null,"version",hash(identity),"context",context[2],"profileId",tab.profileId);
    }
    JsonObject review(String sql)throws SQLException {
        OracleSqlUnit.reviewable(sql);var snapshot=snapshot(sql);long now=clock.getAsLong();reviews.entrySet().removeIf(item->now-item.getValue().at>TimeUnit.MINUTES.toNanos(10));while(reviews.size()>=16)reviews.remove(reviews.keySet().iterator().next());String id=UUID.randomUUID().toString().replace("-","");reviews.put(id,new Pending(hash(sql),text(snapshot,"version",""),now,tab.connection));
        return object("type","source.review","review",object("reviewId",id,"snapshot",snapshot,"sql",sql,"reviewedAt",java.time.Instant.now().toString()));
    }
    boolean matches(String id,String sql){var pending=reviews.get(id);return pending!=null&&pending.connection==tab.connection&&clock.getAsLong()-pending.at<=TimeUnit.MINUTES.toNanos(10)&&pending.sqlHash.equals(hash(sql));}
    void validate(String id,String sql)throws SQLException {
        boolean matches=matches(id,sql);var pending=reviews.remove(id);if(!matches)throw new SQLException("Source review expired or the source/session changed. Compare again before compiling.");
        if(!pending.version.equals(text(snapshot(sql),"version","")))throw new SQLException("The database source changed after review. Compare again before compiling.");
    }
    JsonObject compile(String raw,JsonObject data,java.util.function.Consumer<JsonObject> progress)throws SQLException {
        String sql=OracleSqlUnit.normalize(raw);long start=System.nanoTime();
        if(tab.analysisReadOnly())throw new SQLException("Read-only analysis permits SELECT queries only.");tab.refreshPending();tab.requireClean();
        if(OracleSqlUnit.verb(sql).equals("CREATE")){OracleSqlUnit.reviewable(raw);SqlTab.stage(data,progress,"Checking reviewed database source");validate(text(data,"sourceReviewId",""),raw);}else if(data.has("sourceReviewId"))validate(text(data,"sourceReviewId",""),raw);
        if(data.get("parameters") instanceof JsonArray parameters&&!parameters.isEmpty())throw new SQLException("Source DDL does not accept execution binds.");tab.checkScriptCancellation();SqlTab.stage(data,progress,"Compiling reviewed source");
        try(var statement=tab.connection.createStatement()){tab.active=statement;statement.setQueryTimeout(SqlTab.timeout(data,60));tab.checkScriptCancellation();try{statement.execute(sql);}catch(SQLException e){if(e.getErrorCode()!=24344)throw e;}}
        finally{tab.active=null;}
        tab.pending=false;var reply=object("type","sql.compilation","elapsedMs",(System.nanoTime()-start)/1000000,"transactionPending",false,"output",List.of(),"sqlVersion",hash(raw));
        try {
            var snapshot=snapshot(sql);var errors=new JsonArray();var target=OracleSqlUnit.target(sql);
            reader().read("SELECT line,position,text,attribute,message_number FROM all_errors WHERE owner=? AND name=? AND type=? ORDER BY sequence",List.of(text(snapshot,"owner",""),target.name(),target.type()),r->errors.add(object("line",r.getInt(1),"position",r.getInt(2),"text",r.getString(3),"attribute",r.getString(4),"number",r.getObject(5))));
            reply.add("compilation",object("owner",snapshot.get("owner"),"name",snapshot.get("name"),"type",snapshot.get("type"),"source",snapshot.get("source"),"errors",errors,"snapshot",snapshot));
        }catch(SQLException e){reply.addProperty("metadataError",e.getMessage());if(tab.connectionLost(e)){tab.discardConnection();reply.addProperty("connected",false);}}
        return reply;
    }
    void clear(){reviews.clear();}
}
