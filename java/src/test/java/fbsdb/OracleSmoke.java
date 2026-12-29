package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.UUID;
import java.util.concurrent.*;
import static fbsdb.Contract.*;

public final class OracleSmoke {
    private static final BrowserSession browser = new BrowserSession();

    private static JsonObject send(String tab, String command, JsonObject payload, String expected) {
        return send(browser,tab,command,payload,expected);
    }

    private static JsonObject send(BrowserSession target, String tab, String command, JsonObject payload, String expected) {
        String id = UUID.randomUUID().toString();
        var replies = target.handle(object("type","command","id",id,"tabId",tab,"command",command,"payload",payload));
        for(var value:replies)Contract.reply(value.getAsJsonObject());
        var reply = replies.asList().stream().map(JsonElement::getAsJsonObject).filter(item->expected.equals(text(item,"type",""))).findFirst().orElse(replies.get(0).getAsJsonObject());
        if (!expected.equals(text(reply,"type","")) || !tab.equals(text(reply,"tabId","")) || !id.equals(text(reply,"requestId","")))
            throw new AssertionError(command + ": " + text(reply,"message","Unexpected reply"));
        return reply;
    }

    private static JsonObject query(String tab, String sql) {
        return send(tab,"sql.execute",object("sql",sql),"sql.result");
    }

    private static void expect(JsonObject result, String value) {
        if (!value.equals(result.getAsJsonArray("rows").get(0).getAsJsonArray().get(0).getAsString()))
            throw new AssertionError("Unexpected row value");
    }

