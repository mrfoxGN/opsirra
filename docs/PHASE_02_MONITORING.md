# Phase 02 monitoring and incidents

Run one Core on a separate server with outbound access to approved Prometheus and Loki endpoints. The company keeps its collectors. Registration uses both providers. Periodic detection needs Prometheus only and runs independently of browsers and future AI investigation. The [Phase 01 registration walkthrough](../README.md#manual-walkthrough) and [selector and role runbook](PHASE_01_STABILIZATION.md) still apply. Earlier audit decisions describe their original test environments.

```text
UTC scheduler → Monitoring → Registry (mapping)
                         → Integration Hub → Prometheus
                         → Incident → after-commit events
                rule state + incident + history → Core PostgreSQL
```

## Rules

Opt in explicitly. Each service has at most one rule of each type, including disabled rules. VERIFIED is the persisted registration verdict. Missing or unverified mappings pause evaluation. Phase 01 has no mapping edit, deletion or re-verification API. Provider failures produce UNKNOWN even for verified mappings.

| Type | Opening | Recovery | Defaults |
|---|---|---|---|
| SERVICE_AVAILABILITY | All selected targets report up=0 | All report up=1 | CRITICAL, 30 s lookback |
| HTTP_5XX_RATE | Fraction ≥ 0.20 | Fraction ≤ 0.05 | HIGH, 120 s, ≥10 requests |

Both require two consecutive qualifying evaluations in each direction. Set violations and recoveries from 2 to 20, windowSeconds from 30 to 600, severity HIGH or CRITICAL. HTTP minimumRequests accepts 1–1000000. Fractions satisfy 0 ≤ recoveryThreshold < openingThreshold ≤ 1. Availability ignores the default HTTP fields and rejects custom HTTP parameters. The values are demonstration choices. Tune them to the service.

The latest raw up sample determines each target's status. Partial loss is NEUTRAL. HTTP uses http_server_requests_seconds_count across all routes, including instrumented management traffic. The numerator includes status 500–599 and the denominator includes 100–599. Require exact service and environment selectors, job, instance and matching active target membership. Assume complete exporters, unique scrapes and a 5–15 s scrape period. Samples older than 16 s are stale. Each HTTP series needs at least three ordered samples spanning half the window, gaps including edges ≤16 s and matching timestamps within a target. Limits are 256 series, 610 points each, 20000 total and 4 MiB per response. See [ADR 007](decisions/ADR-007.md).

NEUTRAL (partial loss or hysteresis), UNKNOWN (including low traffic, sparse data or provider failure) and PAUSED break both streaks. None resolves an incident. Only usable observations update open evidence. Sustained recovery closes the episode permanently. Recurrence gets a new ID. Services remain independent. Disabling pauses immediately. PUT replaces the entire configuration, keeps type and identity, and resets streaks on changes. Existing incidents retain opening severity and history. Re-enable to resume automatic recovery.

Set OPSIRRA_PERIOD in seconds (default 30, range 5–300). Every second after the previous batch, one synchronized worker takes up to 32 oldest due rules, sequentially. A slow provider can delay later work. Use a period longer than the scrape interval to avoid sampling the same scrape twice. No catch-up. A gap exceeding twice the period resets streaks. Late results expire. No distributed scheduling or public trigger. See [ADR 008](decisions/ADR-008.md).

## API

Use the README to register sources and services first. For an existing verified mapping run the following in Bash. POST once per type. Use the list to recover existing IDs. All new successful calls return HTTP 200.

```bash
api=http://127.0.0.1:8080/api/v1
sid=$(curl -fsS "$api/services" | jq -er '.[]|select(.name=="order-service" and .environment=="lab" and .verification=="VERIFIED")|.id')
rules="$api/services/$sid/monitoring/rules"
curl -fsS "$rules"
rid=$(curl -fsS -H 'Content-Type: application/json' -d '{"type":"HTTP_5XX_RATE","enabled":true}' "$rules" | jq -er .id)
curl -fsS -H 'Content-Type: application/json' -d '{"type":"SERVICE_AVAILABILITY","enabled":true}' "$rules"
curl -fsS "$api/monitoring/rules/$rid"
curl -fsS "$api/monitoring/rules/$rid/state"
curl -fsS "$api/incidents?status=OPEN&severity=HIGH&serviceId=$sid&limit=25&offset=0"
# After an incident occurs
iid=$(curl -fsS "$api/incidents?serviceId=$sid" | jq -er '.[0].id')
curl -fsS "$api/incidents/$iid"
curl -fsS "$api/incidents/$iid/history"
# Optional disable
curl -fsS -X PUT -H 'Content-Type: application/json' -d '{"type":"HTTP_5XX_RATE","enabled":false}' "$api/monitoring/rules/$rid"
```

Example creation response with illustrative IDs

```json
{"id":"9aca6d31-5def-4d33-ad2a-cdaa05748a93","serviceId":"db632bc0-c695-4474-8040-c4769a91bb13","config":{"type":"HTTP_5XX_RATE","enabled":true,"severity":"HIGH","windowSeconds":120,"openingThreshold":0.2,"recoveryThreshold":0.05,"minimumRequests":10,"violations":2,"recoveries":2},"revision":1,"state":{"evaluatedAt":null,"reading":{"outcome":"PAUSED","reason":"PENDING","evidence":null},"failing":0,"healthy":0}}
```

Example incident detail

```json
{
  "id":"5ad3821d-8db5-41aa-8ef3-6342a93b68de",
  "scope":{"ruleId":"9aca6d31-5def-4d33-ad2a-cdaa05748a93","serviceId":"db632bc0-c695-4474-8040-c4769a91bb13","serviceName":"order-service","environment":"lab","ruleType":"HTTP_5XX_RATE","severity":"HIGH"},
  "status":"OPEN","openedAt":"2026-12-18T10:00:00Z","lastObservedAt":"2026-12-18T10:00:00Z","resolvedAt":null,"observations":1,
  "evidence":{"providerId":"36904616-e417-4988-9ed7-1ccde1fc8845","start":"2026-12-18T09:58:00Z","end":"2026-12-18T10:00:00Z","windowSeconds":120,"requestCount":50,"errorCount":21,"errorRate":0.42,"openingThreshold":0.2,"recoveryThreshold":0.05,"targets":1,"available":0}
}
```

Available applies only to up. HTTP counts and thresholds apply only to HTTP. History returns an ordered array of previous, status, at, reason and evidence. Listing sorts by openedAt descending then UUID ascending, with optional filters, limit 1–100 and offset 0–100000. Errors use {"code":"INVALID_QUERY"} for 400, NOT_FOUND for 404 and REGISTRATION_CONFLICT for 409. Keep the unauthenticated development API on loopback. No tenant isolation, correlation, custom rules, resource or latency rules.

## Core 0.2.0 validation

The developer confirmed that all 38 Java tests passed on the host with zero failures, errors or skips. Phase 01 regression checks and the Phase 02 monitoring smoke run with interruptions passed. The run verified incident detection, deduplication, resolution, recurrence, persistence across Core restart and recovery after a Prometheus outage.

## Upgrade and acceptance

Back up Core PostgreSQL. Retain the existing .env files, networks and volumes. Check the Phase 01 role runbook if upgrading an older installation. Startup Flyway runs V4__monitoring.sql as opsirra_migrate after V3. It grants opsirra_app SELECT, INSERT and UPDATE on monitoring_rule and incident, and SELECT and INSERT on incident_history. Custom installations must grant equivalent rights. State and incident snapshots are overwritten, only opening and resolution records accumulate. No raw telemetry is retained.

From the repository root on the demo host only

```bash
(cd backend && ./mvnw clean verify)
docker compose --env-file lab/.env -f lab/docker-compose.yml config -q
docker compose --env-file deployment/.env -f deployment/docker-compose.yml config -q
docker compose --env-file lab/.env -f lab/docker-compose.yml up -d --build
docker compose --env-file deployment/.env -f deployment/docker-compose.yml up -d --build
python3 lab/smoke.py
python3 lab/monitoring-smoke.py --interrupt
```

Require zero skips including fresh PostgreSQL, V3 upgrade and concurrency tests. The script checks running projects and calls Phase 01 smoke at both ends. It leaves two enabled 30 s demo rules on lab order-service, reuses matching rules and refuses conflicting settings. Use a dedicated demo mapping. Allow about 1–2 minutes per stage at default cadence, 210 s per monitoring poll plus request timeouts. Expect healthy and transient traffic without a new incident, one updated HTTP incident, recovery and a distinct recurrence. With --interrupt expect persistence across Core restart, UNKNOWN while Prometheus is stopped and an availability incident followed by recovery when order-service returns. Without that option only traffic tests run. Stop/start operations preserve containers and volumes. If externally killed, check both projects with compose ps and start any interrupted services before rerunning. Existing resolved history is preserved.
