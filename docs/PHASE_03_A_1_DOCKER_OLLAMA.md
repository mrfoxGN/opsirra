# Phase 03-A.1 · Docker to native Ollama

**Installed on the Ubuntu demo host.** See the [deployment audit](audit/PHASE_03_A_1_ACCEPTANCE.md). The standard deployment keeps AI disabled.
These instructions target the existing rootful Linux Docker installation, Ubuntu
24.04 x86_64 and CPython 3.12. Use Bash in the repository root. The proxy and
Core must share a Linux host. Review UID mappings before porting to rootless
Docker or user namespaces.

## Trust boundary

Core uses Spring AI 1.1.8, Spring's Jetty request factory and Boot-managed
Jetty 12.0.36. The HTTP transport still uses the JDK and allows only explicit
IPv4 loopback ports. The Unix transport fixes the logical authority to
http://127.0.0.1:11434, selects Transport.TCPUnix on every request, disables
redirects and never falls back to TCP. Its only production socket is
`/run/opsirra-ai/ollama.sock`. Jetty stops on bean destruction. Interruption
aborts the in-flight request. Execution retains its worker until cleanup
finishes and concurrent work can receive BUSY. There are no automatic retries.

Only Core gets the dedicated supplementary GID and read-only directory.
systemd creates the socket as root:opsirra-ai 0660. The proxy also checks
SO_PEERCRED for host UID 10001. Docker administrators and privileged host
users are trusted. Keep the group exclusive and never mount the Docker socket
or model storage. A compromised authorized Core can still consume inference
capacity. Host-local access to native Ollama is unchanged.

The unprivileged socket-activated aiohttp service has no TCP listener.
Only POST /api/chat with the reviewed Signal schema, two text messages,
the fixed generation options and qwen2.5:0.5b is forwarded to native loopback.
No streaming, tools, model management, client-specified destinations or
forwarded authentication headers. Revisit the schema allowlist explicitly
before introducing other output types. No prompt or answer logging.

One request at a time, no inference queue. The proxy allows 32 KiB requests,
two seconds for reading the body, a one-second upstream connect budget,
29 seconds absolute upstream time including response reads, and 64 KiB
responses. Client disconnects cancel the handler and close its upstream
session. Ollama may still finish GPU computation. Core defaults to 30 seconds
including schema creation and uses the shorter caller deadline. Proxy 429,
504 and response overflow 413 map to BUSY, TIMEOUT and OUTPUT_TOO_LARGE.
Unavailable providers return UNAVAILABLE. Java retains strict parsing and
semantic validation. Monitoring does not require Ollama or the proxy.

## A. First installation on a new host

Review deployment/ai/install-host.sh, the unit files, proxy.py and pinned
wheel hashes first. No packages enter system Python. The helper stages and
tests a private bundle. Only --install invokes sudo. It refuses existing
targets and groups. On partial failure inspect the named resources before
continuing. Do not overwrite another installation.

```bash
cd /media/anguenda/KINGSTON_TEST/opsirra/opsirra
df -h / .
ss -lnt | grep 11434
ollama list
bash deployment/ai/install-host.sh --check
# Only after host approval
bash deployment/ai/install-host.sh --install
systemctl status opsirra-ai-proxy.socket --no-pager
stat -c '%U:%G %a %n' /run/opsirra-ai/ollama.sock
getent group opsirra-ai
```

Expected host listener 127.0.0.1:11434 only. Require the installed model
a8b0c5157701. The helper creates the system group opsirra-ai, root-owned
/opt/opsirra-ai and /etc/systemd/system/opsirra-ai-proxy.{socket,service},
reloads units and enables only the socket. An idle service before first use
is expected. No changes to Ollama, firewall, mount or Docker settings.
Keep 7 GB free on the internal disk. The helper requires 8 GB before staging.
Complete the pending read-only firewall audit locally if needed:

```bash
sudo ufw status verbose
sudo nft list ruleset
sudo iptables -S
sudo iptables -t nat -S
sudo ip6tables -S
```

Verify permissions and the model before deploying. Do not reinstall on an existing host.

## B. Deployment and one-shot acceptance

Preserve the original image once, before rebuilding. Check that no prior
rollback tag will be overwritten. Confirm the existing networks and database
are running. This recreates only Core and briefly interrupts its API.
Run the following in a Bash subshell with error checking.

