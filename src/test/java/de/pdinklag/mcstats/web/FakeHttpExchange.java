package de.pdinklag.mcstats.web;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;

/**
 * A minimal, deterministic stand-in for {@link HttpExchange} so {@link StaticFileHandler#handle}
 * can be driven without a real socket. Only the members the handler actually touches for a plain
 * GET/HEAD are meaningful; everything else throws so a test would fail loudly rather than silently
 * passing if a code path starts using something this fake does not model.
 */
class FakeHttpExchange extends HttpExchange {
    private final String method;
    private final URI uri;
    private final Headers requestHeaders = new Headers();
    private final Headers responseHeaders = new Headers();
    private int responseCode = -1;
    private IOException sendResponseHeadersFailure;
    private IOException responseBodyFailure;

    FakeHttpExchange(String method, URI uri) {
        this.method = method;
        this.uri = uri;
    }

    /**
     * Makes {@link #sendResponseHeaders} fail without ever recording a response code, the way a
     * real socket error before anything was written would leave {@code getResponseCode()} at -1.
     */
    void failSendResponseHeadersWith(IOException e) {
        this.sendResponseHeadersFailure = e;
    }

    /**
     * Makes writing to the response body fail, as it would for a client that disconnected right
     * after the headers already went out over the wire.
     */
    void failResponseBodyWith(IOException e) {
        this.responseBodyFailure = e;
    }

    @Override
    public Headers getRequestHeaders() {
        return requestHeaders;
    }

    @Override
    public Headers getResponseHeaders() {
        return responseHeaders;
    }

    @Override
    public URI getRequestURI() {
        return uri;
    }

    @Override
    public String getRequestMethod() {
        return method;
    }

    @Override
    public HttpContext getHttpContext() {
        throw new UnsupportedOperationException();
    }

    @Override
    public void close() {
        // no-op
    }

    @Override
    public InputStream getRequestBody() {
        throw new UnsupportedOperationException();
    }

    @Override
    public OutputStream getResponseBody() {
        return new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                if (responseBodyFailure != null) {
                    throw responseBodyFailure;
                }
                // discard -- nothing in these tests inspects the written bytes
            }
        };
    }

    @Override
    public void sendResponseHeaders(int rCode, long responseLength) throws IOException {
        if (sendResponseHeadersFailure != null) {
            throw sendResponseHeadersFailure;
        }
        this.responseCode = rCode;
    }

    @Override
    public InetSocketAddress getRemoteAddress() {
        throw new UnsupportedOperationException();
    }

    @Override
    public int getResponseCode() {
        return responseCode;
    }

    @Override
    public InetSocketAddress getLocalAddress() {
        throw new UnsupportedOperationException();
    }

    @Override
    public String getProtocol() {
        return "HTTP/1.1";
    }

    @Override
    public Object getAttribute(String name) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void setAttribute(String name, Object value) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void setStreams(InputStream i, OutputStream o) {
        throw new UnsupportedOperationException();
    }

    @Override
    public HttpPrincipal getPrincipal() {
        return null;
    }
}
