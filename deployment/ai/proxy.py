"""Linux socket-activated, single-flight adapter for the OPSIRRA foundation probe."""
import asyncio
import json
import logging
import os
import socket
import struct

from aiohttp import ClientError, ClientSession, ClientTimeout, web

UPSTREAM = "http://127.0.0.1:11434/api/chat"
MODEL = "qwen2.5:0.5b"
SOCKET = "/run/opsirra-ai/ollama.sock"
CORE_UID = 10001
MAX_REQUEST = 32768
MAX_RESPONSE = 65536
DEADLINE = 29
OPTIONS = {"temperature": 0, "num_predict": 256, "num_ctx": 4096}
# Only the reviewed FoundationProbe.Signal schema is supported in this phase.
SCHEMA = {
    "$schema": "https://json-schema.org/draft/2020-12/schema",
    "type": "object",
    "properties": {
        "evidenceIds": {"type": "array", "items": {"type": "string"}},
        "signalType": {"type": "string", "enum": ["HEALTHY", "ERROR", "UNKNOWN"]},
        "summary": {"type": "string"},
    },
    "required": ["evidenceIds", "signalType", "summary"],
    "additionalProperties": False,
}


def unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("duplicate field")
    return result


def validate(raw):
    data = json.loads(raw.decode("utf-8"), object_pairs_hook=unique)
    if not isinstance(data, dict) or data.keys() - {"model", "stream", "format", "messages", "tools", "options"}:
        raise ValueError()
    if (data.get("model") != MODEL or data.get("stream") is not False
            or data.get("tools", []) != [] or data.get("format") != SCHEMA
            or data.get("options") != OPTIONS):
        raise ValueError()
    messages = data.get("messages")
    if not isinstance(messages, list) or len(messages) != 2:
        raise ValueError()
    for role, msg in zip(("system", "user"), messages):
        if (not isinstance(msg, dict) or msg.keys() != {"role", "content"} or msg["role"] != role
                or not isinstance(msg["content"], str) or not msg["content"]):
            raise ValueError()
    if sum(len(m["content"].encode("utf-16-le")) for m in messages) > 2 * 8192:
        raise ValueError()
    return {"model": MODEL, "stream": False, "format": SCHEMA, "messages": messages, "options": OPTIONS}


async def forward(payload):
    # A fresh session per admission prevents cookie, redirect and connection reuse.
    async with ClientSession(timeout=ClientTimeout(total=None, sock_connect=1),
                             trust_env=False, auto_decompress=False) as client:
        async with client.post(UPSTREAM, json=payload, allow_redirects=False,
                               headers={"Accept-Encoding": "identity"}) as response:
            if (response.status != 200 or response.content_type != "application/json"
                    or "Content-Encoding" in response.headers):
                return web.Response(status=502)
            body = bytearray()
            async for chunk in response.content.iter_chunked(8192):
                if len(body) + len(chunk) > MAX_RESPONSE:
                    return web.Response(status=413)
                body.extend(chunk)
            return web.Response(body=bytes(body), content_type="application/json")


def application():
    app = web.Application(client_max_size=MAX_REQUEST, handler_args={
        "auto_decompress": False, "lingering_time": 0, "keepalive_timeout": 3,
        "max_line_size": 1024, "max_field_size": 2048, "max_headers": 32,
    })
    slot = asyncio.Lock()

    async def chat(request):
        peer = request.transport.get_extra_info("socket")
        _, uid, _ = struct.unpack("3i", peer.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))
        if uid != CORE_UID or request.raw_path != "/api/chat":
            return web.Response(status=403)
        if (request.content_type != "application/json" or "Content-Encoding" in request.headers
                or "Transfer-Encoding" in request.headers or "Upgrade" in request.headers
                or not 0 < (request.content_length or 0) <= MAX_REQUEST):
            return web.Response(status=400)
        if slot.locked():
            return web.Response(status=429)
        async with slot:
            try:
                async with asyncio.timeout(2):
                    raw = await request.read()
                payload = validate(raw)
            except (ValueError, RecursionError, TimeoutError, OSError):
                return web.Response(status=400)
            try:
                # Wall-clock budget includes connect, headers and the entire streamed body.
                async with asyncio.timeout(DEADLINE):
                    return await forward(payload)
            except TimeoutError:
                return web.Response(status=504)
            except (ClientError, OSError):
                return web.Response(status=502)

    app.router.add_post("/api/chat", chat)
    return app


def activated_socket():
    if os.getenv("LISTEN_PID") != str(os.getpid()) or os.getenv("LISTEN_FDS") != "1":
        raise RuntimeError("Expected one systemd socket")
    sock = socket.socket(fileno=3)
    if (sock.family != socket.AF_UNIX or sock.type != socket.SOCK_STREAM
            or sock.getsockname() != SOCKET or not sock.getsockopt(socket.SOL_SOCKET, socket.SO_ACCEPTCONN)):
        raise RuntimeError("Unexpected socket")
    return sock


if __name__ == "__main__":
    # HTTP parser diagnostics can include untrusted request bytes.
    logging.getLogger("aiohttp.server").disabled = True
    web.run_app(application(), sock=activated_socket(), handler_cancellation=True,
                access_log=None, print=None, shutdown_timeout=3)
