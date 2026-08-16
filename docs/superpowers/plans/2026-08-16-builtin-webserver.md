# Built-in Webserver Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let the MinecraftStats Bukkit plugin serve its own web frontend over HTTP when no webserver plugin (dynmap/BlueMap/squaremap) is installed, instead of disabling itself.

**Architecture:** A new `de.pdinklag.mcstats.web` package containing a static file server built on the JDK's `com.sun.net.httpserver`. It has no Bukkit imports. `MinecraftStatsPlugin` starts it only as a last-resort fallback, after the existing `documentRoot` and `PluginWebserver.find()` checks both come up empty.

**Tech Stack:** Java 8 source level, `jdk.httpserver` (JDK built-in, no new runtime dependency), Gradle, JUnit 5 (new, test-only).

**Spec:** `docs/superpowers/specs/2026-08-15-builtin-webserver-design.md`

## Global Constraints

- **Main sources must compile at `-source 1.8`** (`build.gradle:77-80`). No records, no `var`, no text blocks, no switch expressions in `src/main`. Lambdas and try-with-resources are fine.
- **Test sources are NOT constrained.** `sourceCompatibility` is set on the `compileJava` task only, so `compileTestJava` uses the toolchain default and may use `java.net.http.HttpClient` (Java 11+). Do not add a source level to `compileTestJava`.
- **No new runtime dependencies.** JUnit is `testImplementation` only. `jarPlugin`/`jarCli` bundle `sourceSets.main.runtimeClasspath` (`build.gradle:112`, `build.gradle:134`), so test dependencies never reach the jars.
- **`.gz` files are served as `application/octet-stream` and MUST NEVER carry `Content-Encoding: gzip`.** The frontend inflates them itself with pako; that header would make the browser inflate them first and pako would then fail.
- **Default port is 8474.** Not 8123 (dynmap), not 8100 (BlueMap), not 8080 (squaremap).
- **Precedence is fallback-only:** `documentRoot` → `PluginWebserver.find()` → built-in. Never reorder.
- New package is `de.pdinklag.mcstats.web` and must not import anything from `org.bukkit`.

---

### Task 1: Test infrastructure and WebserverOptions

**Files:**
- Modify: `build.gradle:20-24` (dependencies), append a `test` block
- Create: `src/main/java/de/pdinklag/mcstats/web/WebserverOptions.java`
- Test: `src/test/java/de/pdinklag/mcstats/web/WebserverOptionsTest.java`

**Interfaces:**
- Consumes: nothing
- Produces: `WebserverOptions(String bindAddress, int port, int threads)`, `getBindAddress()`, `getPort()`, `getThreads()`

Port `0` must be accepted — it means "pick an ephemeral port" and every later test relies on it.

- [ ] **Step 1: Add JUnit 5 to the build**

Replace the `dependencies` block at `build.gradle:20-24` with:

```groovy
dependencies {
    implementation 'org.json:json:20220924'
    compileOnly 'org.spigotmc:spigot-api:1.13.2-R0.1-SNAPSHOT'
    compileOnly 'net.skinsrestorer:skinsrestorer-api:15.0.0'
    testImplementation 'org.junit.jupiter:junit-jupiter:5.10.2'
    testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
}

test {
    useJUnitPlatform()
}
```

`junit-platform-launcher` is not optional on Gradle 9 — the test task fails to start without it.

- [ ] **Step 2: Write the failing test**

Create `src/test/java/de/pdinklag/mcstats/web/WebserverOptionsTest.java`:

```java
package de.pdinklag.mcstats.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WebserverOptionsTest {
    @Test
    void exposesTheValuesItWasGiven() {
        WebserverOptions options = new WebserverOptions("127.0.0.1", 8474, 4);
        assertEquals("127.0.0.1", options.getBindAddress());
        assertEquals(8474, options.getPort());
        assertEquals(4, options.getThreads());
    }

    @Test
    void allowsPortZeroForAnEphemeralPort() {
        assertEquals(0, new WebserverOptions("127.0.0.1", 0, 1).getPort());
    }

    @Test
    void rejectsInvalidValues() {
        assertThrows(IllegalArgumentException.class, () -> new WebserverOptions(null, 8474, 4));
        assertThrows(IllegalArgumentException.class, () -> new WebserverOptions("", 8474, 4));
        assertThrows(IllegalArgumentException.class, () -> new WebserverOptions("0.0.0.0", -1, 4));
        assertThrows(IllegalArgumentException.class, () -> new WebserverOptions("0.0.0.0", 65536, 4));
        assertThrows(IllegalArgumentException.class, () -> new WebserverOptions("0.0.0.0", 8474, 0));
    }
}
```

- [ ] **Step 3: Run the test to verify it fails**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.WebserverOptionsTest'`
Expected: FAIL — compilation error, `WebserverOptions` does not exist.

