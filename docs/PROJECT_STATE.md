# OPSIRRA Project State

## Completed

- Phase 01: Observability integration.
- Phase 02: Monitoring and incident lifecycle.
- Phase 03-A: Spring AI foundation.
- Phase 03-A.1: Secure Docker-to-Ollama connectivity.
- Phase 03-B.1-B.4: Universal database hub and PostgreSQL.
- Phase 03-B.5: MySQL 8.4 diagnostics adapter.
- Phase 03-B.6: Live database integration and outage isolation validation.

## Architecture

- Java 21, Spring Boot, Spring Modulith.
- Modular monolith with selective hexagonal architecture.
- PostgreSQL and Flyway for internal persistence.
- Self-hosted deployment (Mode B).
- Prometheus and Loki for observability.
- Spring AI with native Ollama over a secured Unix socket.
- Extensible database diagnostics with provider-specific adapters.

## Validation baseline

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

- Core image: opsirra-core:database-b6.
- Database schema: V5.
- AI enabled: true.
- AI probe: false.
- Database diagnostics enabled: false.
- Database probe: false.
- Original eight containers running.
- Diagnostic fixtures stopped.
- Core health: UP.
- Internal disk available: approximately 17 GB.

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
- Observability functionality during database-specific
  outages not independently exercised.
- Live service-to-database binding not yet exercised.
- Loki smoke test may require fresh application traffic.
- Diagnostic fixture certificates require renewal.
- Automated tests must run without exported deployment
  probe environment variables.
- No autonomous agents implemented yet.

## Development workflow

- Read AGENTS.md before implementation.
- Use targeted tests during development.
- Full regression at phase completion.
- Avoid repeated repository-wide audits.
- No automatic commits or pushes.
- No CI/CD at this stage.
- No unnecessary dependencies or infrastructure changes.

## Next phases

- Phase 03-C: Multi-agent orchestration.
- Phase 03-D: Evidence agents.
- Phase 03-E: Reasoning agents.
- Phase 03-F: End-to-end investigation.
- Phase 03-G: Stabilization.
- Phase 04: GitHub and source code intelligence.

## Architecture reference

docs/PHASE_03_B_DATABASE_HUB.md
