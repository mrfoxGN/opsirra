# OPSIRRA Project State

## Completed

- Phase 01: Observability integration.
- Phase 02: Monitoring and incident lifecycle.
- Phase 03-A: Spring AI foundation.
- Phase 03-A.1: Secure Docker-to-Ollama connectivity.
- Phase 03-B.1-B.4: Universal database hub and PostgreSQL.
- Phase 03-B.5: MySQL 8.4 diagnostics adapter.
- Phase 03-B.6: Live database integration and outage isolation validation.
- Phase 03-C.1: Immutable multi-agent investigation contracts and module boundaries.
- Phase 03-C.2: Durable investigation lifecycle and bounded execution history.
- Phase 03-C.3: Spring agent registry and deterministic sequential investigation engine.
- Phase 03-C.4: Immutable shared evidence snapshots and deterministic aggregation.
- Phase 03-C.5: Bounded parallel stages and independent failure isolation.
- Phase 03-C.6: Synthetic end-to-end investigation validated on isolated PostgreSQL 17.

- Phase 03-C: Full regression, live V6 deployment and validation completed.

- Phase 03-D: Real evidence collectors implemented and live validated.

## Phase 03-E implementation and offline validation

Date: 2026-12-21

- E.1 reuses the secure Spring AI client, bounded inference and exact proxy schemas.
- E.2 dynamic collection, parallel execution, replan, cancellation, owner fencing
  and PostgreSQL replay passed offline. No automatic incident dispatch.
- E.3 adds ranked evidence-backed hypotheses, counterevidence, gaps and additional collection.
- E.4 adds advisory recommendations and independent review with one bounded revision.
- E.5 integrates the four roles under one investigation with a durable decision journal.
- Defaults remain three collection rounds, eight shared calls and 120 seconds.
- Consolidated offline Maven clean verify passed 194 tests, zero failures, errors or skips.
  Includes Spring Modulith verification and 53 investigation persistence tests.
- All nine Python tests passed with private Unix sockets and a fake upstream.
- Operator-reported deployment has V7, a healthy Core, working Unix inference transport
  and a durable investigation_reasoning journal. The first live attempt ended at
  ORCHESTRATION with INVALID_OUTPUT before any collection. The lease was released.
  The root cause remains unconfirmed.
- E.6 adds context-aware schema profiles, compact prompts, stricter grounding and
  exact proxy checks for all four roles. No migration or deployment change.
- Targeted E.6 offline checks passed 54 distinct Java tests including Modulith and
  Java-to-Python schema compatibility, plus 11 Python proxy tests. No full rerun.
### E.7 local synthetic results (2026-12-21)

One cold and one preloaded pass per model, 12 independent scenarios each. Warm quality by role and weighted mean latency including failures are below. Resident sizes come from Ollama.

| Qwen 2.5 | Plan /6 | Diagnose /2 | Advise /2 | Review /2 | Parsed /12 | Accepted /12 | Quality /12 | Mean ms | Resident |
|---|---|---|---|---|---|---|---|---|---|
| 0.5B | 5 | 1 | 1 | 1 | 10 | 10 | 8 | 501 | 481 MB |
| 3B | 6 | 1 | 0 | 0 | 9 | 8 | 7 | 2105 | 2.5 GB |
| 7B | 6 | 1 | 0 | 1 | 11 | 11 | 8 | 1959 | 4.7 GB |

Cold quality totals were 8, 3 and 1 respectively. The 3B and 7B planning runs lost five and six cases to TIMEOUT or BUSY. Ollama recorded canceled 7B loads at 30 seconds. Warm 3B ran 30% CPU with 7B cached, so its latency is confounded. Both other models ran fully on GPU. Warm 7B parsed count was reconstructed from per-case logs after fixing a summary counter. Synthetic IDs vary between runs.

All three missed acceptance of the supported review. Both 7B recommendations passed Java checks but missed the expected first action. Investigate these cases and the zero-error diagnosis before rollout. Production remains configured for 0.5B. Review the 3B license before commercial adoption.

- Phase E still needs approved deployment and live four-role acceptance. Phase F has not started.
- Manual commands and pass criteria are in docs/PHASE_03_E_REASONING.md.

## Phase 03-D final validation

Date: 2026-12-21

- Java regression: 158/158 passed.
- Metrics, Logs and Database collectors operational.
- Prometheus, Loki, PostgreSQL and MySQL validated.
- Live investigation: 33 persisted evidence items.
- PostgreSQL outage isolation and recovery: PASS.
- Monitoring and incident lifecycle regression: PASS.
- Production evidence policies validated.
- Python proxy tests not repeated.
- Investigation probe disabled.
- Temporary database bindings disabled.
- Implementation commit: a11c23d.

## Phase 03-C final validation

Date: 2026-12-20