- [ ] **Step 4: Write the implementation**

Create `src/main/java/de/pdinklag/mcstats/web/WebserverOptions.java`:

```java
package de.pdinklag.mcstats.web;

/**
 * Immutable settings for {@link StaticWebserver}.
 *
 * This is a plain final class rather than a record on purpose: the main source set compiles at
 * -source 1.8 and records are a language feature, so a record would not compile here.
 */
public final class WebserverOptions {
    private final String bindAddress;
    private final int port;
    private final int threads;

    public WebserverOptions(String bindAddress, int port, int threads) {
        if (bindAddress == null || bindAddress.isEmpty()) {
            throw new IllegalArgumentException("bindAddress must not be empty");
        }
        // port 0 is legal and means "let the operating system pick a free port"
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port out of range: " + port);
        }
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be at least 1, but was: " + threads);
        }

        this.bindAddress = bindAddress;
        this.port = port;
        this.threads = threads;
    }

    public String getBindAddress() {
        return bindAddress;
    }

    public int getPort() {
        return port;
    }

    public int getThreads() {
        return threads;
    }
}
```

- [ ] **Step 5: Run the test to verify it passes**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.WebserverOptionsTest'`
Expected: PASS, 3 tests.

- [ ] **Step 6: Commit**

```bash
git add build.gradle src/main/java/de/pdinklag/mcstats/web/WebserverOptions.java src/test/java/de/pdinklag/mcstats/web/WebserverOptionsTest.java
git commit -m "Add JUnit 5 and the webserver options value type"
```

---

### Task 2: Serve a file, and release the port on close

**Files:**
- Create: `src/main/java/de/pdinklag/mcstats/web/StaticWebserver.java`
- Create: `src/main/java/de/pdinklag/mcstats/web/StaticFileHandler.java`
- Test: `src/test/java/de/pdinklag/mcstats/web/StaticWebserverTest.java`
- Test: `src/test/java/de/pdinklag/mcstats/web/CollectingLogWriter.java`

**Interfaces:**
- Consumes: `WebserverOptions` from Task 1; `de.pdinklag.mcstats.LogWriter` (`writeLine(String)`, `writeError(String, Throwable)`)
- Produces: `StaticWebserver(Path documentRoot, WebserverOptions options, LogWriter log)`, `start() throws IOException`, `getPort()`, `close()`. Package-private `StaticFileHandler(Path canonicalDocumentRoot, LogWriter log)`.

`close()` must shut the executor down as well as the server. `HttpServer.stop()` leaves the executor running, which leaks threads and a classloader reference on every `/reload`.

- [ ] **Step 1: Write the log writer test double**

Create `src/test/java/de/pdinklag/mcstats/web/CollectingLogWriter.java`:

```java
package de.pdinklag.mcstats.web;

import java.util.ArrayList;
import java.util.List;

import de.pdinklag.mcstats.LogWriter;

/** Captures log output so tests can assert on it. */
class CollectingLogWriter implements LogWriter {
    final List<String> lines = new ArrayList<>();
    final List<String> errors = new ArrayList<>();

    @Override
    public void writeLine(String line) {
        lines.add(line);
    }

    @Override
    public void writeError(String line, Throwable e) {
        errors.add(line + ": " + e);
    }
}
```

- [ ] **Step 2: Write the failing test**

Create `src/test/java/de/pdinklag/mcstats/web/StaticWebserverTest.java`:

```java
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

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
```

- [ ] **Step 3: Run the test to verify it fails**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.StaticWebserverTest'`
Expected: FAIL — compilation error, `StaticWebserver` does not exist.

- [ ] **Step 4: Write the handler**

Create `src/main/java/de/pdinklag/mcstats/web/StaticFileHandler.java`:

```java
package de.pdinklag.mcstats.web;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import de.pdinklag.mcstats.LogWriter;

/**
 * Serves static files from a document root. Every request the web frontend makes is a plain GET,
 * so there is deliberately nothing dynamic here.
 */
class StaticFileHandler implements HttpHandler {
    private static final String INDEX_FILE_NAME = "index.html";

    private final Path documentRoot;
    private final LogWriter log;

    /**
     * @param documentRoot the document root, already canonicalized by the caller
     * @param log the log to write handler errors to
     */
    StaticFileHandler(Path documentRoot, LogWriter log) {
        this.documentRoot = documentRoot;
        this.log = log;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            respond(exchange);
        } finally {
            exchange.close();
        }
    }

    private void respond(HttpExchange exchange) throws IOException {
        Path target = documentRoot.resolve(stripLeadingSlash(exchange.getRequestURI().getPath())).normalize();
        if (Files.isDirectory(target)) {
            target = target.resolve(INDEX_FILE_NAME);
        }
        if (!Files.isRegularFile(target)) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }

        final long size = Files.size(target);
        exchange.sendResponseHeaders(200, size);
        try (OutputStream out = exchange.getResponseBody()) {
            Files.copy(target, out);
        }
    }

    private static String stripLeadingSlash(String path) {
        return path.startsWith("/") ? path.substring(1) : path;
    }
}
```

