# Phase 03-A · Spring AI foundation

Core stays at 0.2.0 on Java 21, Boot 3.5.16 and Modulith 1.4.14.
The [1.1.8 reference](https://github.com/spring-projects/spring-ai/blob/v1.1.8/spring-ai-docs/src/main/antora/modules/ROOT/pages/getting-started.adoc)
supports Boot 3.5.x and the [release notes](https://github.com/spring-projects/spring-ai/releases/tag/v1.1.8)
record the update to Boot 3.5.15. Maven resolved spring-ai-bom and
spring-ai-starter-model-ollama at 1.1.8 with the existing Boot patch.
See [ADR 009](decisions/ADR-009.md) and the [tagged Ollama adapter guide](https://github.com/spring-projects/spring-ai/blob/v1.1.8/spring-ai-docs/src/main/antora/modules/ROOT/pages/api/chat/ollama-chat.adoc).

## Execution and trust

The public com.opsirra.ai package exposes Agent and StructuredModel.
Agents supply a stable ID, typed input, record type and Java validation predicate.
Construct a Context with a correlation UUID, optional incident and investigation
UUIDs, an absolute deadline and up to 16 authorized evidence IDs of 1–64
ASCII letters, digits, underscores or hyphens. Future read-only lookups must
resolve those IDs against caller permissions and verified service mappings
before passing bounded extracts to generate. Treat repository, database and
log text as hostile data. Never turn model text into a query, command, URL,
identity, authorization decision or verified finding. No tools are registered.
Monitoring, API handlers, persistence, migrations and schedulers remain independent of AI.

Spring AI handles chat serialization and provider decoding. BeanOutputConverter
generates the native [Ollama JSON schema](https://docs.ollama.com/capabilities/structured-outputs)
sent in format. A dedicated strict Jackson reader binds the entire answer
to the requested record, rejecting extra fields, duplicates, trailing content,
missing/null constructor arguments and numeric enums. Agents must check
semantic bounds including numeric ranges and evidence membership. The opt-in
FOUNDATION_PROBE requires HEALTHY, ERROR or UNKNOWN, a nonblank summary of
at most 120 characters and exactly one authorized ID. Native constraints
cannot establish truth. No prompt, answer or token estimates enter logs or
metrics. Do not enable wire logging or send customer data.

## Host settings

Use Spring environment binding in the host JVM. The default Compose stack
does not forward AI settings. Container loopback belongs to that container.
For optional Unix transport and the synthetic ready listener see the [Phase 03-A.1 runbook](PHASE_03_A_1_DOCKER_OLLAMA.md).

| Environment variable | Default | Allowed |
|---|---|---|
| OPSIRRA_AI_ENABLED | false | true or false |
| OPSIRRA_AI_PROVIDER | ollama | ollama |
| OPSIRRA_AI_MODEL | unset | explicit local name:tag |
| OPSIRRA_AI_URL | http://127.0.0.1:11434 | HTTP IPv4 loopback with explicit port |
| OPSIRRA_AI_CONNECTMS | 1000 | 1–5000 ms |
| OPSIRRA_AI_DEADLINEMS | 30000 | connect timeout through 60000 ms |
| OPSIRRA_AI_INPUTCHARS | 4096 | 1–8192 combined instruction and evidence UTF-16 units |
| OPSIRRA_AI_OUTPUTCHARS | 2048 | 1–8192 answer UTF-16 units |
| OPSIRRA_AI_CONCURRENCY | 1 | 1–4 workers, no queue |
| OPSIRRA_AI_RETRIES | 0 | zero only |

Disabled calls return AI_DISABLED. Invalid bound settings disable inference
with MISCONFIGURED. Malformed integer or boolean syntax can fail Spring
binding at startup. Keep credentials out of these fields. No startup probe,
pull or remote fallback. Each call has one attempt, 256 generated tokens,
4096 context tokens and a 64 KiB HTTP response cap. Character limits do
not guarantee token fit. Leave space for schema and generation. The shorter
of context and configured deadline bounds the caller. Cancellation interrupts
the worker, which retains its slot until exit. The server may continue processing.
Call outside transactions and scheduling threads. Results carry elapsed
milliseconds, configured model when active, and a value only on SUCCESS.
Handle BUSY, TIMEOUT, UNAVAILABLE, INPUT_TOO_LARGE, OUTPUT_TOO_LARGE,
INVALID_OUTPUT and INTERNAL_ERROR without changing incident state.

## Acceptance from the repository root

Run on the host with Java 21, Docker access, the existing demo stacks and
a populated Maven cache. Keep AI settings scoped to the live probe so the
normal tests use their own providers. The interruption run briefly stops
Core, Prometheus and the order service. It generates lab incidents.

```bash
(
set -e
df -h / .
ss -lnt | grep 11434
curl -fsS http://127.0.0.1:11434/api/tags
for project in backend lab/order-service lab/payment-service; do
  ./backend/mvnw -o -f "$project" verify
done
(
  cd backend
  export OPSIRRA_AI_ENABLED=true OPSIRRA_AI_MODEL=qwen2.5:0.5b
  export OPSIRRA_AI_DEADLINEMS=60000
  for i in 1 2 3 4 5; do
    ./mvnw -o -Dtest=LiveProbeIT test
  done
  ollama ps
)
for stack in lab deployment; do
  docker compose --env-file "$stack/.env" -f "$stack/docker-compose.yml" config -q
done
python3 lab/smoke.py
python3 lab/monitoring-smoke.py --interrupt
curl -fsS http://127.0.0.1:8080/actuator/health
docker ps --format '{{.Names}} {{.Status}}'
docker network inspect opsirra-demo --format '{{range .Containers}}{{println .Name}}{{end}}'
docker volume ls -q | grep opsirra
df -h / .
)
```

## Docker connectivity

On this Linux system the existing systemd service listens only on host
127.0.0.1. The following negative control returned connection refused.

```bash
docker exec opsirra-core-core-1 bash -c 'echo > /dev/tcp/127.0.0.1/11434'
```

A host gateway alias alone cannot reach a host loopback listener and the
adapter rejects non-loopback URLs. Keep Compose AI disabled and run the
acceptance JVM alongside Ollama on the host. If container inference becomes
a requirement, it needs a separately reviewed private path, for example
a relay on Core's loopback connected to a host Unix socket. No relay,
published Ollama port or host networking was added. The deployed Core JAR
contained Spring AI 1.1.8 and all 12 AI class files matched the host build
byte for byte.

## Validation on 2026-12-20

Base commit `7ab7ad0`, Java 21, Ollama 0.40.25, qwen2.5:0.5b
(`a8b0c5157701`, Q4_K_M). The tags API reported the installed model.
During live validation `ollama ps` showed 100% GPU and 4096 context.

The original free-text probe returned INVALID_OUTPUT in 463 ms. A diagnostic
repeat through LocalChat found parseable JSON with three fields, a 109-character
summary and one ID. The ID did not match demo and the classification was
not HEALTHY. The validator correctly rejected that result. The test now
supplies a JSON evidence array and a check message, with explicit rules for
passed, failed and inconclusive checks. The expected classification is absent
from the sample. Production code and validation predicates are unchanged.

The revised probe passed in 339 ms and five separate Maven repeats passed
in 338, 374, 339, 326 and 326 ms. These are Execution elapsed times including
schema generation, chat and parsing. They are separate from the operator's
126 ms direct runtime measurement. Each acceptance requires matching provider
model, HEALTHY, a nonblank summary of at most 120 characters and exactly
the authorized demo ID. This narrow fixture demonstrates prompt sensitivity.
It establishes no accuracy guarantee for arbitrary evidence or other classes.

Backend verify passed 49 tests with zero failures, errors or skips including
Modulith verification, persistence, upgrade and incident lifecycle. Both lab
builds passed and reported no tests. LiveProbeIT is selected separately.
The following faults used deterministic local fixtures, leaving Ollama up.

| Fixture | Observed result |
|---|---|
| Expired deadline, interrupted worker, delayed HTTP | TIMEOUT, cancellation and HTTP timeout verified |
| Occupied worker | BUSY without queuing |
| HTTP 503 or refused connection | UNAVAILABLE, one attempt on 503, lifecycle still functional |
| Truncated HTTP JSON envelope | UNAVAILABLE, no value |
| Trailing JSON inside assistant content | INVALID_OUTPUT, no value |
| Wrong model, invalid fields or unauthorized ID | INVALID_OUTPUT |
| Oversized input, answer or HTTP envelope | INPUT_TOO_LARGE or OUTPUT_TOO_LARGE |

Both Compose configurations passed validation. Phase 01 smoke verified both
service mappings, both telemetry providers, normal, slow and error traffic,
historical availability, error counters and failure logs. Flyway versions
1–4 succeeded. Both Core roles and shop_app were non-superusers and shop_app
had receipt sequence usage.

Phase 02 monitoring smoke exited 0 with interruptions. It confirmed transient
tolerance, sustained failure, incident updates, resolution, recurrence and
persistence across Core restart. Prometheus loss produced UNKNOWN without a
false availability incident. Provider recovery, second resolution, order
outage detection, recovery and the final Phase 01 smoke all passed.

Core finished UP with eight running containers, seven Opsirra volumes and
only Core, Prometheus and Loki on opsirra-demo. Ollama still listened only
on 127.0.0.1. Internal and external free space measured 18 GB and 195 GB.

**Decision: READY for Phase 03-B** under the host-only acceptance scope.
The deployed service remains AI-disabled. No container inference or
production model quality claim is implied.
