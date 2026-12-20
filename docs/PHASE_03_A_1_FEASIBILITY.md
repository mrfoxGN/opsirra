# Phase 03-A.1 · Unix socket feasibility

On 2026-12-20 at base commit `7c93f00`, Spring AI 1.1.8 completed native
schema-constrained chats through a Unix domain socket. This is an isolated
experiment. The deployed Core still defaults to AI off. No proxy service
or production socket is installed.

This is a historical feasibility report. The [production runbook](PHASE_03_A_1_DOCKER_OLLAMA.md)
supersedes its transport and deployment instructions. The harness now compiles
the production adapter directly. jetty.patch is historical and must not be applied.

## Transport decision

Use Spring's [JettyClientHttpRequestFactory](https://docs.spring.io/spring-framework/docs/6.2.1/javadoc-api/org/springframework/http/client/JettyClientHttpRequestFactory.html)
with the [Jetty HTTP client](https://jetty.org/docs/jetty/12/programming-guide/client/http.html)
for the optional socket transport. Boot 3.5.16 selected Jetty 12.0.36.
The only direct experimental dependency is org.eclipse.jetty:jetty-client.
Spring AI accepts the configured RestClient builder. The probe overrides
Jetty's newRequest(URI) to select Transport.TCPUnix and disables redirects.
Jetty handles HTTP framing. The HTTP URI provides the logical authority.
The isolated container has no route to host Ollama.

| Choice | Maintenance and isolation |
|---|---|
| Custom Java request factory | Requires maintaining framing, limits, errors and cancellation. No demonstrated need. |
| Container loopback bridge such as socat | Keeps the JDK client, adds a process, listener, lifecycle and an extra cancellation hop. Requires the same restricted host proxy. Evaluated by design only. |
| Spring factory and Jetty | Direct HTTP over Unix sockets, no extra container listener or bridge. Small Java customization for transport selection and explicit abort. Tested. |

Keep the host JVM's existing JDK HTTP path and strict loopback URL validator.
For production use an explicit opt-in transport with a fixed socket path,
no TCP fallback and no dependency on provider availability during startup.
Keep the existing Execution boundaries, typed validator and one attempt.
Use a stable socket directory mounted read-only only into Core and a
dedicated socket group. Deny callers with unexpected peer credentials.
Never grant production Core the developer's host group.

## Repeat the experiment

From the repository root as a non-root user with JDK 21, Python 3, curl,
patch, Maven wrapper access and the installed model for live mode:

```bash
# Synthetic only
timeout 100 bash deployment/ai/feasibility/run.sh
# Host JVM through socket, including three real calls
timeout 100 bash deployment/ai/feasibility/run.sh --live
# Disposable instance of the running Core image, network disabled
timeout 100 bash deployment/ai/feasibility/run.sh --container --live
ollama ps
```

The harness copies the AI sources into a private mktemp directory, patches
only that copy and resolves a temporary Maven classpath. Maven can populate
its dependency cache. The container uses the running image ID and its
default user with a separate Java entry point, temporary classes and jars,
read-only mounts, no capabilities and no Docker socket. It runs the probe,
not the deployed Spring Boot process. The fixture verifies Linux peer UID
10001 in container mode. Its temporary group grant maps the invoking user's
GID so the test can demonstrate group access without privileged chown.
The parent temporary directory is private. Production ownership and
systemd activation remain untested.

The Python fixture is a test double with an explicit live mode. Never
install it as a service. It accepts one request at a time, rebuilds chat
requests with fixed generation options and forwards only to
`127.0.0.1:11434/api/chat` with `qwen2.5:0.5b`. No real evidence is used.
Production needs a maintained HTTP server, strict parsing and validation
without assertions, bounded admission, absolute upstream deadlines and
disconnect propagation. No arbitrary headers, paths, tools or models
should reach Ollama.

## Results

| Check | Observation |
|---|---|
| Final disposable container | Three SUCCESS results in 154, 141 and 137 ms. Host Ollama reported 100% GPU and 4096 context. |
| Final host JVM | Three SUCCESS results in 145, 139 and 137 ms. An earlier first host request took 8814 ms. |
| Contract | Provider identity, schema, system/user roles, token limits, HEALTHY, bounded summary and exactly the demo evidence ID checked. |
| Negative policy controls | HTTP 403 for pull, wrong model, streaming and tools. |
| Malformed assistant content and oversized envelope | INVALID_OUTPUT and OUTPUT_TOO_LARGE. |
| Container deadline before headers and during body | 500 and 499 ms caller times. Fixture observed peer close after 493 and 477 ms from request handling. |
| Permission and recovery | Socket 0660 worked, mode 000 and missing socket returned UNAVAILABLE. Recreating it in the same directory restored SUCCESS with the same client. |
| Monitoring | ExecutionTest and LifecycleTest passed 12 tests, zero skips. LifecycleTest used a refused HTTP provider and isolated PostgreSQL, then checked health and incident processing. Deployed Core health was UP. |

The first immediate back-to-back timeout run failed before the second
request reached the fixture. Execution can still hold the worker while
cancellation completes. The harness allows 100 ms before testing recovery.
The socket close establishes client cancellation. It does not establish
that Ollama stops GPU work. The stalled responses are simulated.
Before deployment verify proxy shutdown and restart, actual socket group
and app permissions, timeout during a real upstream call, and monitoring
with the socket transport selected. No reboot was performed.

## After Ubuntu reboot or external SSD reconnection

These are manual steps for this host and its existing containers. Run as
anguenda in a Bash session. Keep the existing volumes and .env files.
The observed SSD UUID is more stable than the device name. If the mount
check fails, stop and inspect the mount location. Do not create a replacement
model directory on the internal disk.

```bash
set -e
disk=/dev/disk/by-uuid/41BF80FA75F95824
mnt=/media/anguenda/KINGSTON_TEST
test -b "$disk"
if ! mountpoint -q "$mnt"; then
  udisksctl mount -b "$(readlink -f "$disk")"
fi
mountpoint -q "$mnt"
test "$(findmnt -n -o UUID -M "$mnt")" = 41BF80FA75F95824
findmnt -M "$mnt"
df -h / "$mnt"
cd "$mnt/opsirra/opsirra"
test -f deployment/.env
test -f lab/.env
systemctl is-active --quiet docker || sudo systemctl start docker
docker network inspect opsirra-demo >/dev/null
for v in opsirra-core_core-data opsirra-lab_{lab-data,logs,metrics,order-logs,payment-logs,positions}; do
  docker volume inspect "$v" >/dev/null
done
# Resume existing containers only. No builds or resource creation.
docker compose --env-file lab/.env -f lab/docker-compose.yml start
docker compose --env-file deployment/.env -f deployment/docker-compose.yml start
docker ps --format '{{.Names}} {{.Status}}'
curl -fsS --retry 40 --retry-all-errors --retry-delay 2 http://127.0.0.1:8080/actuator/health
```

Expect eight OPSIRRA containers, both databases healthy and Core UP.
If containers are absent, inspect Compose and volume inventory before
recreating anything. The running host has both Docker and Ollama enabled.
Core has no automatic restart policy. After an SSD-only reconnection
already running containers can stay up.

Optional AI checks follow separately. Ollama checks mountpoint availability
before startup. If the disk was absent at boot or disconnected during use,
restart Ollama after verifying the disk. This interrupts other local inference.

```bash
test -d /media/anguenda/KINGSTON_TEST/opsirra/ollama/models
systemctl show ollama -p ActiveState -p ExecStartPre
systemctl show ollama -p Environment --value | tr ' ' '\n' | grep '^OLLAMA_MODELS='
# Only when recovery is necessary
sudo systemctl reset-failed ollama
sudo systemctl restart ollama
systemctl is-active ollama
ss -lnt | grep 11434
curl -fsS --retry 10 --retry-all-errors http://127.0.0.1:11434/api/tags
ollama list
```

Require only 127.0.0.1:11434 and the installed qwen2.5:0.5b model
(a8b0c5157701). If absent, inspect the mount and service logs with
`journalctl -u ollama -n 50 --no-pager`. Do not pull a model.
Run the disposable container command above for optional validation.
It creates its own temporary proxy and removes it on exit. No persistent
AI service or Compose override is needed for this experiment.
