package fbsdb;

import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static fbsdb.Contract.*;

/** Deterministic failure-path checks; real Oracle coverage is in OracleSmoke. */
public final class ReliabilityChecks {
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        for(String value:List.of("HTTP://example.org","https://example.org/a?q=1","mailto:user@example.org"))
            require(ResultLinks.parse(value).isAbsolute(),"valid result link");
        for(String value:List.of("file:///C:/test","javascript:alert(1)","//example.org","https:relative","mailto:a@example.org%0d%0aBcc:b@example.org"))
            try{ResultLinks.parse(value);throw new AssertionError("Accepted invalid link "+value);}catch(IllegalArgumentException expected){}
        for(String sql:List.of("SELECT 1 FROM dual", "WITH q AS (SELECT 1 n FROM dual) SELECT * FROM q", "SELECT q'[update; x]' FROM dual; -- trailing comment", "SELECT \"UPDATE\" FROM t"))SelectOnlyGuard.check(sql);
        for(String sql:List.of("DELETE FROM t", "SELECT 1 FROM dual; DELETE FROM t", "WITH FUNCTION f RETURN NUMBER IS BEGIN RETURN 1; END; SELECT f FROM dual", "SELECT * FROM t FOR UPDATE", "SELECT 'unterminated", "SELECT 1 FROM dual /* unterminated"))try{SelectOnlyGuard.check(sql);throw new AssertionError("Unsafe SELECT accepted: "+sql);}catch(SQLException expected){}
        require(ResultSources.bindPositions("BEGIN :counter := :counter + 1; DBMS_OUTPUT.PUT_LINE(q'[:ignored]'); END;").equals(java.util.Map.of("COUNTER",1)),"bind positions ignore q quoted text and keep first occurrence");
        require(ResultSources.replaceBinds("BEGIN :n := :n + 1; -- :n\nEND;",java.util.Map.of("N","local_n")).equals("BEGIN local_n := local_n + 1; -- :n\nEND;"),"PL/SQL bind rewrite preserves comments");
        var offlineTab=new SqlTab();require(offlineTab.dispatch("transaction.autoCommit",object("enabled",true)).get("enabled").getAsBoolean(),"auto-commit preference can be selected before connecting");offlineTab.pending=true;try{offlineTab.dispatch("transaction.autoCommit",object("enabled",true));throw new AssertionError("Auto commit cannot consume pending work");}catch(SQLException expected){}
        var metadataCancellation=new OracleMetadata.Operation();metadataCancellation.cancel();
        try{metadataCancellation.check();throw new AssertionError("queued metadata must cancel before using JDBC");}catch(SQLException expected){require(expected.getErrorCode()==1013,"metadata cancellation marker");}
        var metadataCancels=new AtomicInteger();
        var runningMetadata=new OracleMetadata.Operation();
        runningMetadata.statement=(Statement)Proxy.newProxyInstance(ReliabilityChecks.class.getClassLoader(),new Class<?>[]{Statement.class},(proxy,method,values)->{if(method.getName().equals("cancel")){metadataCancels.incrementAndGet();return null;}throw new UnsupportedOperationException(method.getName());});
        runningMetadata.cancel();require(metadataCancels.get()==1,"active metadata cancellation reaches JDBC without the tab execution lock");
        var expired = new BrowserSession();
        require(expired.touch(100), "initial heartbeat");
        require(!expired.expire(199,100), "early expiry");
        require(expired.touch(180), "heartbeat renewal");
        require(!expired.expire(279,100), "renewed lease");
        require(expired.expire(280,100), "expiry boundary");
        require(!expired.touch(281), "expired lease must not revive");
        var reply = expired.handle(object("type","command","id","late","tabId","a","command","connection.list","payload",object()));
        require(text(reply.get(0).getAsJsonObject(),"type","").equals("host.error"), "late command refused");
        expired.close();
        var other = new BrowserSession();
        require(other.touch(300), "other browser remains independent");
        other.close();
        require(!other.touch(301), "closed browser cannot revive");

        for (boolean commit : new boolean[]{true,false}) {
            for (boolean validationThrows : new boolean[]{true,false}) {
                var calls = new AtomicInteger();
                var aborts = new AtomicInteger();
                var tab = new SqlTab();
                tab.pending = true;
                tab.connection = (Connection)Proxy.newProxyInstance(ReliabilityChecks.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, values) -> switch (method.getName()) {
                        case "commit", "rollback" -> { calls.incrementAndGet(); throw new SQLException("transport lost"); }
                        case "isClosed" -> false;
                        case "isValid" -> { if (validationThrows) throw new SQLException("validation lost"); yield false; }
                        case "abort" -> { aborts.incrementAndGet(); yield null; }
                        case "close" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
                var result = tab.dispatch(commit ? "transaction.commit" : "transaction.rollback",object());
                Contract.reply(result);
                require(!result.get("connected").getAsBoolean(), "lost connection reported");
                require(result.get("unconfirmed").getAsBoolean()==commit, "only commit uses uncertain-commit UI");
                require(!tab.pending && tab.connection==null, "discard failed session to permit reconnect");
                require(calls.get()==1 && aborts.get()==1, "never retry transaction, abort broken connection");
                tab.requireClean();
            }
        }
        var healthy = new SqlTab();
        healthy.pending = true;
        healthy.connection = (Connection)Proxy.newProxyInstance(ReliabilityChecks.class.getClassLoader(),new Class<?>[]{Connection.class},
            (proxy,method,values) -> switch(method.getName()) {
                case "commit" -> throw new SQLException("deferred constraint violation");
                case "isClosed" -> false;
                case "isValid" -> true;
                default -> throw new UnsupportedOperationException(method.getName());
            });
        try { healthy.dispatch("transaction.commit",object()); throw new AssertionError("expected failure"); }
        catch (SQLException expected) { require(healthy.pending && healthy.connection!=null,"healthy failed commit stays rollbackable"); }
        System.out.println("Passed lease expiry, late requests, isolation, lost commit/rollback, failing validation and healthy commit failure checks.");
    }
}
