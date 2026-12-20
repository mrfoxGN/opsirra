"""Local fixture only. Never run as a daemon. No upstream traffic without --live."""
import argparse
import asyncio
import http.client
import http.server
import json
import os
import shutil
import socket
import socketserver
import stat
import struct
import subprocess
import threading
import time
from pathlib import Path

path = Path(os.environ["PROBE_SOCKET"])
model = "qwen2.5:0.5b"
answer = {"signalType": "HEALTHY", "summary": "OK", "evidenceIds": ["demo"]}
request_limit = 32768


class Handler(http.server.BaseHTTPRequestHandler):
    timeout = 3

    def log_message(self, *args):
        pass

    def do_POST(self):
        uid = struct.unpack("3i", self.connection.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))[1]
        if uid != self.server.allowed_uid or self.path != "/api/chat":
            return self.send_error(403)
        size = int(self.headers.get("Content-Length", "0"))
        if self.headers.get("Transfer-Encoding") or not 0 < size <= request_limit:
            return self.send_error(413)
        data = json.loads(self.rfile.read(size))
        if data.get("model") != model or data.get("stream") is not False or data.get("tools"):
            return self.send_error(403)
        assert data["format"]["properties"]["signalType"]
        assert data["options"]["num_ctx"] == 4096 and data["options"]["num_predict"] == 256
        assert [m["role"] for m in data["messages"]] == ["system", "user"]
        mode = self.server.mode
        if mode in ("stall", "body"):
            if mode == "body":
                self.send_response(200)
                self.send_header("Content-Length", "200")
                self.end_headers()
                self.wfile.write(b"{")
            start = time.monotonic()
            assert self.connection.recv(1) == b""
            print(f"{mode}: peer closed in {time.monotonic() - start:.3f}s", flush=True)
        elif mode == "live":
            # Rebuild the request, never forward caller-supplied headers or destination.
            payload = {"model": model, "stream": False, "format": data["format"],
                       "messages": [{"role": m["role"], "content": m["content"]} for m in data["messages"]],
                       "options": {"temperature": 0, "num_predict": 256, "num_ctx": 4096}}
            upstream = http.client.HTTPConnection("127.0.0.1", 11434, timeout=28)
            try:
                upstream.request("POST", "/api/chat", json.dumps(payload), {"Content-Type": "application/json"})
                result = upstream.getresponse()
                body = result.read(65537)
                assert result.status == 200 and len(body) <= 65536
                self.reply(body)
            finally:
                upstream.close()
        elif mode == "busy":
            self.send_error(429)
        elif mode == "large":
            self.reply(b"x" * 65537)
        else:
            content = json.dumps(answer) if mode == "good" else "{}{}"
            self.reply(json.dumps({"model": model, "done": True,
                                    "message": {"role": "assistant", "content": content}}).encode())
        self.server.completed = True

    def reply(self, body):
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def listen():
    server = socketserver.UnixStreamServer(str(path), Handler)
    server.timeout = 35
    path.chmod(0o660)
    assert stat.S_IMODE(path.stat().st_mode) == 0o660
    return server


def java_command(container, production=False):
    main = "com.opsirra.ai.internal.SocketProbe"
    if not container:
        return ["java", main]
    tmp = path.parent.parent
    jars = tmp / "jars"
    jars.mkdir()
    for file in os.environ["CLASSPATH"].split(":")[1:]:
        shutil.copyfile(file, jars / Path(file).name)
    image = subprocess.check_output(["docker", "inspect", "--format", "{{.Image}}",
                                     "opsirra-core-core-1"], text=True).strip()
    # Mount only test classes, dependencies and a private directory under /tmp.
    target = "/run/opsirra-ai" if production else "/socket"
    env = [] if production else ["--env", "PROBE_SOCKET=/socket/ollama.sock"]
    return ["docker", "run", "--rm", "-i", "--pull=never", "--network=none",
            "--read-only", "--cap-drop=ALL", "--security-opt=no-new-privileges",
            "--group-add", str(os.getgid()), *env,
            "-v", f"{path.parent}:{target}:ro", "-v", f"{tmp}/com:/probe/com:ro",
            "-v", f"{jars}:/jars:ro", "--entrypoint", "java", image,
            "-cp", "/probe:/jars/*", main]


