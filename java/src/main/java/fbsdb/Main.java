package fbsdb;

import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public final class Main implements AutoCloseable {
    private final String path = "/" + UUID.randomUUID() + "/";
    private final HttpServer server;
    private final String authority;
    private final Map<UUID, BrowserSession> browsers = new ConcurrentHashMap<>();
    private final ConnectionStore connections;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean workbenchReady;
    private final ScheduledExecutorService reaper = Executors.newSingleThreadScheduledExecutor();
    static final long SESSION_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(120);
    private final long sessionTimeoutNanos;

    private Main() throws IOException {
        this(SESSION_TIMEOUT_NANOS,new ConnectionStore());
    }

    Main(long sessionTimeoutNanos) throws IOException {
        this(sessionTimeoutNanos,new ConnectionStore());
    }

    Main(long sessionTimeoutNanos,ConnectionStore connections) throws IOException {
        this.connections=connections;
        this.sessionTimeoutNanos = sessionTimeoutNanos;
        var settings=connections.state();String override=System.getenv("FBSDB_HTTP_PORT");
        int port=Integer.parseInt(override!=null?override:Contract.text(settings,"javaHttpPort","0"));
        if(port<0||port>65535)throw new IOException("The Java HTTP port must be between 0 and 65535.");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        if(override==null&&port==0) {
            int chosen=server.getAddress().getPort();
            try{connections.updateState(state->state.addProperty("javaHttpPort",chosen));}
            catch(Exception e){server.stop(0);throw e;}
        }
        authority = "127.0.0.1:" + server.getAddress().getPort();
        server.createContext(path, this::handle);
        server.setExecutor(executor);
        long sweepMillis = Math.clamp(TimeUnit.NANOSECONDS.toMillis(sessionTimeoutNanos)/4,10,5000);
        reaper.scheduleAtFixedRate(this::expireSessions, sweepMillis, sweepMillis, TimeUnit.MILLISECONDS);
    }

    public static void main(String[] args) throws Exception {
        Thread.setDefaultUncaughtExceptionHandler((thread,error)->{error.printStackTrace(System.err);DiagnosticLog.error(DiagnosticLog.directory(),"host/"+thread.getName(),error.getClass().getName()+": "+error.getMessage(),java.util.Arrays.toString(error.getStackTrace()));});
        String version = Objects.requireNonNullElse(Main.class.getPackage().getImplementationVersion(),"development");
        DiagnosticLog.info("app","fbsDB " + version + " started on " + System.getProperty("os.name") + ", Java " + System.getProperty("java.version"));
        if (List.of(args).contains("--no-browser")) { launch(); return; }
        // The desktop window opens its splash first and starts the host behind it.
        var app = new java.util.concurrent.atomic.AtomicReference<Main>();
        try {
            WindowsDesktop.open(splash -> {
                app.set(launch());
                splash.step(1);
                app.get().connections.state();
                return app.get().url();
            }, version, List.of(args).contains("--desktop-smoke"), () -> app.get() != null && app.get().workbenchReady,
                List.of(args).contains("--two-windows"), token -> app.get().releaseWindow(token));
        } finally {
            if (app.get() != null) app.get().close();
        }
    }

    private static Main launch() throws IOException {
        var app = new Main();
        Runtime.getRuntime().addShutdownHook(new Thread(app::close));
        System.out.println("fbsDB: " + app.start() + "  (Ctrl+C to stop)");
        return app;
    }

    private void releaseWindow(String token) {
        browsers.forEach((id,session)->{
            if(token.equals(session.windowToken)&&browsers.remove(id,session))
                executor.execute(session::close);
        });
    }

    URI start() {
        server.start();
        return url();
    }

    private URI url() { return URI.create("http://" + authority + path); }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        server.stop(0);
        reaper.shutdownNow();
        browsers.values().forEach(BrowserSession::close);
        browsers.clear();
        executor.shutdownNow();
    }

    private void expireSessions() {
        long now = System.nanoTime();
        browsers.forEach((id, browser) -> {
            if (browser.expire(now, sessionTimeoutNanos) && browsers.remove(id, browser))
                executor.execute(browser::close);
        });
    }

    private void handle(HttpExchange x) throws IOException {
        try (x) {
            if (!authority.equals(x.getRequestHeaders().getFirst("Host"))) { x.sendResponseHeaders(403,-1); return; }
            x.getResponseHeaders().set("Referrer-Policy","no-referrer");
            x.getResponseHeaders().set("X-Content-Type-Options","nosniff");
            x.getResponseHeaders().set("X-Frame-Options","DENY");
            x.getResponseHeaders().set("Cache-Control","no-store");
            String file = x.getRequestURI().getPath().substring(path.length());
            if (file.startsWith("bridge/")) {
                if (!("http://" + authority).equals(x.getRequestHeaders().getFirst("Origin"))) {
                    x.sendResponseHeaders(403,-1); return;
                }
                UUID client;
                try { client = UUID.fromString(file.substring(7)); }
                catch (IllegalArgumentException e) { x.sendResponseHeaders(400,-1); return; }
                if (x.getRequestMethod().equals("PUT")) {
                    String token=x.getRequestHeaders().getFirst("X-Fbsdb-Window");
                    if(token!=null&&!WindowsDesktop.registered(token)){x.sendResponseHeaders(410,-1);return;}
                    var session=browsers.computeIfAbsent(client, ignored->new BrowserSession(connections,token,client));
                    if(!Objects.equals(token,session.windowToken)){x.sendResponseHeaders(409,-1);return;}
                    if(token!=null&&!WindowsDesktop.registered(token)){
                        if(browsers.remove(client,session))session.close();
                        x.sendResponseHeaders(410,-1);return;
                    }
                    x.sendResponseHeaders(204,-1); return;
                }
                if (x.getRequestMethod().equals("DELETE")) {
                    var browser = browsers.remove(client);
                    if (browser != null) browser.close();
                    x.sendResponseHeaders(204,-1); return;
                }
                if (x.getRequestMethod().equals("PATCH")) {
                    var browser = browsers.get(client);
                    x.sendResponseHeaders(browser != null && browser.touch(System.nanoTime()) ? 204 : 410,-1);
                    return;
                }
                if (!x.getRequestMethod().equals("POST")) { x.sendResponseHeaders(405,-1); return; }
                byte[] body = x.getRequestBody().readNBytes(16 * 1024 * 1024 + 1);
                if (body.length > 16 * 1024 * 1024) { x.sendResponseHeaders(413,-1); return; }
                JsonObject command;
                try { command = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject(); }
                catch (RuntimeException e) { x.sendResponseHeaders(400,-1); return; }
                var browser = browsers.get(client);
                if (browser == null) { x.sendResponseHeaders(410,-1); return; }
                boolean streaming="application/x-ndjson".equals(x.getRequestHeaders().getFirst("Accept"));
                if(!streaming&&"script.execute".equals(Contract.text(command,"command",""))){x.sendResponseHeaders(406,-1);return;}
                java.util.function.Consumer<JsonObject> sendPacket=frame->{
                    try {byte[] packet=(frame+"\n").getBytes(StandardCharsets.UTF_8);x.getResponseBody().write(packet);x.getResponseBody().flush();}
                    catch(IOException e){throw new UncheckedIOException(e);}
                };
                java.util.function.Consumer<JsonObject> publish=reply->sendPacket.accept(Contract.object("data",reply));
                if(streaming){x.getResponseHeaders().set("Content-Type","application/x-ndjson; charset=utf-8");x.sendResponseHeaders(200,0);}
                JsonArray replies;
                WindowsDesktop.enter(browser.windowToken);
                try { replies=streaming?browser.handle(command,publish):browser.handle(command); }
                finally { WindowsDesktop.leave(); }
                if ("ui.ready".equals(command.has("type") ? command.get("type").getAsString() : "")) workbenchReady = true;
                if(streaming){if(replies.isEmpty())sendPacket.accept(Contract.object("end",true));else for(int i=0;i<replies.size();i++)sendPacket.accept(Contract.object("data",replies.get(i),"end",i==replies.size()-1));}
                else send(x, "application/json", replies.toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (!x.getRequestMethod().equals("GET")) { x.sendResponseHeaders(405,-1); return; }
            if (file.isEmpty()) file = "index.html";
            if (!file.matches("[A-Za-z0-9_./-]+") || file.contains("..")) { x.sendResponseHeaders(404,-1); return; }
            try (var input = Main.class.getResourceAsStream("/web/" + file)) {
                if (input == null) { x.sendResponseHeaders(404,-1); return; }
                byte[] data = input.readAllBytes();
                if (file.equals("index.html")) data = new String(data, StandardCharsets.UTF_8)
                        .replace("<head>", "<head><script src='./java-host.js'></script>").getBytes(StandardCharsets.UTF_8);
                String mime = switch (file.substring(file.lastIndexOf('.') + 1)) {
                    case "html" -> "text/html; charset=utf-8";
                    case "js" -> "text/javascript";
                    case "css" -> "text/css";
                    case "woff2" -> "font/woff2";
                    case "ttf" -> "font/ttf";
                    case "svg" -> "image/svg+xml";
                    default -> "application/octet-stream";
                };
                send(x, mime, data);
            }
        }
    }

    private static void send(HttpExchange x, String mime, byte[] bytes) throws IOException {
        x.getResponseHeaders().set("Content-Type", mime);
        x.sendResponseHeaders(200, bytes.length);
        x.getResponseBody().write(bytes);
    }
}
