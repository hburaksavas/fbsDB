package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class ResultKeysLiveChecks {
    private static JsonObject send(SqlTab tab,String cmd,JsonObject payload)throws SQLException {
        var reply=tab.dispatch("result."+cmd,payload);
        Contract.reply(reply);
        if(reply.has("error"))throw new AssertionError(reply);
        return reply;
    }
    private static void check(boolean ok,Object detail) {if(!ok)throw new AssertionError(detail);}
    private static void one(Statement statement,JsonObject reply)throws SQLException {
        String sql=text(reply,"sql","");
        check(sql.endsWith(";"),reply);
        try(var rows=statement.executeQuery(sql.substring(0,sql.length()-1))) {
            check(rows.next()&&!rows.next(),sql);
        }
    }
    static void run(Connection db)throws Exception {
        var tab=new SqlTab();
        tab.connection=db;
        boolean auto=db.getAutoCommit();
        String id=UUID.randomUUID().toString().replace("-","").substring(0,10).toUpperCase(Locale.ROOT);
        String parent="Parent"+id,child="CHILD"+id,pk="PK"+id,fk="FK"+id,ck="CK"+id;
        String quoted="\""+parent+"\"";
        db.setAutoCommit(false);
        try(var s=db.createStatement()) {
            s.execute("CREATE TABLE "+quoted+" (n NUMBER, code VARCHAR2(50), amount NUMBER(8,2) DEFAULT 12 NOT NULL, note VARCHAR2(50), doubled AS (amount*2), CONSTRAINT "+pk+" PRIMARY KEY(code,n))");
            try {
                s.execute("CREATE TABLE "+child+" (x NUMBER,y VARCHAR2(50),CONSTRAINT "+fk+" FOREIGN KEY(y,x) REFERENCES "+quoted+"(code,n) ON DELETE CASCADE,CONSTRAINT "+ck+" CHECK(x>0))");
                try {
                    s.execute("INSERT INTO "+quoted+" (n,code) VALUES (7,'O''Brien')");
                    s.execute("INSERT INTO "+child+" VALUES (7,'O''Brien')");
                    var target=object("schema","","table",quoted);
                    var key=send(tab,"primaryKey",target);
                    String owner=text(key,"schema","");
                    check(!owner.isEmpty()&&key.getAsJsonArray("columns").get(0).getAsJsonObject().get("name").getAsString().equals("CODE"),key);
                    var values=object("CODE","O'Brien","N","7");
                    var lookup=object("schema",owner,"table",parent,"values",values);
                    one(s,send(tab,"lookupSql",lookup));
                    lookup.getAsJsonObject("values").addProperty("N","7 OR 1=1");
                    try {send(tab,"lookupSql",lookup);throw new AssertionError("numeric key accepted");}
                    catch(SQLException expected){check(expected.getMessage().contains("Invalid numeric"),expected);}
                    var other=object("schema","","table",child.toLowerCase(Locale.ROOT));
                    check(send(tab,"primaryKey",other).getAsJsonArray("columns").isEmpty(),"no PK");
                    for(boolean children:new boolean[]{true,false}) {
                        var relation=send(tab,"relations",children?target:other).getAsJsonArray(children?"children":"parents").get(0).getAsJsonObject();
                        check(text(relation,"constraint","").equals(fk)&&text(relation,"deleteRule","").equals("CASCADE")
                            &&relation.getAsJsonArray("pairs").get(0).equals(object("child","Y","parent","CODE")),relation);
                    }
                    var info=send(tab,"constraintInfo",object("owner",owner,"name",fk));
                    check(text(info,"referenced","").equals(pk)&&info.get("columns").equals(JSON.toJsonTree(List.of("Y","X"))),info);
                    check(text(send(tab,"constraintInfo",object("owner",owner,"name",ck)),"condition","").contains(">"),ck);
                    check(!send(tab,"constraintInfo",object("owner",owner,"name","ABSENT"+id)).get("found").getAsBoolean(),"missing constraint");
                    var request=object("column",object("sourceTable",parent),"rowValues",values);
                    one(s,send(tab,"children",request).getAsJsonArray("links").get(0).getAsJsonObject());
                    request.getAsJsonObject("rowValues").remove("N");
                    check(send(tab,"children",request).getAsJsonArray("links").isEmpty(),request);
                    var related=object("column",object("sourceTable",child,"name","alias","sourceColumn","Y"),"value","O'Brien","rowValues",object("X",7));
                    one(s,send(tab,"related",related));
                    related.getAsJsonObject("rowValues").add("X",JsonNull.INSTANCE);
                    check(send(tab,"related",related).get("sql").isJsonNull(),related);
                    drafts(tab,s,quoted,owner);
                    db.rollback();
                    try(var rows=s.executeQuery("SELECT COUNT(*) FROM "+quoted)){check(rows.next()&&rows.getInt(1)==0,"unexpected commit");}
                    System.out.println("Passed Oracle primary keys, lookup, relationships, constraint details and rollback.");
                }finally{db.rollback();s.execute("DROP TABLE "+child+" PURGE");}
            }finally{s.execute("DROP TABLE "+quoted+" PURGE");}
        }finally{db.setAutoCommit(auto);}
    }

    private static void reject(SqlTab tab,JsonObject payload,String reason)throws SQLException {
        try{send(tab,"updateDraft",payload);throw new AssertionError("Expected refusal for "+reason);}
        catch(SQLException e){check(e.getMessage().contains(reason),e);}
    }

    private static void drafts(SqlTab tab,Statement s,String table,String owner)throws SQLException {
        s.execute("INSERT INTO "+table+" (n,code,note) VALUES (8,'B','it''s ready')");
        var grid=tab.dispatch("sql.execute",object("sql","SELECT n,amount AS price,code,note,doubled FROM "+table+" ORDER BY n"));
        var cols=grid.getAsJsonArray("columns");
        var rows=grid.getAsJsonArray("rows");
        var def=send(tab,"columnDefinition",object("column",cols.get(1))).getAsJsonObject("definition");
        check(text(def,"name","").equals("AMOUNT")&&def.get("precision").getAsInt()==8&&def.get("scale").getAsInt()==2
            &&!def.get("nullable").getAsBoolean()&&text(def,"defaultValue","").trim().equals("12")
            &&!def.getAsJsonArray("constraints").isEmpty(),def);
        check(send(tab,"columnDefinition",object("column",object("sourceTable",table.substring(1,table.length()-1),
            "name","ABSENT"))).get("definition").isJsonNull(),"missing column");
        rows.get(0).getAsJsonArray().set(1,new JsonPrimitive("17.25"));
        var payload=object("columns",cols,"rows",rows);
        var draft=send(tab,"updateDraft",payload);
        String sql=text(draft,"sql","");
        check(text(draft,"type","").equals("result.related")&&sql.contains("UPDATE \""+owner+"\"."+table)
            &&sql.contains("SET \"AMOUNT\" = 17.25, \"NOTE\" = NULL\nWHERE \"CODE\" = 'O''Brien' AND \"N\" = 7;")
            &&sql.contains("\"NOTE\" = 'it''s ready'")&&!sql.contains("DOUBLED"),sql);
        try(var result=s.executeQuery("SELECT amount FROM "+table+" WHERE n=7")) {
            check(result.next()&&result.getInt(1)==12,"draft was executed");
        }
        rows.get(0).getAsJsonArray().set(0,JsonNull.INSTANCE);
        reject(tab,object("columns",cols,"rows",rows),"cannot be NULL");
        cols.get(0).getAsJsonObject().remove("sourceColumn");
        reject(tab,object("columns",cols,"rows",rows),"every primary-key");
        reject(tab,object("columns",List.of(cols.get(2),payload.getAsJsonArray("columns").get(0)),"rows",List.of(List.of("B",8))),"No editable");
        System.out.println("Passed Oracle column definition, multi-row UPDATE drafts and refusal checks.");
    }
}
