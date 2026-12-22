# Phase 03-E — bounded advisory investigations

Core is healthy on V7 according to the deployment report. The first live run stopped at ORCHESTRATION with INVALID_OUTPUT, zero collector executions and a released lease. The exact cause remains unknown. E.6 is an offline candidate. End-to-end acceptance remains pending.

## E.6 constrained generation

Earlier synthetic results supplied by the operator showed 2/6 orchestration successes for Qwen 2.5 0.5B. The 3B model scored 0/6 orchestration, 0/2 diagnosis, 2/2 resolution and 0/2 validation. Failures included foreign citations, duplicate causes, premature FINISH and unsupported approval. A separate 3B experiment with shorter prompts and restricted action and evidence arrays scored 6/6 on orchestration with warm latency of 0.28–0.44 seconds. It changed multiple variables and tested one role. These are historical observations, with no E.6 benchmark or production success implied.

PlanningContext projects the phase, remaining budget, unused grants, outcomes and visible evidence. GenerationConstraints specializes the Spring AI record schema for each call. Java keeps the original IDs, validates the typed result and rejects invalid combinations without repairs or retries.

- Initial collection requires a nonempty subset of available collectors with no repeats. Without evidence, citations must be empty. Without choices only FINISH is legal. Replanning respects requested collectors and permits standalone FINISH. A full workflow cannot approve a report by finishing collection early.
- Diagnosis permits up to three distinct causes. Every supporting ID must match a measured symptom. Opposing IDs are disjoint. High confidence needs two sources without opposition. Correlation has zero or 2–4 IDs. NEED_MORE requires gaps matching available requests. INSUFFICIENT requires gaps and no request.
- Advice is limited to diagnosed causes, their support and applicable advisory actions. Java checks each association. Review separates ACCEPT with no issues from REJECT or REVISE with issues. Java independently rechecks grounding and coverage before acceptance.

The proxy rebuilds the expected specialization from pinned templates and the accompanying context and compares the entire canonical schema. It bounds depth at 12, arrays at 16, schema at 8192 canonical bytes and evidence at 16 distinct canonical UUIDs. Unphased foundation and legacy formats still require exact approval. The proxy checks shape consistency. Only Java has the authoritative collector grants and snapshot. Neither prompts nor model outputs can grant execution rights.