- Java backend: 130 tests passed.
- Python AI proxy: 8 tests passed.
- Total: 138 tests passed, zero failures, errors or skips.
- Maven offline clean verify: SUCCESS.
- Spring Modulith architecture verification: PASS.
- Synthetic end-to-end investigation: PASS.
- Live Flyway V5 to V6 migration: PASS.
- Live investigation tables and runtime privileges: PASS.
- Live observability regression: PASS.
- Live monitoring and incident lifecycle: PASS.
- Investigation tables empty before first production use.
- Runtime execution INSERT allowed; evidence UPDATE denied.
- Core health: UP.
- Live interruption scenarios not repeated.
- Production agent registry remains empty.

## Phase 03-C.6 validation

Only `InvestigationPersistenceTest#partialInvestigationEndToEnd` ran (1 passed, both probes unset).
Three parallel collectors returned SUCCESS, PARTIAL and FAILED. The subsequent reasoner
cited both retained observations. A fresh store confirmed provenance, four attempts,
a released lease and final PARTIAL / UNAVAILABLE. No production changes or live migration.

### Controlled V6 check after separate deployment approval

1. Confirm healthy V5, preserve the Core image and verify a fresh database backup.
   Keep both probes off. Allow only the approved Core release to migrate through Flyway.
2. From the repository root run these read-only checks after migration.

```sh
curl -fsS http://127.0.0.1:8080/actuator/health
docker compose --env-file deployment/.env -f deployment/docker-compose.yml exec -T db psql -X -v ON_ERROR_STOP=1 -U opsirra -d opsirra <<'SQL'
BEGIN READ ONLY;
SELECT version, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;
SELECT count(*) FROM investigation;
SELECT count(*) FROM investigation_execution;
SELECT count(*) FROM investigation_evidence;
SELECT has_table_privilege('opsirra_app','investigation_execution','INSERT'),
       has_table_privilege('opsirra_app','investigation_evidence','UPDATE');
COMMIT;
SQL
```

3. Require UP, successful V6, three zero counts before first use and privileges true/false.
   Stop on mismatch and retain logs. Do not seed live incidents or run synthetic agents in Core.

## Phase 03-C.5 targeted validation

- 54 passed, zero errors, failures or skips. The run included 35 PostgreSQL lifecycle and
  execution tests, 9 snapshot tests, 6 contract tests, 3 registry tests and 1 architecture test.
- Existing plans remain sequential. Explicit stages share an immutable snapshot and commit
  outcomes in declared order. Defaults per instance are 2 investigations, 3 active agents
  per investigation and 4 active agents globally.
- Cancellation cannot force an uncooperative in-process worker to exit. It retains capacity
  until its task exits. Shutdown stops admission and waits up to five seconds for draining.
- Synthetic agents and isolated PostgreSQL only. No new migration. V6 is still undeployed.
  Both deployment probe overrides were removed for the targeted run. Full baseline remains 84.

## Phase 03-C.4 targeted validation

- 44 passed, zero failures, errors or skips. The run covered 9 snapshot tests,
  25 persistence and execution tests, 6 contracts, 3 registry tests and 1 architecture test.
- Sequential agents receive prior committed observations. Reconstruction uses V6 history.
  The view allows 100 items, 2 KiB per observation and 64 KiB total, with explicit omissions.
- Targeted run only, with both deployment probe variables unset. V6 remains undeployed.
  The previous full regression baseline remains 84.

## Phase 03-C.3 targeted validation

- 33 tests passed with no skips, errors or failures. These cover 3 registry tests, 23 PostgreSQL persistence and execution tests, 6 contract tests and 1 architecture test.
- The engine renews active leases, isolates individual agent failures and fences duplicate execution. Recovery remains explicit.
- Test agents only. Production discovery remains empty. No automatic dispatch, live migration or deployment. The 84-test baseline was not rerun.

## Phase 03-C.2 targeted validation

- 11 isolated PostgreSQL persistence tests, 6 contract tests and 1 architecture test passed.
- Zero failures, errors or skips. The previous 84-test full baseline remains separate.
- Flyway V6 verified from V5 in a disposable fixture only. Live Core remains on V5.
- Recovery is explicit after lease expiry. No automatic renewal, incident dispatch or replay.
- History appends require reviewed storage codes. See the orchestration reference.

## Phase 03-C.1 targeted validation

Six investigation contract tests and one Spring Modulith architecture test passed.
Zero failures, errors or skips. The full suite was not rerun. The 84-test baseline
below is from Phase 03-B. No agent, registry, executor or deployment was added.

## Architecture

- Java 21, Spring Boot, Spring Modulith.
- Modular monolith with selective hexagonal architecture.
- PostgreSQL and Flyway for internal persistence.
- Self-hosted deployment (Mode B).
- Prometheus and Loki for observability.
- Spring AI with native Ollama over a secured Unix socket.
- Extensible database diagnostics with provider-specific adapters.

## Historical Phase 03-B validation baseline

Date: 2026-12-20

