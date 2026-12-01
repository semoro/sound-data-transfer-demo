#!/usr/bin/env python3
"""Static server for the wasm receiver demo.

The stock http.server gets two demo-critical details wrong: it serves .mjs
as octet-stream (browsers refuse module scripts with non-JS MIME types) and
it lets the browser cache stale wasm between lecture takes. This server
serves the right MIME types and nothing cached.
"""
import http.server
import sys

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8097


class Handler(http.server.SimpleHTTPRequestHandler):
    extensions_map = {
        **http.server.SimpleHTTPRequestHandler.extensions_map,
        ".wasm": "application/wasm",
        ".mjs": "text/javascript",
    }

    def end_headers(self):
        self.send_header("Cache-Control", "no-store")
        super().end_headers()


if __name__ == "__main__":
    print(f"serving the wasm receiver at http://127.0.0.1:{PORT}/")
    http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
