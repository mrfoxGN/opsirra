# Phase 03-D — Real Evidence Collectors

Status: VALIDATED
Date: 2026-12-21

## Implementation

- Deterministic Metrics, Logs and Database collectors.
- Prometheus, Loki, PostgreSQL and MySQL integration.
- Parallel execution through the investigation engine.
- Typed evidence with validated provenance.
- Spring-discovered production evidence policies.
- Trusted database operation definitions and revision validation.
- Bounded execution, cancellation and partial failure handling.
- Durable evidence persistence and shared snapshots.

## Live validation

| Scenario | Metrics | Logs | Database | Total |
|---|---:|---:|---:|---:|
| Both databases online | 6 | 5 | 22 | 33 |
| PostgreSQL unavailable | 6 | 5 | 10 | 21 |
| PostgreSQL recovered | 6 | 5 | 22 | 33 |
| Repeated recovery run | 6 | 5 | 22 | 33 |

Initial investigation duration: 561.74 ms.
Database outage execution: 3298 ms.
Database recovery execution: 392 ms.

All three collector executions persisted successfully.
Investigation ownership leases were released.

## Regression

- Java: 158/158 tests passed.
- Spring Modulith architecture verification passed.
- Normal monitoring and incident lifecycle smoke tests passed.
- Existing Python proxy tests were not rerun in this phase.

## Deployment

- Image: opsirra-core:collectors-d
- Override: deployment/docker-compose.collectors.yml
- Database schema: V6, unchanged.
- Temporary diagnostic bindings disabled.
- Diagnostic fixtures stopped.
- Investigation probe disabled.
- AI foundation enabled.
- Core health: UP.

## Known limitations

- Database diagnostics may return PARTIAL when individual
  capabilities are unavailable.
- Exact unavailable capabilities in the live run remain unconfirmed.
- Log classification uses deterministic keyword heuristics.
- Database fixture bindings were synthetic, not actual dependencies.
- Live monitoring interruption testing was not repeated.
- Collectors are deterministic programs, not autonomous AI agents.
- Automatic incident investigation dispatch is not implemented.

## Next phase

Phase 03-E — Intelligent AI Agents.
