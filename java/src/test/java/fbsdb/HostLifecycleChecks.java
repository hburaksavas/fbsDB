package fbsdb;

import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Real HTTP protocol checks with a short test-only lease; production uses 120 seconds. */
public final class HostLifecycleChecks {
    private static int send(HttpClient client, URI endpoint, String origin, String method) throws Exception {
        return client.send(HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(3))
                .header("Origin",origin).method(method,HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static void expect(int actual, int expected) {
        if (actual!=expected) throw new AssertionError("HTTP " + actual + ", expected " + expected);
    }

    public static void main(String[] args) throws Exception {
        var store=new ConnectionStore(java.nio.file.Files.createTempDirectory("fbsdb-http-checks-").resolve("settings.json"));
        int chosenPort;
        try (var app = new Main(TimeUnit.MILLISECONDS.toNanos(500),store); var client = HttpClient.newHttpClient()) {
            URI root = app.start();
            chosenPort=root.getPort();
            String origin = "http://" + root.getAuthority();
            URI abandoned = root.resolve("bridge/" + UUID.randomUUID());
            URI active = root.resolve("bridge/" + UUID.randomUUID());
            expect(send(client,abandoned,"http://untrusted.invalid","PUT"),403);
            expect(send(client,abandoned,origin,"PUT"),204);
            expect(send(client,active,origin,"PUT"),204);
            for (int i=0;i<7;i++) {
                Thread.sleep(150);
                expect(send(client,active,origin,"PATCH"),204);
            }
            expect(send(client,abandoned,origin,"PATCH"),410);
            expect(send(client,abandoned,origin,"POST"),400); // malformed body never runs a command
            var late = client.send(HttpRequest.newBuilder(abandoned).header("Origin",origin)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"type\":\"ui.ready\",\"tabId\":\"a\"}")).build(),HttpResponse.BodyHandlers.ofString());
            expect(late.statusCode(),410);
            var ready = client.send(HttpRequest.newBuilder(active).header("Origin",origin)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"type\":\"ui.ready\",\"tabId\":\"b\"}")).build(),HttpResponse.BodyHandlers.ofString());
            expect(ready.statusCode(),200);
            if (!ready.body().contains("host.ready")) throw new AssertionError("Other browser must stay usable");
            var streamed=client.send(HttpRequest.newBuilder(active).header("Origin",origin).header("Accept","application/x-ndjson")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"type\":\"ui.ready\",\"id\":\"stream-ready\",\"tabId\":\"b\"}")).build(),HttpResponse.BodyHandlers.ofString());
            expect(streamed.statusCode(),200);if(!streamed.headers().firstValue("Content-Type").orElse("").startsWith("application/x-ndjson"))throw new AssertionError("Stream MIME type");
            var frames=streamed.body().lines().map(line->com.google.gson.JsonParser.parseString(line).getAsJsonObject()).toList();
            if(frames.size()!=3||!frames.getLast().get("end").getAsBoolean())throw new AssertionError("A complete stream ends with its final reply");
            for(var frame:frames){var reply=frame.getAsJsonObject("data");Contract.reply(reply);if(!Contract.text(reply,"requestId","").equals("stream-ready"))throw new AssertionError("Stream replies keep request ownership");}
            var unstreamedScript=client.send(HttpRequest.newBuilder(active).header("Origin",origin)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"type\":\"command\",\"id\":\"script\",\"tabId\":\"b\",\"command\":\"script.execute\",\"payload\":{\"statements\":[{\"sql\":\"SELECT 1 FROM dual\"}]}}")).build(),HttpResponse.BodyHandlers.ofString());
            expect(unstreamedScript.statusCode(),406);
            expect(send(client,active,origin,"DELETE"),204);
            expect(send(client,active,origin,"PATCH"),410);
            URI reloaded = root.resolve("bridge/" + UUID.randomUUID());
            expect(send(client,reloaded,origin,"PUT"),204);
            expect(send(client,reloaded,origin,"DELETE"),204);
        }
        try(var restarted=new Main(TimeUnit.MILLISECONDS.toNanos(500),store)) {
            if(restarted.start().getPort()!=chosenPort)throw new AssertionError("Restart must preserve the browser origin for preferences and drafts");
        }
        System.out.println("Passed real HTTP heartbeat, abandoned expiry, cross-origin refusal, late commands, browser isolation, closure and reload checks.");
    }
}