def check_policy(server):
    server.allowed_uid = os.getuid()
    for route, payload in [("pull", {}), ("chat", {"model": "other:1", "stream": False}),
                           ("chat", {"model": model, "stream": True}),
                           ("chat", {"model": model, "stream": False, "tools": [{}]})]:
        worker = threading.Thread(target=server.handle_request)
        worker.start()
        status = subprocess.check_output([
            "curl", "-q", "--noproxy", "*", "--max-time", "3", "--unix-socket", str(path),
            "-sS", "-o", "/dev/null", "-w", "%{http_code}", "-d", json.dumps(payload),
            "http://localhost/api/" + route], text=True)
        worker.join()
        assert status == "403"
    print("Blocked management, wrong model, streaming and tools", flush=True)


def check(live, container):
    assert os.getuid() != 0
    cmd = java_command(container)
    os.umask(0o077)
    cases = [("good", "SUCCESS"), ("bad", "INVALID_OUTPUT"), ("busy", "BUSY"), ("large", "OUTPUT_TOO_LARGE"),
             ("stall", "TIMEOUT"), ("body", "TIMEOUT"), ("good", "SUCCESS"),
             ("denied", "UNAVAILABLE"), ("down", "UNAVAILABLE"), ("good", "SUCCESS")]
    if live:
        cases += [("live", "SUCCESS")] * 3
    server = listen()
    check_policy(server)
    proc = subprocess.Popen([*cmd,
                             *[status for _, status in cases]], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
    try:
        for index, (mode, status) in enumerate(cases):
            if mode == "denied":
                path.chmod(0)
            elif mode == "down":
                server.server_close()
                path.unlink()
            else:
                if not path.exists():
                    server = listen()
                server.allowed_uid = 10001 if container else os.getuid()
                server.mode, server.completed = mode, False
            if index:
                if cases[index-1][1] == "TIMEOUT":
                    time.sleep(0.1)  # Execution retains the worker until cancellation finishes.
                proc.stdin.write("x")
                proc.stdin.flush()
            if mode not in ("denied", "down"):
                server.handle_request()
                assert server.completed, mode
            line = proc.stdout.readline().strip()
            print(mode, line, flush=True)
            assert line.startswith(status + " "), mode
        proc.stdin.write("x")
        proc.stdin.flush()
        assert proc.wait(timeout=5) == 0
    finally:
        if proc.poll() is None:
            proc.kill()
            proc.wait()
        server.server_close()


async def production_check():
    # Run the real handler on a private socket, without touching systemd or /run.
    import sys
    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
    import proxy
    from aiohttp import web
    cmd = java_command(True, production=True)
    runner = web.AppRunner(proxy.application(), handler_cancellation=True, access_log=None)
    await runner.setup()
    try:
        await web.UnixSite(runner, str(path)).start()
        path.chmod(0o660)
        process = await asyncio.create_subprocess_exec(*cmd, "SUCCESS", "SUCCESS", "SUCCESS",
                                                       stdin=asyncio.subprocess.PIPE)
        await process.communicate(b"xxx")
        if process.returncode:
            raise RuntimeError("Production socket probe failed")
    finally:
        await runner.cleanup()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--live", action="store_true")
    parser.add_argument("--container", action="store_true")
    parser.add_argument("--production", action="store_true")
    args = parser.parse_args()
    if args.production:
        if not args.live or not args.container:
            parser.error("--production requires --live --container")
        asyncio.run(production_check())
    else:
        check(args.live, args.container)
