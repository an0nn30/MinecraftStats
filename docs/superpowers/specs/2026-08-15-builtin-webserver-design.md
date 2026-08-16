# Built-in webserver for the MinecraftStats plugin

**Date:** 2026-08-15
**Status:** Approved for implementation

## Problem

The plugin cannot serve its own web frontend. It writes static files to a
`documentRoot` and relies on another plugin — dynmap, BlueMap or squaremap — to
serve them. When none of those is installed and no `documentRoot` is configured,
`MinecraftStatsPlugin.onEnable` logs a warning and returns, so the plugin
collects nothing and serves nothing.

A fresh install therefore does nothing at all until the admin either installs a
map plugin or reads the documentation carefully enough to configure a document
root by hand. Requiring a map plugin to look at statistics is a poor trade.

## Goals

- Serve the frontend with no external webserver plugin installed.
- Change nothing for existing setups that already work.
- Add no new dependencies.
- Keep the door open for the CLI to reuse the same server later.

## Non-goals

- TLS. Plain HTTP only, matching every supported map plugin. Operators who want
  HTTPS put a reverse proxy in front.
- Authentication or access control.
- Dynamic endpoints or an API. Every request the frontend makes is a static GET.
- A CLI `--serve` flag. The server is written so this stays cheap to add, but it
  is not built or tested here.

## Decisions

### Serve with the JDK's `com.sun.net.httpserver`

Rejected alternatives:

- **Reuse Paper's embedded Netty.** No new dependencies and excellent
  performance, but it requires reaching into server internals that change
  between versions. The layout breakage that motivated the `worldPath` work is
  the same class of problem; coupling to internals invites it deliberately, to
  buy performance that serving 2.4 MB of static files does not need.
- **Shade Jetty or NanoHTTPD.** Provides caching, ranges and MIME handling for
  free, at the cost of jar size and relocation. Shading inside Bukkit's
  per-plugin classloaders is a known source of obscure conflicts, and the
  requirement is too small to justify it.

Despite the package name, `com.sun.net.httpserver` is a supported, exported JDK
API (module `jdk.httpserver`), not an internal like `sun.misc.Unsafe`. It needs
no `--add-exports` and produces no illegal-access warnings.

A throwaway spike confirmed the approach on Paper 26.1.2 before this design was
written. See "Spike evidence" below.

### Fallback only

The server activates only where the plugin currently gives up:

```
data.documentRoot set?       -> use it,           no server
PluginWebserver.find() hit?  -> use its webroot,  no server
webserver.enabled?           -> dataFolder/web,   START SERVER
otherwise                    -> warn and return   (unchanged)
```

Existing installations are unaffected. Anyone running BlueMap today sees
identical behavior after upgrading, and their stats URL does not move. This is
why `enabled` can default to `true` safely: for those users the setting is
inert.

### Direct exposure on its own port

Binds `0.0.0.0` by default and is reached at `http://<server>:<port>/`, the same
posture as BlueMap on 8100. `bindAddress` is configurable for operators who want
to restrict it to loopback and front it with a proxy.

### Revalidation-based caching

`ETag` and `Last-Modified` on every response, with no `max-age`. Browsers
revalidate on each load and receive `304 Not Modified` for unchanged files.

Rejected: long `max-age` on assets. It would be faster, but filenames are not
content-hashed, so `js/mcstats.min.js` would go stale after a plugin upgrade
until expiry, and users would need a hard refresh. Revalidation makes staleness
impossible, and 304 responses are small enough that the difference does not
matter at this scale.

### Shared package, plugin-only wiring

The server lives in `de.pdinklag.mcstats.web` and depends only on `java.nio`,
`jdk.httpserver` and `LogWriter`. It imports nothing from Bukkit, so a future
CLI `--serve` flag needs no refactoring. No CLI code is written now.

## Architecture

One new class plus a small options type.

```java
package de.pdinklag.mcstats.web;

public class StaticWebserver implements AutoCloseable {
    public StaticWebserver(Path documentRoot, WebserverOptions options, LogWriter log);
    public void start() throws IOException;  // binds, throws on failure
    public void close();                     // stops the server AND shuts down the executor
}

public final class WebserverOptions {
    public WebserverOptions(String bindAddress, int port, int threads);
    public String getBindAddress();
    public int getPort();
    public int getThreads();
}
```