- Java backend: 76 tests passed.
- Python AI proxy: 8 tests passed.
- Total: 84 tests passed, zero failures.
- Maven offline clean verify: SUCCESS.
- Spring Modulith architecture verification: PASS.
- Flyway V5 live migration: PASS.
- PostgreSQL live diagnostics: PASS.
- MySQL live diagnostics: PASS.
- PostgreSQL outage isolation: PASS.
- MySQL outage isolation: PASS.
- PostgreSQL recovery: PASS.
- Observability regression: PASS.
- Monitoring and incident lifecycle: PASS.
- Interruption and restart recovery: PASS.
- Secure live AI inference: PASS.

## Live database evidence

Healthy diagnostics:
- PostgreSQL: SUCCESS, 16 evidence items, 131 ms.
- MySQL: SUCCESS, 13 evidence items, 248 ms.

PostgreSQL outage:
- PostgreSQL: TIMEOUT, DEADLINE, 3034 ms.
- MySQL: SUCCESS, 13 evidence items, 254 ms.
- Core health: UP.

MySQL outage:
- PostgreSQL: SUCCESS, 16 evidence items, 163 ms.
- MySQL: TIMEOUT, DEADLINE, 3014 ms.
- Core health: UP.

## Current deployment

- Core image: opsirra-core:collectors-d.
- Database schema: V7.
- Reasoning probe disabled. Core bind-mounts backend/target/opsirra-core-0.2.0.jar.
  Keep builds isolated and preserve that file.
- Previous image preserved: opsirra-core:before-v6.
- Deployment requires docker-compose.investigation.yml followed by
  docker-compose.collectors.yml and docker-compose.reasoning.yml after the base, AI and database files.
- Collector rollback image: opsirra-core:before-collectors-d.
- Pre-V6 database backup created and archive listing verified.
- Backup restoration has not been tested.
- AI enabled: true.
- AI probe: false.
- Database diagnostics enabled: false.
- Database probe: false.
- Original eight containers running.
- Diagnostic fixtures stopped.
- Core health: UP.
- Internal disk available: approximately 16 GB.

## AI runtime

- Provider: Ollama.
- Model: qwen2.5:0.5b.
- Transport: secured Unix socket.
- Context: 4096 tokens.
- Model runtime memory: 481 MB.
- Model fully GPU-resident.
- Live foundation inference: SUCCESS, 9687 ms.

## Database security

- Dedicated least-privilege diagnostic accounts.
- Verified TLS connections.
- Operator-approved connection profiles.
- File-based credential references.
- Fixed read-only diagnostic operations.
- Bounded execution and connection deadlines.
- No arbitrary SQL execution.
- Internal persistence database excluded from diagnostics.
- Database diagnostics disabled by default.

## MySQL 8.4 operator configuration

- Use opsirra.database.mysql.profiles.<id> with environment,
  address, port, user, credential-ref, trust-store-ref
  and trust-password-ref.
- Dedicated opsirra_diag account requiring TLS.
- PKCS12 trust store and separate password files under
  /run/secrets/opsirra-db.
- Connector/J verifies the server IP.
- Only USAGE and table-specific SELECT on
  performance_schema.global_status and
  performance_schema.events_errors_summary_global_by_error.
- No application schema access.
- Metrics are instance-wide.
- Connection counts include the observer.
- Deadlocks count error 1213 occurrences.
- Slow_queries is cumulative.

## Known limitations

- MySQL post-outage recovery probe output not confirmed.
- Backup restoration and schema rollback not tested.
- Metrics and logs collection validated during PostgreSQL outage.
- Live synthetic service-to-database bindings validated and disabled.
- Loki smoke test may require fresh application traffic.
- Diagnostic fixture certificates require renewal.
- Automated tests must run without exported deployment
  probe environment variables.
- Four-agent results use validated structured proposals. Model quality, meaningful
  live hypotheses and successful end-to-end inference remain unverified.
- Budgets are process-local. Interrupted work retains committed checkpoints and
  requires explicit recovery. There is no automatic resume or remediation.
- Live interruption scenarios were not repeated after V6.
- Deployment commands omitting the collectors override may select
  an older Core image. The historical B.6 deployment script must
  not recreate Core without updated image selection.
- Cancellation of uncooperative in-process agents is cooperative;
  capacity remains occupied until the worker exits.
- Parallel execution limits are process-local.
- Real AI diagnosis quality has not yet been validated.

## Development workflow

- Read AGENTS.md before implementation.
- Use targeted tests during development.
- Full regression at phase completion.
- Avoid repeated repository-wide audits.
- No automatic commits or pushes.
- No CI/CD at this stage.
- No unnecessary dependencies or infrastructure changes.

## Next phases

- Phase 03-E: E.7 comparison complete. Resolve reasoning failures before approved rollout and live four-agent validation.
- Phase 03-F: End-to-end investigation.
- Phase 03-G: Stabilization.
- Phase 04: GitHub and source code intelligence.

## Architecture reference

- docs/PHASE_03_B_DATABASE_HUB.md
- docs/PHASE_03_C_ORCHESTRATION.md
- docs/PHASE_03_D_COLLECTORS.md
- docs/PHASE_03_E_REASONING.md