The `log` field is unused at this point; Task 6 uses it. Leave it in place.

- [ ] **Step 5: Write the server**

Create `src/main/java/de/pdinklag/mcstats/web/StaticWebserver.java`:

```java
package de.pdinklag.mcstats.web;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpServer;

import de.pdinklag.mcstats.LogWriter;

/**
 * A minimal HTTP server for the MinecraftStats web frontend, so that the plugin does not depend on
 * another plugin's webserver.
 *
 * This uses com.sun.net.httpserver, which despite its package name is a supported, exported JDK API
 * (module jdk.httpserver) and needs no dependency and no --add-exports.
 */
public class StaticWebserver implements AutoCloseable {
    private final Path documentRoot;
    private final WebserverOptions options;
    private final LogWriter log;

    private HttpServer server;
    private ExecutorService executor;

    public StaticWebserver(Path documentRoot, WebserverOptions options, LogWriter log) {
        this.documentRoot = documentRoot;
        this.options = options;
        this.log = log;
    }

    /**
     * Binds the configured address and starts serving.
     * @throws IOException if the address cannot be bound, or the document root cannot be resolved
     */
    public void start() throws IOException {
        // canonicalize once, so the handler can cheaply check that resolved files stay inside
        final Path canonicalRoot = documentRoot.toRealPath();

        final HttpServer httpServer = HttpServer
                .create(new InetSocketAddress(options.getBindAddress(), options.getPort()), 0);
        httpServer.createContext("/", new StaticFileHandler(canonicalRoot, log));

        final ExecutorService pool = Executors.newFixedThreadPool(options.getThreads());
        httpServer.setExecutor(pool);
        httpServer.start();

        this.server = httpServer;
        this.executor = pool;

        log.writeLine("Webserver listening on http://" + options.getBindAddress() + ":" + getPort()
                + "/ serving " + canonicalRoot);
    }

    /**
     * @return the port actually bound, which differs from the configured one when that was 0
     */
    public int getPort() {
        return server != null ? server.getAddress().getPort() : options.getPort();
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        // HttpServer#stop does not touch the executor -- without this, the worker threads and a
        // reference to the plugin classloader survive every /reload
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }
}
```

- [ ] **Step 6: Run the tests to verify they pass**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.StaticWebserverTest'`
Expected: PASS, 3 tests.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/de/pdinklag/mcstats/web src/test/java/de/pdinklag/mcstats/web
git commit -m "Add a static webserver that serves files and releases its port on close"
```

---

### Task 3: Path resolution and containment

**Files:**
- Modify: `src/main/java/de/pdinklag/mcstats/web/StaticFileHandler.java`
- Test: `src/test/java/de/pdinklag/mcstats/web/StaticWebserverTest.java` (add tests)

**Interfaces:**
- Consumes: `StaticFileHandler(Path, LogWriter)` from Task 2
- Produces: no signature changes; adds 403 responses for anything resolving outside the document root

The symlink case is the point of this task. A lexical `normalize()` plus `startsWith` blocks `../` and `%2e%2e`, but it is purely textual and a symlink inside the document root pointing at `/etc` would still escape it.

- [ ] **Step 1: Write the failing tests**

Add these imports to `StaticWebserverTest.java`, needed by the raw-socket helper below:

```java
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Socket;
```

Then add to `StaticWebserverTest.java`:

```java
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
            // e.g. "HTTP/1.1 403 Forbidden"
            return Integer.parseInt(statusLine.split(" ")[1]);
        }
    }

    @Test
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
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.StaticWebserverTest'`
Expected: FAIL — `rejectsPathTraversal` and `rejectsSymlinksThatEscapeTheDocumentRoot` get 200 or 404 instead of 403.

- [ ] **Step 3: Replace `respond` with a containment-checked version**

In `StaticFileHandler.java`, replace the `respond` method and add `resolve`:

```java
    private void respond(HttpExchange exchange) throws IOException {
        final Path target = resolve(exchange.getRequestURI().getPath());
        if (target == null) {
            exchange.sendResponseHeaders(403, -1);
            return;
        }
        if (!Files.isRegularFile(target)) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }

        final long size = Files.size(target);
        exchange.sendResponseHeaders(200, size);
        try (OutputStream out = exchange.getResponseBody()) {
            Files.copy(target, out);
        }
    }

    /**
     * Resolves a request path against the document root.
     * @param requestPath the path from the request URI
     * @return the file to serve, or null if the request escapes the document root
     */
    private Path resolve(String requestPath) throws IOException {
        Path target = documentRoot.resolve(stripLeadingSlash(requestPath)).normalize();
        if (Files.isDirectory(target)) {
            target = target.resolve(INDEX_FILE_NAME);
        }
        if (!Files.exists(target)) {
            // nothing to canonicalize; the caller turns this into a 404
            return target.startsWith(documentRoot) ? target : null;
        }

        // normalize() is purely lexical and does not follow symlinks, so canonicalize before
        // deciding whether the target really is inside the document root
        final Path canonical = target.toRealPath();
        return canonical.startsWith(documentRoot) ? canonical : null;
    }
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.StaticWebserverTest'`
Expected: PASS, 8 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/de/pdinklag/mcstats/web/StaticFileHandler.java src/test/java/de/pdinklag/mcstats/web/StaticWebserverTest.java
git commit -m "Reject requests that resolve outside the document root, including via symlinks"
```

---

### Task 4: Methods and content types

**Files:**
- Modify: `src/main/java/de/pdinklag/mcstats/web/StaticFileHandler.java`
- Test: `src/test/java/de/pdinklag/mcstats/web/StaticWebserverTest.java` (add tests)

**Interfaces:**
- Consumes: `StaticFileHandler` from Task 3
- Produces: no signature changes; adds `Content-Type`, `405 + Allow`, and `HEAD` support

The gzip assertion here is the single most important test in this plan. `Content-Encoding: gzip` on a `.gz` file would make the browser inflate it, after which pako fails on already-inflated bytes and the whole frontend breaks.

- [ ] **Step 1: Write the failing tests**

Add to `StaticWebserverTest.java`:

```java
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
            HttpResponse<byte[]> response = get(server, "/data/summary.json.gz");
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

    private static String contentType(HttpResponse<byte[]> response) {
        return response.headers().firstValue("Content-Type").orElse(null);
    }
```

Add these imports to the test file:

```java
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.StaticWebserverTest'`
Expected: FAIL — no `Content-Type` header is sent, `POST` returns 200 instead of 405.

- [ ] **Step 3: Add the content type table and method handling**

In `StaticFileHandler.java`, add these imports:

```java
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
```

Add the fields next to `INDEX_FILE_NAME`:

```java
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
    private static final Map<String, String> CONTENT_TYPES = createContentTypes();

    private static Map<String, String> createContentTypes() {
        final Map<String, String> types = new HashMap<>();
        types.put("html", "text/html; charset=utf-8");
        types.put("js", "text/javascript; charset=utf-8");
        types.put("css", "text/css; charset=utf-8");
        types.put("json", "application/json; charset=utf-8");
        types.put("png", "image/png");
        types.put("gif", "image/gif");
        types.put("woff2", "font/woff2");
        types.put("txt", "text/plain; charset=utf-8");
        // NOTE: .gz is deliberately a plain binary type and must NEVER be paired with
        // Content-Encoding: gzip -- the frontend fetches these as an arraybuffer and inflates
        // them with pako, so letting the browser inflate them first breaks the whole page.
        types.put("gz", DEFAULT_CONTENT_TYPE);
        return Collections.unmodifiableMap(types);
    }

    private static String contentTypeOf(Path path) {
        final String name = path.getFileName().toString();
        final int dot = name.lastIndexOf('.');
        if (dot < 0) {
            return DEFAULT_CONTENT_TYPE;
        }
        final String extension = name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        final String type = CONTENT_TYPES.get(extension);
        return type != null ? type : DEFAULT_CONTENT_TYPE;
    }
```

Replace `respond` with:

```java
    private void respond(HttpExchange exchange) throws IOException {
        final String method = exchange.getRequestMethod();
        final boolean head = "HEAD".equals(method);
        if (!head && !"GET".equals(method)) {
            exchange.getResponseHeaders().set("Allow", "GET, HEAD");
            exchange.sendResponseHeaders(405, -1);
            return;
        }

        final Path target = resolve(exchange.getRequestURI().getPath());
        if (target == null) {
            exchange.sendResponseHeaders(403, -1);
            return;
        }
        if (!Files.isRegularFile(target)) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }

        final long size = Files.size(target);
        exchange.getResponseHeaders().set("Content-Type", contentTypeOf(target));

        if (head) {
            // setting the header explicitly and passing -1 sends the length without a body;
            // this was verified against the JDK server rather than assumed
            exchange.getResponseHeaders().set("Content-Length", Long.toString(size));
            exchange.sendResponseHeaders(200, -1);
            return;
        }

        exchange.sendResponseHeaders(200, size);
        try (OutputStream out = exchange.getResponseBody()) {
            Files.copy(target, out);
        }
    }
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.StaticWebserverTest'`
Expected: PASS, 12 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/de/pdinklag/mcstats/web/StaticFileHandler.java src/test/java/de/pdinklag/mcstats/web/StaticWebserverTest.java
git commit -m "Send content types, support HEAD and reject other methods"
```

---

### Task 5: Conditional requests

**Files:**
- Modify: `src/main/java/de/pdinklag/mcstats/web/StaticFileHandler.java`
- Test: `src/test/java/de/pdinklag/mcstats/web/StaticWebserverTest.java` (add tests)

**Interfaces:**
- Consumes: `StaticFileHandler` from Task 4
- Produces: no signature changes; adds `ETag`, `Last-Modified`, and 304 handling

The validator is size plus modification time, the scheme nginx uses. No file reads, no hashing. This is what turns a 2.4 MB repeat page load into a few KB of 304s.

- [ ] **Step 1: Write the failing tests**

Add to `StaticWebserverTest.java`:

```java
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
```

Add these imports to the test file:

```java
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.StaticWebserverTest'`
Expected: FAIL — no `ETag` header is sent, so `assertNotNull(etag)` fails.