    public static void main(String[] args) throws Exception {
        String host = System.getenv().getOrDefault("FBSDB_ORACLE_HOST","localhost");
        if (!host.equals("localhost") && !host.equals("127.0.0.1")) throw new IllegalArgumentException("Use a local test database.");
        String port = System.getenv().getOrDefault("FBSDB_ORACLE_PORT","1521");
        String service = System.getenv().getOrDefault("FBSDB_ORACLE_SERVICE","FREEPDB1");
        String user = System.getenv("FBSDB_TEST_USER"), password = System.getenv("FBSDB_TEST_PASSWORD");
        if (user == null || password == null) throw new IllegalArgumentException("Set test credentials.");
        var auth = object("profileId","jdbc","user",user,"password",password);
        if("true".equals(System.getenv("FBSDB_TEST_TOOLS_ONLY"))){DatabaseToolsLiveChecks.run(host+":"+port+"/"+service,user,password);return;}
        String table = "FBSJ_" + UUID.randomUUID().toString().replace("-","").substring(0,16);
        String oracleVersion;
        String jdbcVersion;
        try (var setup = DriverManager.getConnection("jdbc:oracle:thin:@//"+host+":"+port+"/"+service,user,password);
             var ddl = setup.createStatement()) {
            oracleVersion = setup.getMetaData().getDatabaseProductVersion();
            jdbcVersion = setup.getMetaData().getDriverVersion();
            System.out.println("Java " + System.getProperty("java.version") + "; Oracle " + setup.getMetaData().getDatabaseProductVersion()
                    + "; JDBC " + setup.getMetaData().getDriverVersion());
            ddl.executeUpdate("CREATE TABLE " + table + " (n NUMBER)");
            try {
                send("a","connection.connect",auth,"connection.connected");
                send("b","connection.connect",auth,"connection.connected");
                expect(query("a","SELECT 1 FROM dual"),"1");
                System.out.println("Basic SELECT passed.");
                var first = send("a","sql.execute",object("sql","SELECT level + :N FROM dual CONNECT BY level <= 4",
                        "parameters",new Object[]{object("name","N","type","NUMBER","value","10")},"pageSize",2),"sql.result");
                expect(first,"11");
                var second = send("a","sql.fetchNext",object("resultId",first.get("resultId"),"pageSize",2),"sql.page");
                expect(second,"13");
                if (second.get("offset").getAsInt()!=2 || second.get("hasMore").getAsBoolean()) throw new AssertionError("Paging");
                query("a","INSERT INTO " + table + " VALUES (1)");
                expect(query("a","SELECT COUNT(*) FROM " + table),"1");
                expect(query("b","SELECT COUNT(*) FROM " + table),"0");
                send("a","tab.close",object(),"tab.closeFailed");
                send("a","transaction.rollback",object(),"transaction.state");
                expect(query("a","SELECT COUNT(*) FROM " + table),"0");
                query("a","INSERT INTO " + table + " VALUES (2)");
                send("a","transaction.commit",object(),"transaction.state");
                expect(query("b","SELECT COUNT(*) FROM " + table),"1");
                // Row contention makes the cancellation test deterministic without a long-running query.
                query("a","UPDATE " + table + " SET n=3");
                var blocked = CompletableFuture.runAsync(() -> send("b","sql.execute",object("sql","UPDATE " + table + " SET n=4"),"sql.cancelled"));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
                while (!blocked.isDone() && System.nanoTime() < deadline) {
                    Thread.sleep(150);
                    send("b","sql.cancel",object(),"sql.cancelled");
                }
                blocked.get(2,TimeUnit.SECONDS);
                expect(query("a","SELECT n FROM " + table),"3");
                send("a","transaction.rollback",object(),"transaction.state");
                expect(query("b","SELECT n FROM " + table),"2");
                var abandoned = new BrowserSession();
                try {
                    send(abandoned,"victim","connection.connect",auth,"connection.connected");
                    var parked = send(abandoned,"victim","sql.execute",object("sql","SELECT level FROM dual CONNECT BY level <= 4","pageSize",1),"sql.result");
                    send(abandoned,"victim","sql.execute",object("sql","INSERT INTO " + table + " VALUES (99)"),"sql.result");
                    query("a","UPDATE " + table + " SET n=3 WHERE n=2");
                    var blockedOnExpiry = CompletableFuture.runAsync(() -> send(abandoned,"victim","sql.execute",
                            object("sql","UPDATE " + table + " SET n=4 WHERE n=2"),"host.error"));
                    Thread.sleep(500);
                    if (blockedOnExpiry.isDone()) throw new AssertionError("Expiry fixture must have in-flight work");
                    if (!abandoned.expire(System.nanoTime()+Main.SESSION_TIMEOUT_NANOS+1,Main.SESSION_TIMEOUT_NANOS)) throw new AssertionError("Lease expiry");
                    CompletableFuture.runAsync(abandoned::close).get(10,TimeUnit.SECONDS);
                    blockedOnExpiry.get(10,TimeUnit.SECONDS);
                    expect(query("b","SELECT COUNT(*) FROM " + table + " WHERE n=99"),"0");
                    expect(query("a","SELECT n FROM " + table + " WHERE n=3"),"3");
                    send(abandoned,"victim","sql.fetchNext",object("resultId",parked.get("resultId")),"host.error");
                    send("a","transaction.rollback",object(),"transaction.state");
                } finally { abandoned.close(); }
                CommitLossChecks.run(host,port,service,user,password,table,setup);
                ProfileLiveChecks.run(user,password);
                MetadataLiveChecks.run(setup,user);
                LobLiveChecks.run(setup);
                try(var cells=new ConnectionStore().connect(object("id","fixture","descriptor","//"+host+":"+port+"/"+service,"nls",object()),auth)){
                    OracleCellChecks.run(cells);
                }
                AnalysisLiveChecks.run(setup,user,password);
                GridLiveChecks.run(setup,user,password);
                PlsqlLiveChecks.run(setup,user,password);
                if(user.matches("FBSJ_[0-9A-F]{16}"))PlsqlToolsLiveChecks.run(setup,user,password);
                ResultKeysLiveChecks.run(setup);
                ExportLiveChecks.run(setup,user,password);
                SourceScriptLiveChecks.run(setup,user,password);
                if(user.matches("FBSJ_[0-9A-F]{16}"))DatabaseToolsLiveChecks.run(host+":"+port+"/"+service,user,password);
                System.out.println("Passed Oracle connection, binds, paging, tab isolation, commit, rollback, cancellation and in-flight expiry rollback/cursor cleanup.");
            } finally {
                browser.close();
                ddl.executeUpdate("DROP TABLE " + table + " PURGE");
            }
        }
        var report = object("status","passed","completedAt",java.time.Instant.now().toString(),
                "java",System.getProperty("java.version"),"oracle",oracleVersion,"jdbc",jdbcVersion,
                "checks",java.util.List.of("connection","binds","paging","tab-isolation","commit","rollback","cancellation",
                        "in-flight-expiry","expiry-rollback","cursor-cleanup","lost-commit-request","lost-commit-reply",
                        "lost-rollback-request","lost-rollback-reply","profile-persistence","dpapi-reconnect","profile-edit-guards",
                        "session-context","isolated-nls","temporary-nls","schema-objects","column-metadata","routine-metadata","table-ddl","object-analysis","draft-columns","type-attributes","package-types","plscope","lob-preview","lob-chunks","lob-lifetime","lob-ownership","evaluate","rowid-evaluate","explain-isolation","read-only-analysis","auto-commit","grid-batch-atomicity","grid-readback","grid-no-commit","grid-earlier-work","plsql-output","plsql-out-binds","plsql-transaction-state","csv-lob-export","export-cursor-consumption","export-cancellation","export-no-commit","xlsx-loaded-only","source-review","source-single-use","source-session-expiry","source-stale-server","source-pending-work","compiler-diagnostics","package-type-trigger-compile","script-order-binds-errors","script-review-nonce","script-paused-rollback","script-cancellation","script-browser-expiry"),"fixtureCleanup","passed");
        var directory = java.nio.file.Path.of(".artifacts","java-oracle");
        java.nio.file.Files.createDirectories(directory);
        java.nio.file.Files.writeString(directory.resolve("report.json"),report.toString());
    }
}
