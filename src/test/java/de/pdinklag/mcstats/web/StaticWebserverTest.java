package de.pdinklag.mcstats.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StaticWebserverTest {
    private final HttpClient client = HttpClient.newHttpClient();

    private StaticWebserver serve(Path root) throws IOException {
        StaticWebserver server = new StaticWebserver(root, new WebserverOptions("127.0.0.1", 0, 2),
                new CollectingLogWriter());
        server.start();
        return server;
    }

    private HttpResponse<byte[]> get(StaticWebserver server, String path) throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + path)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void servesIndexHtmlAtTheRoot(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "<h1>stats</h1>".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            HttpResponse<byte[]> response = get(server, "/");
            assertEquals(200, response.statusCode());
            assertEquals("<h1>stats</h1>", new String(response.body(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void servesANestedFile(@TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("js"));
        Files.write(root.resolve("js/app.js"), "console.log(1)".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            assertEquals(200, get(server, "/js/app.js").statusCode());
        }
    }

    @Test
    void closeReleasesThePort(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "x".getBytes(StandardCharsets.UTF_8));

        // bind an explicit free port so we can prove it is usable again afterwards
        int port;
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }

        StaticWebserver server = new StaticWebserver(root, new WebserverOptions("127.0.0.1", port, 1),
                new CollectingLogWriter());
        server.start();
        server.close();

        // if close() failed to release the socket this throws BindException
        try (ServerSocket rebind = new ServerSocket(port)) {
            assertTrue(rebind.isBound());
        }
    }

    @Test
    void closeShutsDownTheWorkerThreads(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "test".getBytes(StandardCharsets.UTF_8));

        // snapshot existing threads
        final Set<Thread> threadsBefore = new HashSet<>(Thread.getAllStackTraces().keySet());

        // start server and issue a request to materialize the thread pool
        StaticWebserver server = new StaticWebserver(root, new WebserverOptions("127.0.0.1", 0, 2),
                new CollectingLogWriter());
        server.start();
        get(server, "/");

        // collect webserver worker threads that are now alive
        final Set<Thread> webserverThreads = new HashSet<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (!threadsBefore.contains(t) && t.getName().startsWith("MinecraftStats-webserver-")) {
                webserverThreads.add(t);
            }
        }

        // guard: the pool must have materialized threads, otherwise this test proves nothing
        assertTrue(!webserverThreads.isEmpty(), "No worker threads materialized; test cannot verify shutdown");

        // close the server and wait for threads to die
        server.close();

        final long deadline = System.currentTimeMillis() + 5000; // 5 second timeout
        while (System.currentTimeMillis() < deadline) {
            final Set<Thread> stillAlive = new HashSet<>();
            for (Thread t : webserverThreads) {
                if (t.isAlive()) {
                    stillAlive.add(t);
                }
            }
            if (stillAlive.isEmpty()) {
                return; // all threads shut down successfully
            }
            Thread.sleep(20); // poll every 20ms
        }

        // if we reach here, threads did not shut down in time
        final Set<String> survivingNames = new HashSet<>();
        for (Thread t : webserverThreads) {
            if (t.isAlive()) {
                survivingNames.add(t.getName());
            }
        }
        assertFalse(!survivingNames.isEmpty(), "Worker threads did not shut down: " + survivingNames);
    }
}