- [ ] **Step 3: Add conditional handling**

In `StaticFileHandler.java`, add these imports:

```java
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
```

Add the formatter field:

```java
    private static final DateTimeFormatter HTTP_DATE = DateTimeFormatter.RFC_1123_DATE_TIME
            .withZone(ZoneId.of("GMT")).withLocale(Locale.US);
```

Insert this block in `respond`, immediately after the `Content-Type` line and before the `if (head)` block:

```java
        final long modifiedMillis = Files.getLastModifiedTime(target).toMillis();
        final String etag = "\"" + Long.toHexString(size) + "-" + Long.toHexString(modifiedMillis) + "\"";
        exchange.getResponseHeaders().set("ETag", etag);
        exchange.getResponseHeaders().set("Last-Modified", HTTP_DATE.format(Instant.ofEpochMilli(modifiedMillis)));

        if (isNotModified(exchange, etag, modifiedMillis)) {
            exchange.sendResponseHeaders(304, -1);
            return;
        }
```

Add the helper method:

```java
    /**
     * Decides whether the client's cached copy is still current.
     * If-None-Match takes precedence over If-Modified-Since, as required by HTTP.
     */
    private static boolean isNotModified(HttpExchange exchange, String etag, long modifiedMillis) {
        final String ifNoneMatch = exchange.getRequestHeaders().getFirst("If-None-Match");
        if (ifNoneMatch != null) {
            for (String candidate : ifNoneMatch.split(",")) {
                final String trimmed = candidate.trim();
                if (trimmed.equals("*") || trimmed.equals(etag)) {
                    return true;
                }
            }
            return false;
        }

        final String ifModifiedSince = exchange.getRequestHeaders().getFirst("If-Modified-Since");
        if (ifModifiedSince != null) {
            try {
                final long since = Instant.from(HTTP_DATE.parse(ifModifiedSince)).toEpochMilli();
                // HTTP dates have one-second resolution, so compare at that granularity
                return modifiedMillis / 1000L <= since / 1000L;
            } catch (DateTimeParseException e) {
                // a malformed date simply means "send the whole thing"
                return false;
            }
        }

        return false;
    }
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.StaticWebserverTest'`
Expected: PASS, 15 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/de/pdinklag/mcstats/web/StaticFileHandler.java src/test/java/de/pdinklag/mcstats/web/StaticWebserverTest.java
git commit -m "Answer conditional requests with 304 using ETag and Last-Modified"
```

---

### Task 6: The handler must never take the server down

**Files:**
- Modify: `src/main/java/de/pdinklag/mcstats/web/StaticFileHandler.java`
- Test: `src/test/java/de/pdinklag/mcstats/web/StaticWebserverTest.java` (add tests)

**Interfaces:**
- Consumes: `StaticFileHandler` from Task 5
- Produces: no signature changes; the handler now swallows client disconnects and converts unexpected errors into 500

A broken symlink is the concrete case: `toRealPath()` throws `NoSuchFileException`, which currently escapes `resolve` and produces a stack trace instead of a 404.

- [ ] **Step 1: Write the failing tests**

Add to `StaticWebserverTest.java`:

```java
    @Test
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
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.StaticWebserverTest'`
Expected: FAIL — `returns404ForABrokenSymlinkAndKeepsServing` fails because `NoSuchFileException` escapes and no response is sent.

- [ ] **Step 3: Make `resolve` tolerate unresolvable targets**

In `StaticFileHandler.java`, replace the canonicalization block at the end of `resolve` with:

```java
        // normalize() is purely lexical and does not follow symlinks, so canonicalize before
        // deciding whether the target really is inside the document root
        final Path canonical;
        try {
            canonical = target.toRealPath();
        } catch (IOException e) {
            // broken symlink, or the file vanished between the checks above and now
            return target.startsWith(documentRoot) ? target : null;
        }
        return canonical.startsWith(documentRoot) ? canonical : null;
```

