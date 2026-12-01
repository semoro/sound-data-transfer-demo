#!/bin/bash
# Assembles dist/ — a browser-servable directory for the TypeScript + HTML
# frontend and the Kotlin/Wasm protocol module:
#
#   ./build-web.sh            # build the wasm module, compile TS, assemble dist/
#   ./build-web.sh --serve    # ... and serve it at http://127.0.0.1:8097
#   ./build-web.sh --serve 9000
set -euo pipefail
cd "$(dirname "$0")"

LINK_OUT=../build/tasks/_web-app_linkWasmJs
DIST=dist

if [ ! -f "$LINK_OUT/web-app.mjs" ]; then
  ../kotlin build --module web-app
fi

rm -rf "$DIST"
mkdir -p "$DIST"

# the wasm protocol module and its generated JS loaders — compose-free, so
# there is no skiko renderer and no @js-joda to vendor
cp "$LINK_OUT"/web-app.wasm \
   "$LINK_OUT"/web-app.mjs \
   "$LINK_OUT"/web-app.import-object.mjs \
   "$LINK_OUT"/web-app.js-builtins.mjs \
   "$DIST/"

# the TypeScript frontend
if [ -f package-lock.json ]; then npm ci --silent; else npm install --silent; fi
npm run build --silent
cp ts-out/app.js "$DIST/app.js"

cp index.html "$DIST/"
echo "assembled $DIST — open it with ./build-web.sh --serve (or any static file server)"

if [ "${1:-}" = "--serve" ]; then
  exec python3 serve.py "${2:-8097}"
fi
