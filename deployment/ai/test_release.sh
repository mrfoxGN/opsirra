#!/usr/bin/env bash
# Focused deployment-tooling checks. Never deploys, rolls back or warms the model.
set -euo pipefail
cd "$(dirname "$0")/../.."
fail() { echo "FAIL: $*" >&2; exit 1; }

if bash deployment/ai/release.sh check >/dev/null 2>&1; then
  fail "check without a release name must be rejected"
fi
if bash deployment/ai/release.sh check '../e11.5-419c449' >/dev/null 2>&1; then
  fail "path traversal release names must be rejected"
fi
if bash deployment/ai/release.sh check e11.3-c00024f >/dev/null 2>&1; then
  fail "historical 0.5B rollback must not be accepted"
fi

bash deployment/ai/release.sh check e11.5-419c449

grep -q 'OPSIRRA_AI_MODEL: qwen2.5:7b' releases/e11.5-419c449/ai.yml
grep -q 'OPSIRRA_AI_MODEL: qwen2.5:7b' releases/e11.5-419c449/rollback/ai.yml
grep -q 'OPSIRRA_AI_TRANSPORT: unix' releases/e11.5-419c449/ai.yml
grep -q -- '--retry-connrefused --retry-all-errors' deployment/ai/release.sh
grep -q 'e11.5-419c449' deployment/ai/release.sh
if grep -q 'e11.3-c00024f/core.jar' deployment/docker-compose.reasoning.yml; then
  fail "Compose must not hardcode the stable JAR path"
fi

python3 -IB - <<'PY'
import http.server, os, socket, socketserver, subprocess, threading, time

class Handler(http.server.BaseHTTPRequestHandler):
    hits = 0
    def do_GET(self):
        Handler.hits += 1
        if Handler.hits == 1:
            self.connection.shutdown(socket.SHUT_RDWR)
            self.connection.close()
            return
        body = b'{"status":"UP"}'
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
    def log_message(self, *_args):
        return

httpd = socketserver.TCPServer(("127.0.0.1", 0), Handler)
port = httpd.server_address[1]
thread = threading.Thread(target=httpd.serve_forever, daemon=True)
thread.start()
try:
    refused = subprocess.run(
        ["curl", "-q", "--noproxy", "*", "-fsS", "--max-time", "1", "--retry", "2",
         "--retry-delay", "0", "--retry-connrefused", "--retry-all-errors",
         "http://127.0.0.1:1/actuator/health"],
        capture_output=True, text=True)
    if refused.returncode == 0:
        raise SystemExit("refused connection unexpectedly succeeded")
    started = time.time()
    reset = subprocess.run(
        ["curl", "-q", "--noproxy", "*", "-fsS", "--max-time", "3", "--retry", "5",
         "--retry-delay", "0", "--retry-connrefused", "--retry-all-errors",
         f"http://127.0.0.1:{port}/actuator/health"],
        capture_output=True, text=True, check=True)
    if '{"status":"UP"}' not in reset.stdout or Handler.hits < 2:
        raise SystemExit("connection reset was not retried")
    if time.time() - started > 10:
        raise SystemExit("health retry exceeded bound")
finally:
    httpd.shutdown()
    httpd.server_close()
print("health polling retries resets and refuses unbounded waits")
PY

echo "release tooling checks passed"
