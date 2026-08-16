package de.pdinklag.mcstats.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
        final Set<Thread> webserverThreads = new HashSet<>();
        try (StaticWebserver server = new StaticWebserver(root, new WebserverOptions("127.0.0.1", 0, 2),
                new CollectingLogWriter())) {
            server.start();
            get(server, "/");

            // collect webserver worker threads that are now alive
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                if (!threadsBefore.contains(t) && t.getName().startsWith("MinecraftStats-webserver-")) {
                    webserverThreads.add(t);
                }
            }

            // guard: the pool must have materialized threads, otherwise this test proves nothing
            assertFalse(webserverThreads.isEmpty(), "No worker threads materialized; test cannot verify shutdown");
        }
        // server.close() ran via try-with-resources above; now wait for threads to die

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
        assertTrue(survivingNames.isEmpty(), "Worker threads did not shut down: " + survivingNames);
    }

    @Test
    void rejectsPathTraversal(@TempDir Path parent) throws Exception {
        Files.write(parent.resolve("secret.txt"), "top secret".getBytes(StandardCharsets.UTF_8));
        Path root = Files.createDirectories(parent.resolve("web"));
        Files.write(root.resolve("index.html"), "ok".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            // HttpClient collapses "/../" in the URI before sending, which would test the client
            // rather than the server, so send this one over a raw socket
            assertEquals(403, rawStatus(server, "/../secret.txt"));
            // the percent-encoded form survives HttpClient untouched
            assertEquals(403, get(server, "/%2e%2e/secret.txt").statusCode());
        }
    }

    /** Sends a request line verbatim, without any client-side URI normalization. */
    private int rawStatus(StaticWebserver server, String rawPath) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", server.getPort())) {
            socket.getOutputStream().write(
                    ("GET " + rawPath + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();

            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String statusLine = reader.readLine();
            assertNotNull(statusLine, "server closed the connection without sending a response");
            // e.g. "HTTP/1.1 403 Forbidden"
            return Integer.parseInt(statusLine.split(" ")[1]);
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS) // Files.createSymbolicLink requires elevated privileges/Developer Mode there
    void rejectsSymlinksThatEscapeTheDocumentRoot(@TempDir Path parent) throws Exception {
        Path outside = parent.resolve("secret.txt");
        Files.write(outside, "top secret".getBytes(StandardCharsets.UTF_8));
        Path root = Files.createDirectories(parent.resolve("web"));
        Files.createSymbolicLink(root.resolve("escape.txt"), outside);

        try (StaticWebserver server = serve(root)) {
            assertEquals(403, get(server, "/escape.txt").statusCode());
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS) // Files.createSymbolicLink requires elevated privileges/Developer Mode there
    void allowsSymlinksThatStayInsideTheDocumentRoot(@TempDir Path root) throws Exception {
        Files.write(root.resolve("real.txt"), "inside".getBytes(StandardCharsets.UTF_8));
        Files.createSymbolicLink(root.resolve("link.txt"), root.resolve("real.txt"));

        try (StaticWebserver server = serve(root)) {
            HttpResponse<byte[]> response = get(server, "/link.txt");
            assertEquals(200, response.statusCode());
            assertEquals("inside", new String(response.body(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void returns404ForADirectoryWithoutAnIndex(@TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("img"));
        Files.write(root.resolve("img/a.png"), new byte[] { 1, 2, 3 });

        try (StaticWebserver server = serve(root)) {
            // a directory listing must never be produced
            HttpResponse<byte[]> response = get(server, "/img/");
            assertEquals(404, response.statusCode());
            assertEquals(0, response.body().length);
        }
    }

    @Test
    void returns404ForAMissingFile(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "ok".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            assertEquals(404, get(server, "/nope.txt").statusCode());
        }
    }

    @Test
    void setsContentTypeByExtension(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "x".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(root.resolve("js"));
        Files.write(root.resolve("js/app.js"), "x".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("style.css"), "x".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("pic.png"), new byte[] { 1 });
        Files.write(root.resolve("face.woff2"), new byte[] { 1 });
        Files.write(root.resolve("odd.bin"), new byte[] { 1 });

        try (StaticWebserver server = serve(root)) {
            assertEquals("text/html; charset=utf-8", contentType(get(server, "/index.html")));
            assertEquals("text/javascript; charset=utf-8", contentType(get(server, "/js/app.js")));
            assertEquals("text/css; charset=utf-8", contentType(get(server, "/style.css")));
            assertEquals("image/png", contentType(get(server, "/pic.png")));
            assertEquals("font/woff2", contentType(get(server, "/face.woff2")));
            assertEquals("application/octet-stream", contentType(get(server, "/odd.bin")));
        }
    }

    @Test
    void servesGzipDataRawWithoutContentEncoding(@TempDir Path root) throws Exception {
        // the frontend fetches these as an arraybuffer and inflates them with pako itself
        byte[] gzipped = new byte[] { 0x1f, (byte) 0x8b, 0x08, 0x00, 0x11, 0x22, 0x33, 0x44 };
        Files.createDirectories(root.resolve("data"));
        Files.write(root.resolve("data/summary.json.gz"), gzipped);

        try (StaticWebserver server = serve(root)) {
            // real browsers always send Accept-Encoding: gzip; java.net.http.HttpClient does not
            // send it by default, so without this the test would stay green even if a contributor
            // added content negotiation that sets Content-Encoding when the client accepts gzip
            HttpResponse<byte[]> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort()
                            + "/data/summary.json.gz"))
                            .header("Accept-Encoding", "gzip, deflate, br").GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode());
            assertEquals("application/octet-stream", contentType(response));
            assertTrue(response.headers().firstValue("Content-Encoding").isEmpty(),
                    "Content-Encoding must not be set, or the browser inflates the body and pako then fails");
            assertArrayEquals(gzipped, response.body());
        }
    }

    @Test
    void rejectsMethodsOtherThanGetAndHead(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "x".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            HttpResponse<byte[]> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + "/"))
                            .POST(HttpRequest.BodyPublishers.ofString("x")).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(405, response.statusCode());
            assertEquals("GET, HEAD", response.headers().firstValue("Allow").orElse(null));
        }
    }

    @Test
    void headReturnsContentLengthButNoBody(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "hello world!".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            HttpResponse<byte[]> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + "/"))
                            .method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode());
            assertEquals(0, response.body().length);
            assertEquals("12", response.headers().firstValue("Content-Length").orElse(null));
        }
    }

    @Test
    void setsContentTypeForUppercaseExtensions(@TempDir Path root) throws Exception {
        Files.write(root.resolve("PIC.PNG"), new byte[] { 1 });
        Files.write(root.resolve("Style.CSS"), "x".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("DATA.JSON.GZ"), new byte[] { 1 });

        try (StaticWebserver server = serve(root)) {
            assertEquals("image/png", contentType(get(server, "/PIC.PNG")));
            assertEquals("text/css; charset=utf-8", contentType(get(server, "/Style.CSS")));
            assertEquals("application/octet-stream", contentType(get(server, "/DATA.JSON.GZ")));
        }
    }

    @Test
    void fallsBackToOctetStreamForExtensionlessFiles(@TempDir Path root) throws Exception {
        Files.write(root.resolve("LICENSE"), "MIT license text".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            assertEquals("application/octet-stream", contentType(get(server, "/LICENSE")));
        }
    }

    @Test
    void issuesAnETagAndAnswers304WhenItMatches(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "hello".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            HttpResponse<byte[]> first = get(server, "/");
            assertEquals(200, first.statusCode());
            String etag = first.headers().firstValue("ETag").orElse(null);
            assertNotNull(etag);
            assertNotNull(first.headers().firstValue("Last-Modified").orElse(null));

            HttpResponse<byte[]> second = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + "/"))
                            .header("If-None-Match", etag).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(304, second.statusCode());
            assertEquals(0, second.body().length);
        }
    }

    @Test
    void issuesANewETagWhenTheFileChanges(@TempDir Path root) throws Exception {
        Path index = root.resolve("index.html");
        Files.write(index, "hello".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            String before = get(server, "/").headers().firstValue("ETag").orElse(null);

            // a different length guarantees a different validator regardless of clock resolution
            Files.write(index, "hello again".getBytes(StandardCharsets.UTF_8));

            HttpResponse<byte[]> after = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + "/"))
                            .header("If-None-Match", before).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, after.statusCode());
            assertEquals("hello again", new String(after.body(), StandardCharsets.UTF_8));
            assertNotEquals(before, after.headers().firstValue("ETag").orElse(null));
        }
    }

    @Test
    void answers304ForIfModifiedSince(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "hello".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            String lastModified = get(server, "/").headers().firstValue("Last-Modified").orElse(null);
            assertNotNull(lastModified);

            HttpResponse<byte[]> second = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + "/"))
                            .header("If-Modified-Since", lastModified).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(304, second.statusCode());
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS) // Files.createSymbolicLink requires elevated privileges/Developer Mode there
    void returns404ForABrokenSymlinkAndKeepsServing(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "ok".getBytes(StandardCharsets.UTF_8));
        Files.createSymbolicLink(root.resolve("dangling.txt"), root.resolve("does-not-exist.txt"));

        try (StaticWebserver server = serve(root)) {
            assertEquals(404, get(server, "/dangling.txt").statusCode());
            // the server must still be healthy afterwards
            assertEquals(200, get(server, "/").statusCode());
        }
    }

    @Test
    void survivesManyConcurrentRequests(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "ok".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            java.util.List<java.util.concurrent.CompletableFuture<Integer>> pending = new java.util.ArrayList<>();
            for (int i = 0; i < 50; i++) {
                pending.add(client
                        .sendAsync(HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + server.getPort() + "/")).GET().build(),
                                HttpResponse.BodyHandlers.ofByteArray())
                        .thenApply(HttpResponse::statusCode));
            }
            for (java.util.concurrent.CompletableFuture<Integer> future : pending) {
                assertEquals(200, future.get());
            }
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS) // Files.createSymbolicLink requires elevated privileges/Developer Mode there
    void rejectsEscapingSymlinkAsADirectoryComponent(@TempDir Path parent) throws Exception {
        Path outside = Files.createDirectories(parent.resolve("outside"));
        Files.write(outside.resolve("secret.txt"), "top secret".getBytes(StandardCharsets.UTF_8));
        Path root = Files.createDirectories(parent.resolve("web"));
        Files.write(root.resolve("index.html"), "ok".getBytes(StandardCharsets.UTF_8));
        Files.createSymbolicLink(root.resolve("link"), outside);

        try (StaticWebserver server = serve(root)) {
            assertEquals(403, get(server, "/link/secret.txt").statusCode());
        }
    }

    @Test
    void rejectsEncodedSeparatorTraversal(@TempDir Path parent) throws Exception {
        Files.write(parent.resolve("secret.txt"), "top secret".getBytes(StandardCharsets.UTF_8));
        Path root = Files.createDirectories(parent.resolve("web"));
        Files.write(root.resolve("index.html"), "ok".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            // com.sun.net.httpserver decodes %2f the same as java.net.URI#getPath() does, turning
            // this into the ordinary "/../secret.txt" traversal attempt, so it hits the same
            // containment check and is rejected with 403 (verified empirically)
            int status = rawStatus(server, "/..%2fsecret.txt");
            assertEquals(403, status);
        }
    }

    @Test
    void toleratesAMalformedIfModifiedSinceHeader(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "hello".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            HttpResponse<byte[]> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + "/"))
                            .header("If-Modified-Since", "not-a-date").GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode());
            assertEquals("hello", new String(response.body(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void returns500ForAnEncodedNulByteAndKeepsServing(@TempDir Path root) throws Exception {
        Files.write(root.resolve("index.html"), "ok".getBytes(StandardCharsets.UTF_8));

        try (StaticWebserver server = serve(root)) {
            // java.net.URI#getPath() decodes %00 to a NUL character, which Path#resolve/normalize
            // reject with an unchecked InvalidPathException -- this is what the handle() RuntimeException
            // branch exists to catch. HttpClient delivers the raw request without rejecting the URI itself.
            assertEquals(500, get(server, "/a%00b").statusCode());
            // the server must still be healthy afterwards
            assertEquals(200, get(server, "/").statusCode());
        }
    }

    private static String contentType(HttpResponse<byte[]> response) {
        return response.headers().firstValue("Content-Type").orElse(null);
    }
}