`WebserverOptions` is an immutable value type so `StaticWebserver` can be
constructed in tests without a Bukkit `Configuration`. It is a plain final class
rather than a `record`: the build targets `-source 8`, and unlike library APIs,
language features are actually gated by the source level, so a record would not
compile. See "Risks". `BukkitConfig` gains a
`getWebserverOptions()` that reads the new block, following how `webSubdir` and
`updateInterval` are already handled there.

`close()` must both stop the `HttpServer` and shut down the `ExecutorService`.
`HttpServer.stop()` does not touch the executor, so omitting the shutdown leaks
the worker threads — and through them a reference to the plugin classloader — on
every `/reload`.

## Configuration

New top-level block in `config/plugin/config.yml`:

```yaml
webserver:
  # Serve the statistics directly when no other webserver is available.
  # This is ignored if data.documentRoot is set, or if a supported webserver
  # plugin (dynmap, BlueMap, squaremap) is installed.
  enabled: true
  port: 8474
  bindAddress: "0.0.0.0"
  threads: 4
```

The port default avoids the supported map plugins, which are exactly the
software most likely to be installed alongside this one: dynmap defaults to
8123, BlueMap to 8100 and squaremap to 8080. 8474 is clear of all three. (The
spike used 8123 and would have collided with dynmap.)

When the server is active, `documentRoot` is `<plugin data folder>/web` and the
frontend is served at `/`. `data.webSubdir` does not apply, since that setting
exists to place the frontend inside another plugin's webroot.

## Lifecycle

The server starts in `onUnpackComplete()`, not `onEnable`. `UnpackTask` extracts
the 248 frontend files asynchronously; binding before it finishes would expose a
partially populated directory. Starting afterwards guarantees a complete
document root, at the cost of a brief window during startup where the port is
not yet listening.

If `start()` throws, the failure is logged and startup continues. The updater
still runs and still writes files, which remains useful to anyone pointing an
external webserver at that directory. Failing to serve must not disable
statistics collection.

`onDisable` calls `close()`.

## Request handling

**Methods.** `GET` and `HEAD` are served. Everything else returns `405` with an
`Allow` header.

**Resolution.** The leading slash is stripped and the remainder resolved against
the document root. Query strings are ignored. A directory resolves to its
`index.html`; a directory without one is a `404`. Directory listings are never
produced.

**Path safety.** The document root is canonicalized once at construction with
`toRealPath()`. Each resolved target is then canonicalized and checked to be
contained within it; anything outside returns `403`.

Canonicalizing the target matters. Lexical `normalize()` plus a `startsWith`
check blocks `../` and `%2e%2e`, but it is purely textual and does not resolve
symlinks, so a symlink inside the document root pointing at `/etc` would escape.
The extra `stat` per request is negligible at this traffic level.

**Caching.** The `ETag` validator is derived from file size and modification
time, formatted as `"<size-hex>-<mtime-hex>"` — the same scheme nginx uses. It
requires no file reads and no hashing. A matching `If-None-Match` returns `304`
via `sendResponseHeaders(304, -1)` with no body. `Last-Modified` and
`If-Modified-Since` are handled alongside for older clients.

The `.json.gz` data files will not benefit, and this is correct.
`mcstats-loader.js` sets `Cache-Control: no-cache, no-store, must-revalidate` on
those requests, so they transfer in full every time. They must be fresh, and
`summary.json.gz` is roughly 1.6 KB. The 2.4 MB of images, fonts, CSS and
JavaScript is where revalidation pays off.

**Content types.** Mapped by extension, defaulting to
`application/octet-stream`:

| Extension | Content-Type |
|---|---|
| `html` | `text/html; charset=utf-8` |
| `js` | `text/javascript; charset=utf-8` |
| `css` | `text/css; charset=utf-8` |
| `json` | `application/json; charset=utf-8` |
| `png` | `image/png` |
| `gif` | `image/gif` |
| `woff2` | `font/woff2` |
| `txt` | `text/plain; charset=utf-8` |
| `gz` | `application/octet-stream` |

