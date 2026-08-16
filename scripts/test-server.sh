#!/usr/bin/env bash
#
# Spin up a throwaway PaperMC server with the locally built MinecraftStats
# plugin installed, for manual compatibility testing.
#
# Usage:
#   scripts/test-server.sh                 # build plugin, download Paper, run
#   scripts/test-server.sh --fresh         # wipe the server dir first
#   scripts/test-server.sh --no-build      # skip the gradle build, reuse build/libs
#   scripts/test-server.sh --setup-only    # prepare everything but don't start
#   scripts/test-server.sh --port 25566
#   scripts/test-server.sh --no-bluemap    # skip BlueMap, export stats to a local dir
#   MC_VERSION=1.21.11 scripts/test-server.sh
#   BLUEMAP_VERSION=5.22 scripts/test-server.sh
#
# BlueMap is installed by default so MinecraftStats' webserver auto-detection
# (PluginWebserver.find -> BlueMapWebserver) is exercised for real.
#
set -euo pipefail

MC_VERSION="${MC_VERSION:-26.1.2}"
PAPER_BUILD="${PAPER_BUILD:-latest}"
PORT="${PORT:-25565}"
MEMORY="${MEMORY:-2G}"

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SERVER_DIR="${SERVER_DIR:-${REPO_ROOT}/.testserver/${MC_VERSION}}"
CACHE_DIR="${REPO_ROOT}/.testserver/cache"
API="https://fill.papermc.io/v3/projects/paper"

DO_BUILD=1
DO_RUN=1
FRESH=0
WITH_BLUEMAP=1
BLUEMAP_VERSION="${BLUEMAP_VERSION:-}"
BLUEMAP_PORT="${BLUEMAP_PORT:-8100}"

while [[ $# -gt 0 ]]; do
    case "$1" in
        --fresh)       FRESH=1 ;;
        --no-build)    DO_BUILD=0 ;;
        --setup-only)  DO_RUN=0 ;;
        --no-bluemap)  WITH_BLUEMAP=0 ;;
        --port)       PORT="$2"; shift ;;
        --version)    MC_VERSION="$2"; SERVER_DIR="${REPO_ROOT}/.testserver/${MC_VERSION}"; shift ;;
        -h|--help)     sed -n '3,18p' "${BASH_SOURCE[0]}" | sed 's/^# \?//'; exit 0 ;;
        *)             echo "unknown option: $1" >&2; exit 2 ;;
    esac
    shift
done

# Progress goes to stderr so it never pollutes $(fetch_cached ...) output.
say() { printf '\033[1;32m==>\033[0m %s\n' "$*" >&2; }
die() { printf '\033[1;31merror:\033[0m %s\n' "$*" >&2; exit 1; }

sha256_of() {
    if command -v shasum >/dev/null; then shasum -a 256 "$1" | cut -d' ' -f1
    else sha256sum "$1" | cut -d' ' -f1; fi
}

# fetch_cached <url> <filename> <expected-sha256> <human size>
# Downloads into CACHE_DIR unless already present, verifies, echoes the path.
fetch_cached() {
    local url="$1" name="$2" want="$3" size="${4:-}"
    local dest="${CACHE_DIR}/${name}" tmp
    mkdir -p "$CACHE_DIR"
    if [[ ! -f "$dest" ]]; then
        say "Downloading ${name}${size:+ (${size})}"
        tmp="$(mktemp "${CACHE_DIR}/.download.XXXXXX")"
        # shellcheck disable=SC2064
        trap "rm -f '$tmp'" EXIT
        curl -fL --progress-bar --max-time 900 -o "$tmp" "$url" || die "download failed: ${url}"
        mv -f "$tmp" "$dest"
        trap - EXIT
    fi
    if [[ -n "$want" ]]; then
        local got; got="$(sha256_of "$dest")"
        [[ "$got" == "$want" ]] || { rm -f "$dest"; die "checksum mismatch for ${name}"; }
    fi
    printf '%s' "$dest"
}

command -v curl >/dev/null || die "curl is required"
command -v python3 >/dev/null || die "python3 is required (used to parse the Paper API)"

# --- Java check ---------------------------------------------------------------
# Paper publishes a minimum Java version per Minecraft version; honour it.
JAVA_BIN="${JAVA_BIN:-java}"
command -v "$JAVA_BIN" >/dev/null || die "no java on PATH (set JAVA_BIN)"
JAVA_MAJOR="$("$JAVA_BIN" -version 2>&1 | head -1 | sed -E 's/.*version "([0-9]+).*/\1/')"