```bash
set -euo pipefail
docker network inspect opsirra-demo >/dev/null
docker volume inspect opsirra-core_core-data >/dev/null
if docker image inspect opsirra-core-core:phase-03a-rollback >/dev/null 2>&1; then
  echo "Review existing rollback tag first"
  exit 1
fi
docker image tag "$(docker inspect opsirra-core-core-1 --format '{{.Image}}')" opsirra-core-core:phase-03a-rollback
export OPSIRRA_AI_GID="$(getent group opsirra-ai | cut -d: -f3)"
test -S /run/opsirra-ai/ollama.sock
test "$(stat -c %g /run/opsirra-ai/ollama.sock)" = "$OPSIRRA_AI_GID"
ai=(docker compose --env-file deployment/.env -f deployment/docker-compose.yml -f deployment/docker-compose.ai.yml)
export OPSIRRA_AI_ENABLED=true OPSIRRA_AI_PROBE=true
"${ai[@]}" config -q
"${ai[@]}" up -d --no-deps --build core
curl -fsS --retry 40 --retry-all-errors --retry-delay 2 http://127.0.0.1:8080/actuator/health
docker exec opsirra-core-core-1 id -G
docker exec opsirra-core-core-1 stat /run/opsirra-ai/ollama.sock
for attempt in {1..35}; do
  if docker logs opsirra-core-core-1 2>&1 | grep -F 'FOUNDATION_PROBE passed=true status=SUCCESS transport=unix'; then
    break
  fi
  sleep 1
done
docker logs opsirra-core-core-1 2>&1 | grep -F 'FOUNDATION_PROBE passed=true status=SUCCESS transport=unix'
ollama ps
df -h / .
```

Readiness is independent. Allow up to 30 seconds after startup for the
probe line before checking logs. Require `FOUNDATION_PROBE passed=true status=SUCCESS transport=unix`.
The asynchronous ready listener runs the fixed synthetic sample once per
start only when both switches are true. No external API or customer data.
Expect a live GPU entry. Preserve the evidence. Then disarm the probe in
the same shell, keeping inference enabled only if desired:

```bash
export OPSIRRA_AI_PROBE=false
"${ai[@]}" up -d --no-deps --no-build core
```

A plain docker restart preserves container environment, including a probe
flag that was left on. Explicitly recreate Core to change flags. The base
Compose file alone supplies neither the mount nor the flags. Use both
files for future changes to AI-enabled Core. For subsequent operations use the ignored deployment/.env on this host.
Set OPSIRRA_AI_ENABLED=true and OPSIRRA_AI_PROBE=false. Resolve
OPSIRRA_AI_GID from the local group whenever moving to another machine.
Never commit that file. Shell variables override the file. Unset stale
values before using it. The base configuration still defaults to AI off.

## C. Reboot, SSD reconnection and recovery

Run in a fresh Bash session. Reconnect the SSD first. Only mount the
expected device. A different UUID or directory is a reason to stop.
The mount path and UUID here are specific to this workstation.

```bash
set -euo pipefail
mnt=/media/anguenda/KINGSTON_TEST
disk=/dev/disk/by-uuid/41BF80FA75F95824
test -b "$disk"
mountpoint -q "$mnt" || udisksctl mount -b "$(readlink -f "$disk")"
test "$(findmnt -n -o UUID -M "$mnt")" = 41BF80FA75F95824
test -d "$mnt/opsirra/ollama/models"
df -h / "$mnt"
cd "$mnt/opsirra/opsirra"
systemctl is-active --quiet docker || sudo systemctl start docker
docker network inspect opsirra-demo >/dev/null
for v in opsirra-core_core-data opsirra-lab_{lab-data,logs,metrics,order-logs,payment-logs,positions}; do
  docker volume inspect "$v" >/dev/null
done
sudo systemctl start opsirra-ai-proxy.socket
test -S /run/opsirra-ai/ollama.sock
export OPSIRRA_AI_GID="$(getent group opsirra-ai | cut -d: -f3)"
test "$(stat -c %g /run/opsirra-ai/ollama.sock)" = "$OPSIRRA_AI_GID"
docker compose --env-file lab/.env -f lab/docker-compose.yml start
docker compose --env-file deployment/.env -f deployment/docker-compose.yml -f deployment/docker-compose.ai.yml start
curl -fsS --retry 40 --retry-all-errors --retry-delay 2 http://127.0.0.1:8080/actuator/health
docker ps
systemctl is-active ollama
ollama list
ss -lnt | grep 11434
```

