package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import static fbsdb.Contract.*;

/** A script owns its tab; source review waits outside the JDBC lock so comparison and Rollback remain possible. */
final class ScriptExecution {
    private record Review(String run,int index,String nonce,String sql,CompletableFuture<String> answer){}
    private final AtomicBoolean running=new AtomicBoolean();
    private volatile boolean cancelled;
    private volatile Review waiting;
    private synchronized boolean begin(){if(running.get())return false;cancelled=false;running.set(true);return true;}
    boolean running(){return running.get();}
    boolean waiting(){return waiting!=null;}
    void cancel(){Review pending;synchronized(this){cancelled=true;pending=waiting;}if(pending!=null)pending.answer.cancel(false);}
    void check()throws SQLException{if(running()&&cancelled)throw new SQLException("Script cancelled.","57014",1013);}
    boolean approve(SqlTab tab,JsonObject data) {
        var pending=waiting;if(pending==null)return false;
        synchronized(tab){return waiting==pending&&running()&&!cancelled&&pending.run.equals(text(data,"scriptRequestId",""))&&pending.index==data.get("index").getAsInt()&&pending.nonce.equals(text(data,"reviewNonce",""))&&tab.sourceReviews.matches(text(data,"reviewId",""),pending.sql)&&pending.answer.complete(text(data,"reviewId",""));}
    }
    JsonObject run(SqlTab tab,String requestId,JsonObject data,Consumer<JsonObject> publish,java.util.function.BooleanSupplier alive)throws SQLException {
        var input=data.getAsJsonArray("statements");if(input==null||input.isEmpty()||input.size()>2000)throw new SQLException("A script must contain 1–2000 statements.");var statements=input.deepCopy();
        if(!begin())throw new SQLException("A script is already running for this SQL tab.");
        int completed=0,failed=0;boolean keep=data.has("continueOnError")&&data.get("continueOnError").getAsBoolean();
        try {
            Connection connection;synchronized(tab){if(!alive.getAsBoolean())throw new SQLException("The Java browser session has closed.");if(tab.connection==null)throw new SQLException("Connect this SQL tab before running a script.");connection=tab.connection;}
            publish.accept(object("type","script.started","count",statements.size()));
            for(int index=0;index<statements.size()&&!cancelled;index++) {
                if(!alive.getAsBoolean()){cancelled=true;break;}
                var item=statements.get(index).getAsJsonObject();String sql=text(item,"sql","");int offset=item.has("start")?item.get("start").getAsInt():0;String reviewId=null;
                if(OracleSqlUnit.target(sql)!=null&&OracleSqlUnit.verb(sql).equals("CREATE")) {
                    var pending=new Review(requestId,index,UUID.randomUUID().toString().replace("-",""),sql,new CompletableFuture<>());waiting=pending;
                    try {
                        publish.accept(object("type","script.sourceReviewRequired","index",index,"sql",sql,"offset",offset,"reviewNonce",pending.nonce,"transactionPending",tab.pending));
                        while(!cancelled)try{if(!alive.getAsBoolean()){cancelled=true;break;}reviewId=pending.answer.get(1,TimeUnit.SECONDS);break;}catch(TimeoutException e){publish.accept(object("type","sql.stage","stage","Waiting for source review","scriptIndex",index));}
                    }catch(InterruptedException e){Thread.currentThread().interrupt();cancelled=true;break;}catch(CancellationException e){cancelled=true;break;}catch(ExecutionException e){throw new SQLException("Source review could not complete.",e);}
                    finally{waiting=null;pending.answer.cancel(false);}
                    if(cancelled)break;
                }
                publish.accept(object("type","script.step","index",index,"sql",sql,"offset",offset,"status","Running","transactionPending",tab.pending));
                long start=System.nanoTime();JsonObject result=null;String error=null;boolean success=false;
                synchronized(tab) {
                    if(cancelled)break;if(tab.connection!=connection){cancelled=true;throw new SQLException("The script connection changed. No statement was retried.");}
                    var step=object("sql",sql,"scriptIndex",index,"parameters",item.get("parameters") instanceof JsonArray a?a:new JsonArray(),"pageSize",data.has("pageSize")?data.get("pageSize"):new JsonPrimitive(1000),"timeoutSeconds",data.has("timeoutSeconds")?data.get("timeoutSeconds"):new JsonPrimitive(0));if(reviewId!=null)step.addProperty("sourceReviewId",reviewId);
                    try {
                        result=tab.dispatch("sql.execute",step,publish);String type=text(result,"type","");success=type.equals("sql.result")||type.equals("sql.compilation")&&!result.has("metadataError")&&!hasCompilationErrors(result);
                        if(type.equals("sql.result"))result.addProperty("sqlVersion",SourceFiles.version(sql.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                        if(!success)error=type.equals("sql.compilation")?"Oracle compilation errors or unavailable diagnostics were reported.":"Statement cancelled or timed out.";
                        publish.accept(result);
                    }catch(SQLException e){error=e.getMessage();var failure=object("type","host.error","message",error,"transactionPending",tab.pending);if(tab.connectionLost(e)){tab.discardConnection();cancelled=true;failure.addProperty("connected",false);failure.addProperty("transactionPending",e instanceof CommitOutcomeUnknownException?null:Boolean.FALSE);failure.addProperty("message","Connection lost; statement and transaction outcomes could not be confirmed. No statement was retried. "+error);}publish.accept(failure);}
                }
                completed++;if(!success)failed++;
                var step=object("type","script.step","index",index,"sql",sql,"offset",offset,"status",cancelled?"Cancelled":success?"Succeeded":"Failed","elapsedMs",(System.nanoTime()-start)/1000000,"transactionPending",tab.pending,"error",error);
                if(result!=null)for(String key:List.of("rowsAffected","returnedRows","resultId"))if(result.has(key))step.add(key,result.get(key));publish.accept(step);
                if(cancelled||!success&&!keep)break;
            }
            return object("type","script.completed","completed",completed,"failed",failed,"cancelled",cancelled,"transactionPending",tab.pending);
        } finally {var pending=waiting;waiting=null;if(pending!=null)pending.answer.cancel(false);running.set(false);}
    }
    private static boolean hasCompilationErrors(JsonObject reply){if(!(reply.get("compilation") instanceof JsonObject compilation)||!(compilation.get("errors") instanceof JsonArray errors))return false;for(var error:errors)if(text(error.getAsJsonObject(),"attribute","").equals("ERROR"))return true;return false;}
}