# --- Resolve the Paper build --------------------------------------------------
say "Resolving Paper ${MC_VERSION} (build: ${PAPER_BUILD})"
meta="$(curl -fsSL --max-time 30 "${API}/versions/${MC_VERSION}/builds/${PAPER_BUILD}")" \
    || die "no Paper build for Minecraft ${MC_VERSION} (see ${API})"

eval "$(printf '%s' "$meta" | python3 -c '
import json, sys, shlex
m = json.load(sys.stdin)
d = m["downloads"]["server:default"]
for k, v in (("BUILD_NUM", m["id"]), ("JAR_NAME", d["name"]),
             ("JAR_URL", d["url"]), ("JAR_SHA", d["checksums"]["sha256"])):
    print(f"{k}={shlex.quote(str(v))}")
')"

java_min="$(curl -fsSL --max-time 30 "${API}/versions/${MC_VERSION}" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["version"]["java"]["version"]["minimum"])' 2>/dev/null || echo "")"
if [[ -n "$java_min" && "$JAVA_MAJOR" -lt "$java_min" ]]; then
    die "Paper ${MC_VERSION} needs Java ${java_min}+, but ${JAVA_BIN} is Java ${JAVA_MAJOR}"
fi
say "Paper build #${BUILD_NUM}, Java ${JAVA_MAJOR} (minimum ${java_min:-unknown}) OK"

# --- Build the plugin ---------------------------------------------------------
PLUGIN_JAR="${REPO_ROOT}/build/libs/MinecraftStats.jar"
if [[ $DO_BUILD -eq 1 ]]; then
    say "Building MinecraftStats plugin"
    (cd "$REPO_ROOT" && ./gradlew jarPlugin --console=plain 2>/dev/null \
        || gradle jarPlugin --console=plain) || die "gradle build failed"
fi
[[ -f "$PLUGIN_JAR" ]] || die "plugin jar not found at ${PLUGIN_JAR} (drop --no-build?)"

# --- Prepare the server directory ---------------------------------------------
if [[ $FRESH -eq 1 && -d "$SERVER_DIR" ]]; then
    say "Wiping ${SERVER_DIR}"
    rm -rf "$SERVER_DIR"
fi
mkdir -p "$SERVER_DIR/plugins" "$CACHE_DIR"

cp "$(fetch_cached "$JAR_URL" "$JAR_NAME" "$JAR_SHA" "~50 MB")" "${SERVER_DIR}/paper.jar"
cp "$PLUGIN_JAR" "${SERVER_DIR}/plugins/MinecraftStats.jar"
say "Installed MinecraftStats $(unzip -p "$PLUGIN_JAR" plugin.yml | sed -n 's/^version: //p')"

echo "eula=true" > "${SERVER_DIR}/eula.txt"

# --- BlueMap ------------------------------------------------------------------
if [[ $WITH_BLUEMAP -eq 1 ]]; then
    say "Resolving BlueMap ${BLUEMAP_VERSION:-(latest)}"
    bm_api="https://api.github.com/repos/BlueMap-Minecraft/BlueMap/releases"
    bm_api="${BLUEMAP_VERSION:+${bm_api}/tags/v${BLUEMAP_VERSION}}"
    bm_api="${bm_api:-https://api.github.com/repos/BlueMap-Minecraft/BlueMap/releases/latest}"

    eval "$(curl -fsSL --max-time 30 "$bm_api" | python3 -c '
import json, sys, shlex
r = json.load(sys.stdin)
# The paper build; fall back to spigot if a release ever ships without one.
assets = {a["name"]: a for a in r["assets"]}
pick = next((a for n, a in assets.items() if n.endswith("-paper.jar")), None) \
    or next((a for n, a in assets.items() if n.endswith("-spigot.jar")), None)
if pick is None:
    sys.exit("no paper/spigot asset in BlueMap release " + r["tag_name"])
digest = (pick.get("digest") or "").removeprefix("sha256:")
for k, v in (("BM_TAG", r["tag_name"]), ("BM_NAME", pick["name"]),
             ("BM_URL", pick["browser_download_url"]), ("BM_SHA", digest)):
    print(f"{k}={shlex.quote(str(v))}")
')" || die "could not resolve a BlueMap release"

    cp "$(fetch_cached "$BM_URL" "$BM_NAME" "$BM_SHA" "~6 MB")" "${SERVER_DIR}/plugins/BlueMap.jar"
    say "Installed BlueMap ${BM_TAG} (${BM_NAME})"

    # Seed BlueMap's config. Without accept-download it refuses to start, and
    # without a webserver.conf MinecraftStats' BlueMapWebserver falls back to
    # its hardcoded default webroot instead of reading the real one.
    BM_DIR="${SERVER_DIR}/plugins/BlueMap"
    mkdir -p "$BM_DIR"
    if [[ ! -f "${BM_DIR}/core.conf" ]]; then
        cat > "${BM_DIR}/core.conf" <<'EOF'