Because the returned path does not exist, the `Files.isRegularFile` check in `respond` turns it into a 404.

- [ ] **Step 4: Harden `handle`**

Replace `handle` in `StaticFileHandler.java` with:

```java
    @Override
    public void handle(HttpExchange exchange) {
        try {
            respond(exchange);
        } catch (IOException e) {
            // the client went away mid-transfer; with over 200 images per page load this is
            // routine and must not fill the server console with stack traces
        } catch (RuntimeException e) {
            log.writeError("failed to serve " + exchange.getRequestURI(), e);
            sendErrorQuietly(exchange);
        } finally {
            exchange.close();
        }
    }

    private static void sendErrorQuietly(HttpExchange exchange) {
        try {
            exchange.sendResponseHeaders(500, -1);
        } catch (IOException e) {
            // headers were already sent, or the client is gone; nothing useful left to do
        }
    }
```

Note that `handle` no longer declares `throws IOException`. That is legal, because narrowing a thrown-exception list is allowed when overriding.

- [ ] **Step 5: Run the tests to verify they pass**

Run: `gradle test --tests 'de.pdinklag.mcstats.web.StaticWebserverTest'`
Expected: PASS, 17 tests.

- [ ] **Step 6: Run the whole suite and build the jars**

Run: `gradle build`
Expected: BUILD SUCCESSFUL, 20 tests passing.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/de/pdinklag/mcstats/web/StaticFileHandler.java src/test/java/de/pdinklag/mcstats/web/StaticWebserverTest.java
git commit -m "Keep the webserver alive through disconnects and unresolvable paths"
```

---

### Task 7: Configuration

**Files:**
- Modify: `config/plugin/config.yml` (append a `webserver` block)
- Modify: `src/main/java/de/pdinklag/mcstats/bukkit/BukkitConfig.java`
- Modify: `README.md` (the "for the plugin only" settings list)

**Interfaces:**
- Consumes: `WebserverOptions` from Task 1
- Produces: `BukkitConfig.isWebserverEnabled()` returning `boolean`, `BukkitConfig.getWebserverOptions()` returning `WebserverOptions`. Task 8 calls both.

There is no unit test here: constructing a `BukkitConfig` needs a live Bukkit `Plugin`. Task 8 verifies it end to end against a real server.

- [ ] **Step 1: Add the config block**

Append to `config/plugin/config.yml`:

```yaml
webserver:
  # Serve the statistics directly, so that no other webserver is needed.
  # This is only used if data.documentRoot is not set AND no supported webserver plugin
  # (dynmap, BlueMap, squaremap) is installed. If either of those applies, this whole section
  # is ignored and nothing is served by the plugin itself.
  enabled: true
  # The port to listen on. The default avoids the supported webserver plugins, which use
  # 8123 (dynmap), 8100 (BlueMap) and 8080 (squaremap).
  port: 8474
  # The address to bind to. Use "127.0.0.1" to only accept connections from the server machine
  # itself, e.g. when putting a reverse proxy in front of it.
  bindAddress: "0.0.0.0"
  # The number of threads used to serve requests.
  threads: 4
```

- [ ] **Step 2: Read the settings in BukkitConfig**

In `src/main/java/de/pdinklag/mcstats/bukkit/BukkitConfig.java`, add the import:

```java
import de.pdinklag.mcstats.web.WebserverOptions;
```

Add the fields next to `webSubdir`:

```java
    private static final String DEFAULT_BIND_ADDRESS = "0.0.0.0";
    private static final int DEFAULT_PORT = 8474;
    private static final int DEFAULT_THREADS = 4;

    private boolean webserverEnabled = true;
    private WebserverOptions webserverOptions = new WebserverOptions(DEFAULT_BIND_ADDRESS, DEFAULT_PORT,
            DEFAULT_THREADS);
```

Add this immediately after the `webSubdir = ...` line in the constructor:

```java
        webserverEnabled = bukkitConfig.getBoolean("webserver.enabled", webserverEnabled);
        try {
            webserverOptions = new WebserverOptions(
                    bukkitConfig.getString("webserver.bindAddress", DEFAULT_BIND_ADDRESS),
                    bukkitConfig.getInt("webserver.port", DEFAULT_PORT),
                    bukkitConfig.getInt("webserver.threads", DEFAULT_THREADS));
        } catch (IllegalArgumentException e) {
            // a bad value must not stop the plugin from loading -- fall back to the defaults
            plugin.getLogger().warning("Invalid webserver settings (" + e.getMessage()
                    + "), falling back to " + DEFAULT_BIND_ADDRESS + ":" + DEFAULT_PORT);
        }
```

Add the accessors next to `getWebSubdir()`:

```java
    public boolean isWebserverEnabled() {
        return webserverEnabled;
    }

    public WebserverOptions getWebserverOptions() {
        return webserverOptions;
    }