The existing containers retain their mounts and settings on start. If the
directory is absent or host installation is broken, use the base-only
fallback below. Verify the correct external mount before recovering
Ollama. No need to restart a healthy provider. After an SSD loss, verify
the expected UUID and model location first, then manually recover:

```bash
test "$(findmnt -n -o UUID -M /media/anguenda/KINGSTON_TEST)" = 41BF80FA75F95824 &&
  test -d /media/anguenda/KINGSTON_TEST/opsirra/ollama/models &&
  sudo systemctl reset-failed ollama && sudo systemctl restart ollama
ollama list
systemctl status opsirra-ai-proxy.socket --no-pager
journalctl -u opsirra-ai-proxy.service -n 30 --no-pager
```

Repair proxy failures with `sudo systemctl restart opsirra-ai-proxy.service`
while the socket is active. For a missing socket restart the socket unit
and recheck ownership. Keep the parent directory intact. If the directory
itself was replaced, recreate Core to refresh its bind mount. Never pull
a replacement model as part of recovery.

## D. Shutdown and rollback

To stop existing Core and later the lab without deleting data:

```bash
docker compose --env-file deployment/.env -f deployment/docker-compose.yml stop
sudo systemctl stop opsirra-ai-proxy.socket opsirra-ai-proxy.service
docker compose --env-file lab/.env -f lab/docker-compose.yml stop
```

For AI-only shutdown with monitoring retained, switch back to base Compose
instead. This removes the AI mount and environment from Core. To restore
the original binary too, first run the optional image tag command.

```bash
# Optional full binary rollback, only when the saved image exists
docker image tag opsirra-core-core:phase-03a-rollback opsirra-core-core:latest
docker compose --env-file deployment/.env -f deployment/docker-compose.yml up -d --no-build --no-deps --force-recreate core
sudo systemctl disable --now opsirra-ai-proxy.socket
sudo systemctl stop opsirra-ai-proxy.service
curl -fsS --retry 40 --retry-all-errors --retry-delay 2 http://127.0.0.1:8080/actuator/health
```

The inactive host files and group are retained for review. To undo only
the host installation before deployment, use just the two systemctl commands.
No volume, network, model or DB removal.

## E. Test commands

2026-12-20 repository tests from the root:

```bash
for project in backend lab/order-service lab/payment-service; do
  ./backend/mvnw -o -f "$project" clean verify || break
done
(cd backend && OPSIRRA_AI_ENABLED=true OPSIRRA_AI_MODEL=qwen2.5:0.5b ./mvnw -o -Dtest=LiveProbeIT test)
bash deployment/ai/install-host.sh --check
timeout 100 bash deployment/ai/feasibility/run.sh --container
# Temporary Python dependencies for the isolated live production handler
deps=$(mktemp -d)
python3 -m pip --isolated install --require-hashes --only-binary=:all: --ignore-installed --target "$deps" -r deployment/ai/requirements.txt
PYTHONPATH="$deps" timeout 100 bash deployment/ai/feasibility/run.sh --container --live --production
```

Backend 51/51, no skips, both lab builds passed with no tests, HTTP live
probe passed in 454 ms. Eight proxy tests passed including cancellation,
single-flight rejection, drip-fed response deadline, peer identity, policy,
size and redirect controls. The synthetic container fixture saw peer closes
at 493 ms before headers and mid-body for 500 ms deadlines. Denied and
missing sockets produced UNAVAILABLE and recreation restored SUCCESS.
The production handler with a disposable Core image and networking disabled
completed three real calls in 3504, 139 and 138 ms with 100% GPU. It used
the production adapter and fixed container path, a temporary socket group,
a test entry point and a temporary host listener on Unix only.

For deployed acceptance, check the running unit, probe, outage behavior,
recovery, both smoke scripts and the storage, network and volume inventory.
Run on the existing demo only. The second script restarts Core and briefly
interrupts Prometheus and order traffic.

```bash
python3 lab/smoke.py
python3 lab/monitoring-smoke.py --interrupt
docker ps
docker volume ls
docker network ls
ss -lnt | grep 11434
df -h / .
```

If the lab has been idle for over an hour, send normal traffic first
(`curl -fsS -X POST "http://127.0.0.1:8081/orders?scenario=NORMAL"`)
and allow Alloy time to ship fresh labels before retrying a Loki check.
Avoid maintenance during an active interruption run.
