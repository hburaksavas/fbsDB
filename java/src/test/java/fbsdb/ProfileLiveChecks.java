package fbsdb;

import com.google.gson.*;
import java.util.*;
import static fbsdb.Contract.*;

final class ProfileLiveChecks {
    private static JsonObject send(BrowserSession browser,String tab,String cmd,JsonObject payload,String type) {
        var replies=browser.handle(object("type","command","id",UUID.randomUUID().toString(),"tabId",tab,"command",cmd,"payload",payload));
        for(var value:replies){var reply=value.getAsJsonObject();Contract.reply(reply);if(type.equals(text(reply,"type",""))){if(reply.has("error"))throw new AssertionError(cmd+": "+text(reply,"error",""));return reply;}}
        throw new AssertionError("Unexpected reply for "+cmd+": "+replies);
    }
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    static void run(String user,String password)throws Exception {
        var store=new ConnectionStore();var first=new BrowserSession(store);var second=new BrowserSession(store);
        String id=null;
        try {
            var definition=object("name","Java live profile "+UUID.randomUUID(),"method","basic","user",user,"host",System.getenv().getOrDefault("FBSDB_ORACLE_HOST","localhost"),"port",System.getenv().getOrDefault("FBSDB_ORACLE_PORT","1521"),"service",System.getenv().getOrDefault("FBSDB_ORACLE_SERVICE","FREEPDB1"),"targetType","service","environment","TEST");
            var saved=send(first,"p1","connection.save",definition,"connection.managed");require(saved.get("success").getAsBoolean(),"save profile");id=text(saved,"profileId","");
            send(first,"p1","connection.nls.save",object("profileId",id,"overrides",object("NLS_DATE_FORMAT","YYYY-MM-DD","SESSIONTIMEZONE","+03:00")),"connection.nls.save");
            send(first,"p1","connection.connect",object("profileId",id,"user",user,"password",password,"remember",true),"connection.connected");
            var context=send(first,"p1","session.context",object("epoch",1),"session.context").getAsJsonObject("context");
            require(text(context,"schema","").equals(user)&&text(context,"profileId","").equals(id),"real session context");
            var schema=send(first,"p1","schema.refresh",object(),"schema.loaded");
            require(schema.getAsJsonArray("objects").asList().stream().anyMatch(v->text(v.getAsJsonObject(),"name","").equals("FBSJ_UI")),"real schema objects");
            var columns=send(first,"p1","completion.metadata",object("epoch",1,"owner",user,"name","FBSJ_UI","objectType","TABLE"),"completion.reply").getAsJsonObject("result").getAsJsonArray("columns");
            require(columns.size()==1&&text(columns.get(0).getAsJsonObject(),"name","").equals("N"),"real dictionary columns");
            var source=send(first,"p1","completion.definition",object("epoch",1,"owner",user,"name","FBSJ_UI","objectType","TABLE"),"completion.reply").getAsJsonObject("result");
            require(text(source,"text","").contains("CREATE TABLE"),"table DDL navigation");
            var routines=send(first,"p1","completion.metadata",object("epoch",1,"owner",user,"name","FBSJ_TEST_P","objectType","PROCEDURE"),"completion.reply").getAsJsonObject("result").getAsJsonArray("members");
            require(!routines.isEmpty()&&routines.get(0).getAsJsonObject().getAsJsonArray("parameters").size()==1,"routine parameter completion");
            var nls=send(first,"p1","session.nls",object("epoch",1),"session.nls").getAsJsonObject("report");
            require(text(nls.getAsJsonObject("effective"),"NLS_DATE_FORMAT","").equals("YYYY-MM-DD"),"effective date format");
            require(text(nls.getAsJsonObject("effective"),"SESSIONTIMEZONE","").equals("+03:00"),"effective timezone");
            var initial=nls.getAsJsonObject("initial");require(initial.has("NLS_DATE_FORMAT"),"initial Oracle values recorded");
            var blocked=send(second,"p2","connection.delete",object("profileId",id),"connection.managed");require(!blocked.get("success").getAsBoolean(),"other browser cannot delete active profile");
            var edit=definition.deepCopy();edit.addProperty("profileId",id);blocked=send(second,"p2","connection.save",edit,"connection.managed");require(!blocked.get("success").getAsBoolean(),"other browser cannot edit active target");
            send(second,"p2","connection.nls.save",object("profileId",id,"overrides",object("NLS_DATE_FORMAT","YYYY/MM/DD","SESSIONTIMEZONE","+00:00")),"connection.nls.save");
            nls=send(first,"p1","session.nls",object("epoch",2),"session.nls").getAsJsonObject("report");require(text(nls.getAsJsonObject("effective"),"NLS_DATE_FORMAT","").equals("YYYY-MM-DD"),"saving NLS does not mutate active transaction/session");
            send(second,"p2","connection.connect",object("profileId",id),"connection.connected");
            nls=send(second,"p2","session.nls",object("epoch",2),"session.nls").getAsJsonObject("report");require(text(nls.getAsJsonObject("effective"),"NLS_DATE_FORMAT","").equals("YYYY/MM/DD"),"new physical connection receives new NLS with DPAPI credentials");
            var temporary=send(first,"p1","connection.nls.test",object("profileId",id,"overrides",object("NLS_DATE_FORMAT","DD.MM.YYYY")),"connection.nls.test").getAsJsonObject("report");
            require(temporary.get("temporary").getAsBoolean()&&text(temporary.getAsJsonObject("effective"),"NLS_DATE_FORMAT","").equals("DD.MM.YYYY"),"temporary NLS test with saved credentials");
            first.close();second.close();
            var restarted=new ConnectionStore();require(text(restarted.profile(id),"environment","").equals("TEST")&&restarted.credentials.read(id)!=null,"profile and encrypted credentials survive store restart");
            restarted.manage("connection.delete",object("profileId",id));require(restarted.credentials.read(id)==null,"delete clears encrypted credentials");id=null;
            System.out.println("Passed live profile persistence, DPAPI reconnect, environment, cross-browser edit guards, session context, isolated NLS and temporary NLS tests.");
        } finally {first.close();second.close();if(id!=null)store.manage("connection.delete",object("profileId",id));}
    }
}