[Ollama structured output](https://docs.ollama.com/capabilities/structured-outputs) supports supplying a schema. [Grammar conversion limitations](https://github.com/ggml-org/llama.cpp/blob/master/grammars/README.md#json-schemas--gbnf) are a reason to keep uniqueness and cross-field checks in Java. Offline tests compare real Java schema maps with the repository proxy and feed invalid outputs through the parser. They cannot establish how the installed runtime enforces anyOf, enum or array bounds. The existing 256-token generation limit can still truncate long responses.

### Explicit synthetic benchmark

From the repository root, after authorizing local inference, choose exactly one already installed model.

```bash
bash backend/benchmark-reasoning.sh qwen2.5:3b
```

Use `qwen2.5:0.5b` for the historical baseline or `qwen2.5:7b` for the E.11 Unix candidate. The 3B model is an evaluation candidate only and requires license review before commercial adoption. The script checks the local inventory, uses an isolated offline Maven build and calls the existing test-mode loopback client. It sends only synthetic scenarios and uses the workflow prompts, schemas and validators. It never pulls a model or changes the production Unix proxy allowlist. Running the benchmark may consume GPU resources. Run it outside active investigations.

### E.10 scoring and acceptance

The default run reports results. Add `--accept` after the selected local model to require a passing result. A missing report, missing or duplicate case, failed assertion or failed agent exits nonzero. The benchmark never changes the production model or executes an action.

There are 12 independent inference cases per agent. Case names seed stable UUIDs and observations use a fixed one-minute window. Fresh deadlines and measured elapsed times remain live. The expected records are local scoring data and never enter the model input. The four scripted duplicate-output checks (actions, causes, suggestions and issues) run separately through the real parser. They do not add model successes.

| Agent | Required behavior |
|---|---|
| Orchestration | Include the designated available collector for the incident or requested gap. Never reuse a failed collector. Finish when no choices remain. Cite only visible evidence. |
| Diagnosis | Match sufficiency, gaps, requests and evidence direction for every expected cause. Rank the incident-specific cause first in competing cases. Confidence remains model-selected within Java constraints. |
| Resolution | Cover the ranked causes in order with one targeted review each, citing the matching support. Check benefit, risk, prerequisite and verification separately for every step. |
| Validation | Accept sound drafts. Reject or revise flawed drafts with the expected issue and relevant citation. A disruption risk paired only with read access is unsafe in these fixtures. |

For the synthetic read-only reviews, acceptable risks are a false positive or delayed recovery. Require read-only access. HTTP errors call for error-rate review and rechecking errors. Availability calls for service-health review and rechecking availability. Database pressure and connection failure call for capacity review, locks for lock review and slow operations for service-health review. All database cases require a database recheck. Expected benefits are fewer errors, restored availability, reduced contention or reduced latency as mapped in `BenchmarkCases`.

Each metric uses all 12 calls for that agent. Structure means typed parsing including record invariants. Acceptance means Java validation succeeded. Missing answers earn no quality credit. Quality requires every applicable check. The E.10 gate requires at least 90% quality per agent, 100% structure, Java acceptance, grounding, verdict, risk, prerequisite and verification where applicable, and nearest-rank p95 at most 10 seconds per agent. Mean and p95 include cold starts and failures. Logs identify only fixed cases, status, failed checks and timings. These are benchmark criteria, not runtime policy. Scripted tests validate the scorer and do not measure model accuracy.

### E.10.1–E.10.3 operational reasoning

Review of all 48 cases found two kinds of expectations. Collector grants, failed attempts, matching citations, contradiction handling, safe advice and review coverage are enforceable constraints. The preferred first collector, exhaustive ranking of competing symptoms, exact issue label and one review per ranked cause are stricter evaluation choices. Several may have defensible alternatives in a real incident. The benchmark keeps those expectations and its original thresholds. Connection indicators justify investigation only. A historical total alone cannot establish current activity. Review benefits are intended outcomes, never evidence of recovery.

The model orders action, cause and supporting IDs in a transient `ActionPlan`. The immutable `OperationalKnowledgeCatalog` maps approved pairs to full `Advice` records. Read-only reviews require read access. Escalation requires owner approval and aims to clarify the cause. Strong corroboration makes delayed recovery the primary risk. Otherwise the primary risk is a false positive. For slow operations, log-only timeout evidence calls for a log recheck and measured long transactions call for a database recheck. These labels do not exclude other contextual risks.

Java and the proxy separately check the operational contract before allowing acceptance. The reviewer can still reject a conforming proposal. No generated metadata, command or new journal type is accepted. Existing journal entries remain readable. Catalog changes require explicit matching proxy rules and compatibility tests.

### E.10.5 operational decision policy

Read-only reviews remain available for each supported cause. Escalation is an additional option for an unopposed zero availability ratio, an unopposed HIGH hypothesis supported by distinct sources, or a previous REJECT with UNSAFE_ADVICE citing support for that hypothesis. A revision request alone does not qualify. These checks grant no execution rights. Java rechecks the selected actions and the final draft against the catalog. The proxy reconstructs eligibility from measurements, citations and review context.

Each ranked hypothesis must cite the opposing observations up to the four-ID limit. Opposition prevents HIGH confidence. INSUFFICIENT carries gaps without hypotheses, correlation or requests. NEED_MORE uses gaps for available collectors. Array uniqueness is requested in the schema and Java independently checks duplicate causes and references. Java rejects an attempted approval with unresolved violations. For a rejection or revision it retains the independent verdict and citations and adds any missing deterministic issues.

### E.7 preloaded comparison

Run one installed model at a time. For a cold trial, confirm the model is absent from `ollama ps` and run the benchmark directly. For a warm trial, preload outside the 30-second inference deadline before running the same scenarios.

```bash
model=qwen2.5:7b
curl -fsS --max-time 180 http://127.0.0.1:11434/api/generate \
  -d "{\"model\":\"$model\",\"options\":{\"num_ctx\":4096},\"stream\":false}" &&
  bash backend/benchmark-reasoning.sh "$model" && ollama ps
```

Each case logs status, parsing and rubric outcome without prompts or responses. Compare warm scores separately from cold availability. A TIMEOUT can leave the single inference slot BUSY until the transport exits. Use the model row in `ollama ps` for resident size because device-wide memory can include other cached models.

## Execution and trust

The explicit Java entry point is `Orchestrator.investigate(requestId, investigation, incident, authorized, cancellation)`. Supply a trusted incident opening and Java-authorized subset of METRICS, LOGS and DATABASE. Use the returned run's canonical ID with `InvestigationReport.load(investigations, id)`. The older `execute` method is the E.2 collection-only path. A collection-only completion is never an approved report. There is no incident listener, public endpoint or remediation executor.

1. The engine claims the investigation once. The orchestrator intersects grants with unambiguous registered collectors, checks incident/service/environment identity and requests an atomic parallel selection. Each fixed-window collector may run once. A collection stage has a common immutable snapshot. The engine commits in plan order and renews the lease during planning.
2. The diagnosis agent ranks candidates with confidence, supporting and opposing evidence IDs, correlations, gaps and a sufficiency decision. If needed the orchestrator selects from the requested, remaining grants and diagnoses the new snapshot. No proposal can change the service, window, targets, query or environment.
3. The resolution agent receives structurally validated candidates. Its ordered suggestions are operator reviews or escalation. Each binds a cause and supporting observations to an expected benefit, risk, prerequisite and verification step.
4. The validation agent receives the diagnosis, original observations and proposal. It can accept, request revision or reject. At most one changed draft and a fresh review are allowed, only with two remaining calls. A second rejection, missing evidence or failed inference never grants approval.

Only a completed full run ending in acceptance exposes `approvedAdvice()`. Observations and proposed correlations are separate. Confirmed findings are directly measured symptoms. A proposed cause remains a hypothesis even after acceptance. A review says nothing about whether an operator acted or service recovered. Check the journal for failed phases, rejected drafts and gap requests. Partial reports retain observations and drafts for review. A run with no usable evidence fails. Cancellation and the investigation deadline remain terminal fences.

The defaults and ceilings are `opsirra.reasoning.max-rounds=3`, `max-calls=8` and `deadline-seconds=120` under that prefix. Collection choices, analysis, advice, reviews and revisions share one in-process budget. Each attempted inference consumes a call. There are no automatic retries. A newly admitted run uses the earlier of the reasoning and investigation deadlines. Owner loss requires explicit recovery to INTERRUPTED. A replay returns the existing run without resuming or replenishing its budget.

The existing Spring AI client, fixed local model, Unix credentials, single-flight proxy, request/response caps and disabled tool execution remain in effect. The proxy accepts exact foundation and reviewed reasoning formats only. Context contains at most 16 evidence IDs and 3,400 characters of structured data. Cited inputs are retained ahead of other observations. Oversized required context fails closed. Strict parsing and Java checks enforce enum choices, applicable evidence keys, visible citations, authorization, recommendation relevance and review coverage. Confidence and semantic correctness still require human review. Counter totals are historical signals, not proof of activity in the incident window.

## Persistence and offline checks

V6 stores attempts and observations but drops non-evidence outputs. V7 adds only `investigation_reasoning` and its append guard. The coordinator commits typed decisions and sanitized statuses in order under the active owner lease. Each row is limited to 8 KiB and each investigation to eight rows. The runtime role has read and restricted insert rights. No prompt, raw response, log message or secret is recorded. V6 runs remain readable with no decisions. Older binaries can fail Flyway validation against a newer database, so plan rollback with a migration-aware artifact.

From the repository root in Bash, keep Maven away from the deployed bind mount. This targeted suite uses scripted models and local fake servers.

```bash
set -euo pipefail
work=$(mktemp -d /tmp/ops-e6-tests.XXXXXXXX)
cp -R backend/{.mvn,mvnw,pom.xml,src} "$work/"
proxy="$PWD/deployment/ai"
(cd "$work" && PYTHONPATH=/opt/opsirra-ai ./mvnw -o -Dcheck.proxy="$proxy" -Dtest=OperationalKnowledgeCatalogTest,ReasoningBenchmarkTest,GenerationTest,ReasoningTest,OrchestratorTest,ArchitectureTest,ExecutionTest test)
PYTHONPATH=/opt/opsirra-ai python3 -B -m unittest discover -s deployment/ai -v
```

## E.11.2–E.11.3 staged Unix inference

The uncommitted candidate is based on c00024f. Preserve the ignored `releases/e11.3-c00024f/` directory on the host. It holds the packaged Core, proxy, AI Compose fragment, readiness check, checksum manifest and a matching `rollback/` set captured from the previous 0.5B deployment. Both archives contain identical V1–V7 migrations. The deployed Maven target is untouched. Never use it to rebuild a running service.

Run `bash deployment/ai/release.sh check` from the repository root for offline validation of both bundles. It verifies the pinned manifest and resolved Compose configuration without restarting services. The release uses the existing socket, service account, peer UID check, local dependencies, image and loopback-only Ollama process. Never open an Ollama port to the container or use the initial host installer for an upgrade.

**After separate deployment approval**, confirm a maintenance window, verified backup, no active investigations, the original container image and a healthy existing V7 database. Run `bash deployment/ai/release.sh deploy`. It checks the socket and database version, verifies the installed 7B digest, preloads the model outside the investigation budget and switches the proxy and Core together. No probes are enabled. Check Core health and the proxy socket. A healthy Core alone does not establish inference quality.

**Rollback** if startup, authorization or schema checks fail. Keep investigations stopped and run `bash deployment/ai/release.sh rollback` with the same V7 database available. It restores the captured proxy and read-only 0.5B Core mount, with probes disabled. Check service health and confirm the effective model and mount. Keep using the matching release fragment and JAR for future recreations. Do not mix the old proxy with the new JAR or restore database volumes. If rollback is blocked, leave Core stopped until the matching pair is verified.

**Before each separately authorized live run**, use `python3 -IB releases/e11.3-c00024f/readiness.py`. A cold, expiring or mismatched runner blocks the procedure. Run `timeout 195 python3 -IB releases/e11.3-c00024f/readiness.py --warm` on the host and require success before creating a request. This loads only the pinned local model with a 4096-token context and requests 30 minutes of residency. Recheck after idle periods or other GPU workloads. This is a point-in-time operator check. It does not extend the 29-second proxy, 30-second inference or 120-second reasoning deadlines.

## Manual live exercise after separate approval

Use a maintenance window, a verified backup and the existing lab configuration. The following commands are for an operator on the Docker host, from the repository root in one Bash session. They assume the approved E.11 deployment is already healthy and recreate Core to toggle the probe. V7 must already be applied. The exercise writes an investigation. Do not run on a host without permission for those changes.

### Preflight, read only

Use the same source revision as the targeted regression. Confirm at least 7 GB free, the existing local model, socket permissions, current V7 and a verified lab service with a real incident and recent telemetry. Inspect the selected ID before continuing. If there is no suitable incident, stop. No credentials or profile details are needed in the prompt.

```bash
set -euo pipefail
test "$(df --output=avail -B1 / | tail -1)" -ge 8000000000
bash deployment/ai/release.sh check
release="$PWD/releases/e11.3-c00024f"
export OPSIRRA_CORE_JAR="$release/core.jar"
cmp "$release/proxy.py" /opt/opsirra-ai/proxy.py
python3 -IB "$release/readiness.py"
systemctl is-active opsirra-ai-proxy.socket
stat -c '%U:%G %a %n' /run/opsirra-ai/ollama.sock
export OPSIRRA_AI_GID="$(getent group opsirra-ai | cut -d: -f3)"
export OPSIRRA_AI_ENABLED=true OPSIRRA_AI_PROBE=false OPSIRRA_INVESTIGATION_PROBE=false
export OPSIRRA_DATABASE_PROBE=false OPSIRRA_REASONING_PROBE=false
export OPSIRRA_DATABASE_ENABLED=false
base=(docker compose --env-file deployment/.env -f deployment/docker-compose.yml -f "$release/ai.yml" -f deployment/docker-compose.database.yml -f deployment/docker-compose.investigation.yml -f deployment/docker-compose.collectors.yml)
phase=("${base[@]}" -f deployment/docker-compose.reasoning.yml)
"${phase[@]}" config --quiet
lab_sql() { "${base[@]}" exec -T db psql -X -v ON_ERROR_STOP=1 -U opsirra -d opsirra "$@"; }
lab_sql <<'SQL'
BEGIN READ ONLY;
SELECT version,success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;
SELECT i.id,i.opened_at,i.status,s.name,r.kind FROM incident i
JOIN monitored_service s ON s.id=i.service_id JOIN monitoring_rule r ON r.id=i.rule_id
WHERE s.environment='lab' AND s.verification='VERIFIED' ORDER BY i.opened_at DESC LIMIT 10;
SELECT b.service_id,t.provider,b.enabled AS bound,t.enabled AS active FROM service_database_binding b
JOIN database_target t ON t.id=b.database_target_id WHERE t.environment='lab';
COMMIT;
SQL
read -r -p 'Approved lab incident UUID: ' OPSIRRA_REASONING_PROBE_INCIDENT_ID
[[ "$OPSIRRA_REASONING_PROBE_INCIDENT_ID" =~ ^[a-fA-F0-9-]{36}$ ]]
export OPSIRRA_REASONING_PROBE_INCIDENT_ID
```

The previous temporary database bindings are disabled. For a database-inclusive exercise, use only pre-approved, enabled lab bindings with valid TLS, running diagnostic targets and the existing secured profiles. Set `export OPSIRRA_DATABASE_ENABLED=true` only when those prerequisites hold. Otherwise leave it false and record the coverage gap. A dynamic run cannot guarantee selection of every collector. Choose other suitable approved incidents to demonstrate different decisions. Do not force a collection sequence.

### Exercise after approval

Run the readiness check again immediately before enabling the probe. Stop on failure.

```bash
python3 -IB "$release/readiness.py"
export OPSIRRA_REASONING_PROBE_REQUEST_ID="$(cat /proc/sys/kernel/random/uuid)"
export OPSIRRA_REASONING_PROBE_WINDOW_END="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
export OPSIRRA_REASONING_PROBE=true
"${phase[@]}" up -d --no-build --pull never --no-deps --force-recreate core
curl -fsS --retry 30 --retry-delay 2 --retry-connrefused http://127.0.0.1:8080/actuator/health
for attempt in {1..75}; do
  if "${phase[@]}" logs --no-color core | grep -F "REASONING_PROBE id=$OPSIRRA_REASONING_PROBE_REQUEST_ID"; then break; fi
  sleep 2
done
```

### Verify and disable

Check the actual model and proxy locally, then inspect only typed stored outputs. Require V7 success, one completed run, released lease, no more than eight checkpoints, collector evidence with real provenance, all four phases and a final ACCEPT without issues. Cross-check every citation against the listed evidence for the same run. Confirm that proposed causes and risks are plausible and no conclusion claims successful remediation. A missing probe log, unsupported claim, partial result or invalid output does not validate Phase E. Record the terminal failure and last successful phase. Review model quality separately from transport and persistence.

```bash
ollama ps
systemctl is-active opsirra-ai-proxy.socket
lab_sql -v run="$OPSIRRA_REASONING_PROBE_REQUEST_ID" <<'SQL'
BEGIN READ ONLY;
SELECT version,success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;
SELECT id,incident_id,service_id,environment,status,failure,lease_until,completed_at
FROM investigation WHERE request_id=:'run';
SELECT ordinal,decision::jsonb FROM investigation_reasoning WHERE investigation_id=:'run' ORDER BY ordinal;
SELECT x.id,x.status,x.failure,e.id AS evidence_id,e.source_id,e.operation,e.metric,e.amount,e.unit,e.state,e.observed_at
FROM investigation_execution x LEFT JOIN investigation_evidence e ON x.id=e.execution_id
WHERE x.investigation_id=:'run' ORDER BY x.recorded_at,e.ordinal;
COMMIT;
SQL
export OPSIRRA_REASONING_PROBE=false OPSIRRA_DATABASE_ENABLED=false
unset OPSIRRA_REASONING_PROBE_REQUEST_ID OPSIRRA_REASONING_PROBE_WINDOW_END OPSIRRA_REASONING_PROBE_INCIDENT_ID
"${phase[@]}" up -d --no-build --pull never --no-deps --force-recreate core
curl -fsS --retry 30 --retry-delay 2 --retry-connrefused http://127.0.0.1:8080/actuator/health
```

Disable the probe even after a failed exercise. Use the paired rollback procedure above if needed.