# Downloads the Minecraft client jar to extract block textures (~1x client jar).
accept-download: true
data: "bluemap"
render-thread-count: 2
metrics: false
EOF
    fi
    if [[ ! -f "${BM_DIR}/webserver.conf" ]]; then
        # NOTE: BlueMapWebserver matches /webroot: "(.+)"/ literally - keep the
        # single space after the colon and the double quotes.
        cat > "${BM_DIR}/webserver.conf" <<EOF
enabled: true
webroot: "bluemap/web"
port: ${BLUEMAP_PORT}
max-connection-count: 100
EOF
    fi
    # This is where BlueMapWebserver resolves to: worldContainer / webroot.
    WEBROOT="${SERVER_DIR}/bluemap/web"
    STATS_URL="http://localhost:${BLUEMAP_PORT}/stats/"
fi

mkdir -p "${SERVER_DIR}/plugins/MinecraftStats"
PLUGIN_CONFIG="${SERVER_DIR}/plugins/MinecraftStats/config.yml"
if [[ ! -f "$PLUGIN_CONFIG" ]]; then
    if [[ $WITH_BLUEMAP -eq 1 ]]; then
        # Leave documentRoot null on purpose so PluginWebserver.find() has to
        # discover BlueMap - that detection path is what we want to test.
        doc_root="null"
    else
        # No map plugin installed, so the plugin's own webserver takes over. Leave
        # documentRoot null on purpose - that fallback path is what we want to test.
        doc_root="null"
        WEBROOT="${SERVER_DIR}/plugins/MinecraftStats/web"
        STATS_URL="http://localhost:8474/"
    fi
    cat > "$PLUGIN_CONFIG" <<EOF
data:
  documentRoot: ${doc_root}
  eventsDir: "events"
  statsDir: "stats"
  unpackWebFiles: true
  updateInterval: 1
  webSubdir: "stats"
client:
  serverName: "MinecraftStats Test (${MC_VERSION})"
players:
  minPlaytime: 0
  inactiveDays: 90
EOF
fi

# Only write server.properties once so manual tweaks survive re-runs.
if [[ ! -f "${SERVER_DIR}/server.properties" ]]; then
    cat > "${SERVER_DIR}/server.properties" <<EOF
# Throwaway test server - NOT for production.
server-port=${PORT}
online-mode=false
motd=MinecraftStats test server (${MC_VERSION})
max-players=5
view-distance=6
simulation-distance=4
spawn-protection=0
sync-chunk-writes=false
enable-command-block=false
level-name=world
EOF
fi

if [[ $DO_RUN -eq 0 ]]; then
    say "Setup complete (not starting). Run it with:"
    echo "  cd ${SERVER_DIR} && ${JAVA_BIN} -Xms${MEMORY} -Xmx${MEMORY} -jar paper.jar --nogui"
    exit 0
fi

# --- Run ----------------------------------------------------------------------
say "Starting Paper ${MC_VERSION} on port ${PORT} (connect to localhost:${PORT}, offline mode)"
if [[ $WITH_BLUEMAP -eq 1 ]]; then
    say "Stats web files land in ${WEBROOT}/stats"
    say "BlueMap serves both:  map -> http://localhost:${BLUEMAP_PORT}/   stats -> ${STATS_URL}"
    say "First start downloads Minecraft client assets and renders the map; give it a few minutes."
else
    say "Stats web files land in ${WEBROOT}"
    say "  the plugin's built-in webserver serves them directly, no extra step needed -> ${STATS_URL}"
fi
say "Stop with /stop or Ctrl+C"
cd "$SERVER_DIR"
exec "$JAVA_BIN" \
    -Xms"${MEMORY}" -Xmx"${MEMORY}" \
    -XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 \
    -XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC -XX:+AlwaysPreTouch \
    -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M \
    -XX:G1ReservePercent=20 -XX:G1HeapWastePercent=5 -XX:G1MixedGCCountTarget=4 \
    -XX:InitiatingHeapOccupancyPercent=15 -XX:G1MixedGCLiveThresholdPercent=90 \
    -XX:G1RSetUpdatingPauseTimePercent=5 -XX:SurvivorRatio=32 \
    -XX:+PerfDisableSharedMem -XX:MaxTenuringThreshold=1 \
    -jar paper.jar --nogui
