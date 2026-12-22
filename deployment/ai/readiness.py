"""Operator preflight on the host only. No database, investigation or proxy management access."""
import argparse
from datetime import datetime, timezone
import http.client
import json
import subprocess

MODEL = "qwen2.5:7b"
DIGEST = "845dbda0ea48ed749caafd9e6037047aa19acfcfd82e704d7ca97d631a0b697e"
CONTEXT = 4096


def local(path, body=None):
    # No proxy environment, redirects, retries or arbitrary destinations.
    conn = http.client.HTTPConnection("127.0.0.1", 11434, timeout=180 if body else 3)
    try:
        conn.request("POST" if body else "GET", path, json.dumps(body) if body else None,
                     {"Content-Type": "application/json"})
        reply = conn.getresponse()
        if reply.status != 200 or reply.getheader("Content-Encoding"):
            raise ValueError("Ollama local request failed")
        raw = reply.read(65537)
        if len(raw) > 65536:
            raise ValueError("Oversized Ollama response")
        data = json.loads(raw)
        if not isinstance(data, dict) or "error" in data:
            raise ValueError("Invalid Ollama response")
        return data
    finally:
        conn.close()


def pinned(path):
    matches = [m for m in local(path)["models"] if m.get("name") == MODEL]
    if len(matches) != 1 or matches[0].get("digest") != DIGEST:
        raise ValueError("Expected local model absent or digest mismatch")
    return matches[0]


def check(warm):
    listeners = subprocess.check_output(["ss", "-H", "-lnt", "sport = :11434"], text=True, timeout=3)
    if [line.split()[3] for line in listeners.splitlines()] != ["127.0.0.1:11434"]:
        raise ValueError("Require one IPv4 loopback-only Ollama listener")
    pinned("/api/tags")
    if warm:
        reply = local("/api/generate", {"model": MODEL, "stream": False, "keep_alive": "30m",
                                        "options": {"num_ctx": CONTEXT}})
        if reply.get("model") != MODEL or reply.get("done") is not True or reply.get("done_reason") != "load":
            raise ValueError("Model preload not confirmed")
    runner = pinned("/api/ps")
    expiry = datetime.fromisoformat(runner["expires_at"])
    if runner.get("context_length") != CONTEXT or (expiry - datetime.now(timezone.utc)).total_seconds() < 150:
        raise ValueError("Runner not ready for the investigation window")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--warm", action="store_true", help="preload the installed 7B model before admission")
    try:
        check(parser.parse_args().warm)
    except (OSError, http.client.HTTPException, subprocess.SubprocessError, ValueError, TypeError,
            KeyError, IndexError, AttributeError) as exc:
        raise SystemExit(f"7B preflight failed ({type(exc).__name__}). Do not start an investigation.") from None
    print("7B ready on loopback, pinned digest and 4096-token context verified")