```

- [ ] **Step 3: Verify it compiles**

Run: `gradle build`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Document the settings**

In `README.md`, in the list introduced by "The following settings are **for the plugin only**:", add these bullets directly after the `data → worldPath` entry:

```markdown
* **`webserver → enabled`**: If set to `true`, *MinecraftStats* runs its own small webserver so that no other plugin is needed to view the statistics. This only applies if `data → documentRoot` is `null` **and** no supported webserver plugin was found; if either of those provides a document root, this setting is ignored. The statistics are then served at `http://<your server>:<port>/`.
* **`webserver → port`**: The port the built-in webserver listens on. The default of `8474` deliberately avoids the ports used by the supported webserver plugins: 8123 (dynmap), 8100 (BlueMap) and 8080 (squaremap).
* **`webserver → bindAddress`**: The address the built-in webserver binds to. The default of `0.0.0.0` accepts connections from anywhere. Set this to `127.0.0.1` to only accept connections from the server machine itself, which is what you want when a reverse proxy sits in front of it.
* **`webserver → threads`**: The number of threads the built-in webserver uses to serve requests.

:warning: The built-in webserver speaks plain HTTP and has no access control, the same as the map plugins it substitutes for. If you need HTTPS or authentication, bind it to `127.0.0.1` and put a reverse proxy in front of it.
```

- [ ] **Step 5: Commit**

```bash
git add config/plugin/config.yml src/main/java/de/pdinklag/mcstats/bukkit/BukkitConfig.java README.md
git commit -m "Add configuration for the built-in webserver"
```

---

### Task 8: Wire it into the plugin lifecycle

**Files:**
- Modify: `src/main/java/de/pdinklag/mcstats/bukkit/MinecraftStatsPlugin.java`
- Modify: `scripts/test-server.sh:196-204`

**Interfaces:**
- Consumes: `StaticWebserver` from Task 2, `BukkitConfig.isWebserverEnabled()` and `getWebserverOptions()` from Task 7
- Produces: the finished feature; nothing depends on it

The server starts in `onUnpackComplete()`, not `onEnable()`. `UnpackTask` extracts the frontend asynchronously, so binding earlier would expose a half-populated directory.

- [ ] **Step 1: Rewrite MinecraftStatsPlugin**

Replace the whole of `src/main/java/de/pdinklag/mcstats/bukkit/MinecraftStatsPlugin.java` with:

```java
package de.pdinklag.mcstats.bukkit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.bukkit.plugin.java.JavaPlugin;

import de.pdinklag.mcstats.util.MinecraftServerUtils;
import de.pdinklag.mcstats.web.StaticWebserver;

/**
 * The entry point of the MinecraftStats Bukkit plugin.
 */
public class MinecraftStatsPlugin extends JavaPlugin {
    private static final long TICKS_PER_MINUTE = 60L * MinecraftServerUtils.TICKS_PER_SECOND;
    private static final String BUILTIN_WEB_DIRNAME = "web";

    BukkitConfig config;
    private BukkitUpdater updater;
    private BukkitUpdateTask updateTask;
    private StaticWebserver webserver;
    private boolean serveOurselves = false;

    @Override
    public void onEnable() {
        // load config
        saveDefaultConfig();
        config = new BukkitConfig(this);

        // detect webserver if necessary
        if (config.getDocumentRoot() == null) {
            final PluginWebserver webserver = PluginWebserver.find(getServer());
            if (webserver != null) {
                getLogger().info(
                        "Exporting to auto-detected webserver document root: " + webserver.getDocumentRoot().toAbsolutePath());

                final Path documentRoot = webserver.getDocumentRoot().resolve(config.getWebSubdir());
                config.setDocumentRoot(documentRoot);
            } else if (config.isWebserverEnabled()) {
                // no other webserver is available, so serve the statistics ourselves
                final Path documentRoot = getDataFolder().toPath().resolve(BUILTIN_WEB_DIRNAME);
                getLogger().info("No webserver plugin found -- using the built-in webserver with document root: "
                        + documentRoot.toAbsolutePath());

                config.setDocumentRoot(documentRoot);
                serveOurselves = true;
            } else {
                getLogger().warning(
                        "No document root specified -- please state one explictly in the configuration, install a supported plugin featuring a webserver, or enable the built-in webserver!");
                return;
            }
        }

        // unpack what's necessary and then continue
        new UnpackTask(this, config).runTaskAsynchronously(this);
    }

    void onUnpackComplete() {
        // start the webserver only now, so that it never serves a half-unpacked document root
        if (serveOurselves) {
            startWebserver();
        }

        updater = new BukkitUpdater(this, config, new LoggerLogWriter(getLogger()));
        updateTask = new BukkitUpdateTask(updater);
        updateTask.runTaskTimerAsynchronously(this, 0, TICKS_PER_MINUTE * config.getUpdateInterval());
    }