**The gzip rule.** `.gz` files are served as `application/octet-stream` and must
**never** carry `Content-Encoding: gzip`. The frontend fetches them as an
`arraybuffer` and inflates them itself with pako. Setting that header would make
the browser inflate them transparently, after which pako fails on already
inflated bytes. This requires an explicit code comment, because it looks like an
obvious optimization a future contributor would add.

## Failure modes

Every condition below logs and allows the plugin to continue running.

| Condition | Behavior |
|---|---|
| Port already bound (`BindException`) | Log the port, note that collection continues; no server |
| Port below 1024 without privileges | Same path; the message hints at the cause |
| Unresolvable `bindAddress` | Log and skip; no server |
| Document root cannot be created | Do not start; there is nothing to serve |
| File deleted between `stat` and read | `404` for that request only |
| Client disconnects mid-transfer | Broken-pipe `IOException` swallowed. With 217 images per page load this is routine and must not spam the console |
| Any other throwable in the handler | Caught, `500`, `exchange.close()` in a `finally`, nothing escapes into `HttpServer`'s own logging |

## Testing

The project currently has no tests: no `src/test`, no JUnit dependency, no test
task. This adds JUnit 5 for this class only, roughly 15 lines in `build.gradle`.

`StaticWebserver` is the most testable code in the repository. It has no Bukkit
imports, binds to port 0 for an ephemeral port and is driven with the JDK's own
`HttpClient` against a temporary document root. No Minecraft server is involved
and the suite runs in milliseconds.

Two of the requirements are security properties, and checking those by hand once
is a weak guarantee.

Cases:

- Traversal is blocked for raw `../`, percent-encoded `%2e%2e`, and a symlink
  pointing outside the document root. The spike would have failed the last one.
- `.gz` is served raw with no `Content-Encoding`, byte-identical to disk.
- An `ETag` is issued; `If-None-Match` returns `304` with an empty body;
  touching the file produces a new `ETag` and a `200`.
- Content types are correct per extension.
- A directory without `index.html` returns `404`, never a listing.
- `POST` returns `405` with `Allow`; `HEAD` returns `200` with no body and a
  correct `Content-Length`.
- `close()` releases the port: a second bind on the same port succeeds. This is
  the `/reload` leak, invisible to manual testing.

**Script change.** `scripts/test-server.sh --no-bluemap` currently writes an
explicit `documentRoot`, which bypasses the new fallback path; during the spike
the config had to be hand-patched to reach it. It must instead leave
`documentRoot: null` so the fallback is exercised end to end.

## Spike evidence

A throwaway prototype ran inside Paper 26.1.2 with BlueMap absent. It is not
committed.

| Check | Result |
|---|---|
| New dependencies | None; `jdk.httpserver@25.0.4` ships with the JDK |
| Size | ~110 lines |
| Paper plugin classloader | Started clean, no shading or relocation |
| `index.html` and all 7 live resources | `200`, correct content types |
| `summary.json.gz` | Raw gzip (`1f 8b`), no `Content-Encoding`, inflated to valid JSON |
| Traversal, raw and percent-encoded | `403` for both |
| Missing file / `POST` | `404` / `405` |
| 200 requests, 20 concurrent | All `200` in 0.25 s total |

The only `404` was `data/server-icon.png`, which is absent from disk on that
server; the same happens under BlueMap.

## Risks

- **An open unauthenticated port.** Deliberate and equivalent to every supported
  map plugin, but upgrading opens a listening socket that was not there before.
  The fallback-only precedence limits this to servers with no map plugin and no
  configured document root — that is, servers where the plugin currently does
  nothing at all. Operators who do not want it set `webserver.enabled: false`.
- **Port collisions** with software outside the three known map plugins. The
  failure is loud and non-fatal: it logs and collection continues.
- **Source level.** The build targets Java 8 source and target without
  `--release`. Library APIs newer than 8 therefore compile against the current
  JDK's class library and would only fail at runtime on an older JVM, while
  post-8 *language* features do not compile at all — which is why
  `WebserverOptions` is a plain class rather than a record. Paper 26.1.2
  requires Java 25, so the runtime side is safe here; upstream issue #258 tracks
  raising the level. Noted rather than fixed in this change.
