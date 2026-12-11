package fbsdb;

import java.io.*;
import java.net.*;
import java.sql.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static fbsdb.Contract.*;

/** Real TCP failures before a commit request or after Oracle's response, using only the test table. */
final class CommitLossChecks {
    static void run(String host, String port, String service, String user, String password,
                    String table, Connection observer) throws Exception {
        for (boolean commit : new boolean[]{true,false}) for (String lost : new String[]{"request","reply"}) {
            try (var relay = new Relay(host,Integer.parseInt(port))) {
                var tab = new SqlTab();
                tab.connection = DriverManager.getConnection("jdbc:oracle:thin:@//127.0.0.1:" + relay.port() + "/" + service,user,password);
                tab.connection.setAutoCommit(false);
                try {
                    int marker = (commit ? 70 : 80) + (lost.equals("request") ? 1 : 2);
                    try (var write = tab.connection.createStatement()) {
                        write.executeUpdate("INSERT INTO " + table + " VALUES (" + marker + ")");
                    }
                    tab.pending = true;
                    relay.drop.set(lost);
                    var result = CompletableFuture.supplyAsync(() -> {
                        try { return tab.dispatch(commit ? "transaction.commit" : "transaction.rollback",object()); }
                        catch (SQLException e) { throw new CompletionException(e); }
                    }).get(15,TimeUnit.SECONDS);
                    Contract.reply(result);
                    if (result.get("unconfirmed").getAsBoolean()!=commit || result.get("connected").getAsBoolean()
                            || tab.pending || tab.connection!=null) throw new AssertionError("Lost commit must be unknown and reconnectable");
                    try (var read = observer.createStatement(); var rows = read.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE n=" + marker)) {
                        rows.next();
                        int expected = commit && lost.equals("reply") ? 1 : 0;
                        if (rows.getInt(1)!=expected) throw new AssertionError("Commit " + lost + " fixture outcome");
                    }
                } finally { tab.close(); }
            }
        }
        System.out.println("Passed real lost Commit/Rollback request and reply checks (outcomes reported unknown, no automatic retry).");
    }

    private static final class Relay implements AutoCloseable {
        final ServerSocket listener = new ServerSocket(0,1,InetAddress.getLoopbackAddress());
        final AtomicReference<String> drop = new AtomicReference<>();
        volatile Socket client, upstream;
        final ExecutorService tasks = Executors.newVirtualThreadPerTaskExecutor();

        Relay(String host, int port) throws IOException {
            tasks.submit(() -> {
                try {
                    client = listener.accept();
                    upstream = new Socket(host,port);
                    tasks.submit(() -> forward(client,upstream,true));
                    forward(upstream,client,false);
                } catch (IOException ignored) { }
            });
        }

        int port() { return listener.getLocalPort(); }

        void forward(Socket source, Socket destination, boolean request) {
            try {
                byte[] buffer = new byte[65536];
                int count;
                while ((count=source.getInputStream().read(buffer))!=-1) {
                    if ((request ? "request" : "reply").equals(drop.get())) break;
                    destination.getOutputStream().write(buffer,0,count);
                    destination.getOutputStream().flush();
                }
            } catch (IOException ignored) { }
            finally { closeSockets(); }
        }

        void closeSockets() {
            for (Socket socket : new Socket[]{client,upstream}) if (socket!=null) try { socket.close(); } catch (IOException ignored) { }
        }

        @Override public void close() throws IOException {
            listener.close();
            closeSockets();
            tasks.shutdownNow();
        }
    }
}