    private void startWebserver() {
        final Path documentRoot = config.getDocumentRoot();
        final StaticWebserver started = new StaticWebserver(documentRoot, config.getWebserverOptions(),
                new LoggerLogWriter(getLogger()));
        try {
            // the document root may not exist yet if web files were not unpacked
            Files.createDirectories(documentRoot);
            started.start();
            webserver = started;
        } catch (IOException e) {
            // failing to serve must not stop the statistics from being collected and written
            getLogger().warning("Failed to start the built-in webserver on "
                    + config.getWebserverOptions().getBindAddress() + ":" + config.getWebserverOptions().getPort()
                    + " (" + e + ") -- statistics are still being collected and written to "
                    + documentRoot.toAbsolutePath());
        }
    }

    @Override
    public void onDisable() {
        if (updateTask != null) {
            updateTask.cancel();
        }
        if (webserver != null) {
            webserver.close();
            webserver = null;
        }
    }
}
```

- [ ] **Step 2: Make the test script exercise the fallback**

In `scripts/test-server.sh`, replace lines 196-204 (the `else` branch that writes an explicit document root) with:

```bash
    else
        # No map plugin installed, so the plugin's own webserver takes over. Leave
        # documentRoot null on purpose - that fallback path is what we want to test.
        doc_root="null"
        WEBROOT="${SERVER_DIR}/plugins/MinecraftStats/web"
        STATS_URL="http://localhost:8474/"
    fi
```

- [ ] **Step 3: Build and start a test server with no map plugin**

Run:

```bash
gradle build
./scripts/test-server.sh --no-bluemap --fresh
```

Expected in the log: `No webserver plugin found -- using the built-in webserver with document root: ...` followed by `[MinecraftStats] Webserver listening on http://0.0.0.0:8474/ ...` and later `Web frontend updated.`

- [ ] **Step 4: Verify it end to end**

With the server running, in another shell:

```bash
curl -s -o /dev/null -w 'index: %{http_code} %{content_type}\n' http://localhost:8474/
curl -s -D - -o /tmp/summary.gz http://localhost:8474/data/summary.json.gz | grep -iE '^HTTP|content-type|content-encoding'
xxd -l 2 /tmp/summary.gz            # expect: 1f8b
gunzip -c /tmp/summary.gz | head -c 60; echo
ETAG=$(curl -s -D - -o /dev/null http://localhost:8474/js/mcstats.min.js | grep -i '^etag' | tr -d '\r' | cut -d' ' -f2)
curl -s -o /dev/null -w '304 check: %{http_code}\n' -H "If-None-Match: $ETAG" http://localhost:8474/js/mcstats.min.js
curl -s -o /dev/null -w 'traversal: %{http_code}\n' --path-as-is http://localhost:8474/../../server.properties
```

Expected: `index: 200 text/html; charset=utf-8`; no `content-encoding` header on the `.gz`; `1f8b`; valid JSON; `304 check: 304`; `traversal: 403`.

- [ ] **Step 5: Confirm the page works in a browser**

Open `http://localhost:8474/` and confirm the statistics page renders rather than hanging on the loading screen. A hang means the `.gz` handling is wrong.

- [ ] **Step 6: Confirm BlueMap still takes precedence**

Run:

```bash
./scripts/test-server.sh --fresh
```

Expected: the log shows `Exporting to auto-detected webserver document root: .../bluemap/web/stats` and **no** `Webserver listening` line. Nothing must be bound on 8474.

- [ ] **Step 7: Stop the test server and commit**

```bash
pkill -f "jar paper.jar"
git add src/main/java/de/pdinklag/mcstats/bukkit/MinecraftStatsPlugin.java scripts/test-server.sh
git commit -m "Serve the statistics with the built-in webserver when no other one is available"
```

---

## Self-review notes

**Spec coverage.** Every section of the spec maps to a task: architecture and options type → Tasks 1-2; lifecycle and precedence → Task 8; request handling (methods, resolution, path safety, caching, content types, the gzip rule) → Tasks 3-5; failure modes → Tasks 6 and 8 Step 1; configuration → Task 7; the test-server.sh change → Task 8 Step 2; the testing section's enumerated cases → Tasks 2-6.

**Deliberately not covered by an automated test:** the "client disconnects mid-transfer" and "port already bound" failure modes. Both need racy or privileged setups that would make the suite flaky; they are handled in code (Task 6 Step 4, Task 8 Step 1) and exercised by review.

**Naming consistency.** `StaticWebserver.start()`/`close()`/`getPort()`, `StaticFileHandler.resolve()`/`respond()`/`contentTypeOf()`/`isNotModified()`, `BukkitConfig.isWebserverEnabled()`/`getWebserverOptions()`, `WebserverOptions.getBindAddress()`/`getPort()`/`getThreads()` are used identically everywhere they appear.
