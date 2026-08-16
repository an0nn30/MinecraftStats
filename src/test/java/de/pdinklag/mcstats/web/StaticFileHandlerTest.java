package de.pdinklag.mcstats.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Targeted tests for the log-guard in {@link StaticFileHandler#handle}: a failure before any
 * response was sent must be logged -- the client got silence, so the console must not also be
 * silent -- while a failure after headers already went out is the routine mid-transfer disconnect
 * (over 200 requests per page load) and must stay quiet.
 *
 * These go through a {@link FakeHttpExchange} rather than a real socket. Reproducing an IOException
 * out of Files.size()/Files.getLastModifiedTime() deterministically would require racing a delete
 * against the handler thread with no ordering guarantee, which is exactly the kind of flaky test
 * this suite avoids; driving handle() directly sidesteps that entirely.
 */
class StaticFileHandlerTest {
    @Test
    void logsWhenTheFailureHappensBeforeAnyResponseWasSent(@TempDir Path root) throws IOException {
        Files.write(root.resolve("index.html"), "hi".getBytes(StandardCharsets.UTF_8));
        CollectingLogWriter log = new CollectingLogWriter();
        StaticFileHandler handler = new StaticFileHandler(root.toRealPath(), log);

        FakeHttpExchange exchange = new FakeHttpExchange("GET", URI.create("/index.html"));
        exchange.failSendResponseHeadersWith(
                new IOException("simulated: connection reset before any header was sent"));

        handler.handle(exchange);

        assertEquals(-1, exchange.getResponseCode(),
                "the fake never recorded a response code, matching a real socket that never sent one");
        assertEquals(1, log.errors.size(), "a failure before any response was sent must be logged");
    }

    @Test
    void staysQuietWhenTheFailureHappensAfterHeadersWereSent(@TempDir Path root) throws IOException {
        Files.write(root.resolve("index.html"), "hi".getBytes(StandardCharsets.UTF_8));
        CollectingLogWriter log = new CollectingLogWriter();
        StaticFileHandler handler = new StaticFileHandler(root.toRealPath(), log);

        FakeHttpExchange exchange = new FakeHttpExchange("GET", URI.create("/index.html"));
        exchange.failResponseBodyWith(new IOException("simulated: client disconnected mid-transfer"));

        handler.handle(exchange);

        assertEquals(200, exchange.getResponseCode(), "sendResponseHeaders succeeded before the simulated disconnect");
        assertTrue(log.errors.isEmpty(), "a disconnect after headers were sent is routine and must not be logged");
    }
}
