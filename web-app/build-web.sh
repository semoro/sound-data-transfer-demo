#!/bin/bash
# Assembles dist/ — a directory you can serve to run the wasm receiver in a
# browser:
#
#   ./build-web.sh            # build the wasm module and assemble dist/
#   ./build-web.sh --serve    # ... and serve it at http://127.0.0.1:8097
#   ./build-web.sh --serve 9000
set -euo pipefail
cd "$(dirname "$0")"

LINK_OUT=../build/tasks/_web-app_linkWasmJs
DIST=dist

if [ ! -f "$LINK_OUT/web-app.mjs" ]; then
  ../kotlin build --module web-app
fi

mkdir -p "$DIST/vendor"

# the wasm module and its generated JS loaders
cp "$LINK_OUT"/web-app.wasm \
   "$LINK_OUT"/web-app.mjs \
   "$LINK_OUT"/web-app.import-object.mjs \
   "$LINK_OUT"/web-app.js-builtins.mjs \
   "$DIST/"

# Compose's wasm renderer (skiko) — extracted from the local maven cache,
# version taken from the resolved dependency graph so it always matches
SKIKO_VER=$(../kotlin show dependencies --module web-app \
  | grep -o 'skiko-wasm-js:[0-9.]*' | head -1 | cut -d: -f2)
M2_CACHE=""
for CANDIDATE in \
  "$HOME/Library/Caches/JetBrains/Kotlin/.m2.cache" \
  "${XDG_CACHE_HOME:-$HOME/.cache}/JetBrains/Kotlin/.m2.cache"; do
  if [ -d "$CANDIDATE/org/jetbrains/skiko/skiko-js-wasm-runtime" ]; then
    M2_CACHE="$CANDIDATE/org/jetbrains/skiko/skiko-js-wasm-runtime"
    break
  fi
done
SKIKO_JAR="$M2_CACHE/$SKIKO_VER/skiko-js-wasm-runtime-$SKIKO_VER.jar"
if [ ! -f "$SKIKO_JAR" ]; then
  echo "skiko $SKIKO_VER not found in the local cache: $SKIKO_JAR" >&2
  exit 1
fi
unzip -p "$SKIKO_JAR" skiko.mjs > "$DIST/skiko.mjs"
unzip -p "$SKIKO_JAR" skiko.wasm > "$DIST/skiko.wasm"

# @js-joda/core — pulled into the import graph by Compose's kotlinx-datetime.
# Vendored once into dist/vendor so the demo needs no network.
if [ ! -s "$DIST/vendor/js-joda.esm.js" ]; then
  curl -fsSL "https://cdn.jsdelivr.net/npm/@js-joda/core@3.2.0/dist/js-joda.esm.js" \
    -o "$DIST/vendor/js-joda.esm.js"
fi

cp index.html "$DIST/"
echo "assembled $DIST — open it with ./build-web.sh --serve (or any static file server)"

if [ "${1:-}" = "--serve" ]; then
  exec python3 serve.py "${2:-8097}"
fi
