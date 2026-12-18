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
No listener, API, persistence, migration or scheduler uses AI.

Spring AI handles chat serialization and provider decoding. BeanOutputConverter
generates the native [Ollama JSON schema](https://docs.ollama.com/capabilities/structured-outputs)
sent in format. A dedicated strict Jackson reader binds the entire answer
to the requested record, rejecting extra fields, duplicates, trailing content,
missing/null constructor arguments and numeric enums. Agents must check
semantic bounds including numeric ranges and evidence membership. The test-only
FOUNDATION_PROBE requires HEALTHY, ERROR or UNKNOWN, a nonblank summary of
at most 120 characters and exactly one authorized ID. Native constraints
cannot establish truth. No prompt, answer or token estimates enter logs or
metrics. Do not enable wire logging or send customer data.

## Host settings

Use Spring environment binding in the host JVM. The default Compose stack
does not forward AI settings. Container loopback belongs to that container.
Keep this development probe on the host and leave the existing networks alone.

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

Use only the existing isolated demo with its configured credentials and
volumes. The interruption run briefly stops Core, Prometheus and order service.

```bash
(cd backend && ./mvnw dependency:tree && ./mvnw clean verify)
for stack in lab deployment; do
  docker compose --env-file "$stack/.env" -f "$stack/docker-compose.yml" config -q &&
  docker compose --env-file "$stack/.env" -f "$stack/docker-compose.yml" up -d --build
done
python3 lab/smoke.py
python3 lab/monitoring-smoke.py --interrupt
```

After operator approval and [local runtime installation](https://docs.ollama.com/linux),
start a dedicated foreground server in another terminal. Use Ctrl-C there
to stop only Ollama. Keep the port private.

```bash
OLLAMA_HOST=127.0.0.1:11434 OLLAMA_NO_CLOUD=1 CUDA_VISIBLE_DEVICES=-1 ollama serve
```

Inspect existing models first. The single candidate
[qwen2.5:0.5b](https://ollama.com/library/qwen2.5:0.5b) is a 398 MB
quantized model. CPU inference avoids GPU setup. Runtime, context cache and
parallel calls need additional memory. Keep at least 5 GB disk free.
Only pull if absent and approved.

```bash
ollama list
ollama pull qwen2.5:0.5b
(cd backend && OPSIRRA_AI_ENABLED=true OPSIRRA_AI_MODEL=qwen2.5:0.5b \
  OPSIRRA_AI_DEADLINEMS=60000 ./mvnw -Dtest=LiveProbeIT test)
```

The opt-in test requires HEALTHY for the fixed demo check, validates the
evidence ID and returned model identity, and reports elapsed time.

## Validation on 2026-12-18

Java 21 clean verify passed 47 tests with zero failures, errors or skips.
Fake answers exercised strict validation and concurrency. Loopback HTTP
tests verified schema, model selection, transport timeout, response size,
identity and one attempt on 503. The full Core lifecycle test exercised a
refused AI connection before checking health, incident state and events.
Both Compose configurations and builds passed. Both smoke scripts passed
with AI disabled, including restart, Prometheus interruption and order
outage recovery. All eight containers were running afterward and seven
Opsirra volumes remained. Core reported UP.

Live inference is pending operator approval for the runtime and model.
No installed Ollama or running local provider was found. The HTTP tests
do not prove model quality or native schema compliance in real inference.
