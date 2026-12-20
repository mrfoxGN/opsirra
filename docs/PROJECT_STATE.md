# OPSIRRA Project State

Completed:
- Phase 01: Observability integration.
- Phase 02: Monitoring and incident lifecycle.
- Phase 03-A: Spring AI foundation.
- Phase 03-A.1: Secure Docker-to-Ollama connectivity.
- Phase 03-B.1-B.4: Universal database hub and PostgreSQL.
- Phase 03-B.5: MySQL 8.4 diagnostics adapter (validated locally).

Checkpoint: 59337f1
Previous baseline: 75 passed.
03-B.5 targeted verification: 7 MySQL integration tests and 1 architecture test passed, zero skipped.
Architecture: Java 21, Spring Boot, Spring Modulith.

MySQL 8.4 operator configuration:
- Use opsirra.database.mysql.profiles.<id> with environment, address, port, user, credential-ref, trust-store-ref and trust-password-ref.
- Use a dedicated opsirra_diag account requiring TLS, a PKCS12 trust store and separate password files under /run/secrets/opsirra-db. Connector/J verifies the server IP.
- Only USAGE and table-specific SELECT on performance_schema.global_status and performance_schema.events_errors_summary_global_by_error are accepted. No application schema access.
- All metrics are instance-wide. Connection counts include the observer. Deadlocks count error 1213 occurrences. Slow_queries is cumulative.
- Reproduce with cd backend && ./mvnw -o -Dtest=MySqlIntegrationTest,ArchitectureTest test using cached mysql:8.4.

Pending:
- Phase 03-B.6: Live database integration validation.
- Phase 03-C: Multi-agent orchestration.
- Phase 03-D: Evidence agents.
- Phase 03-E: Reasoning agents.
- Phase 03-F: End-to-end investigation.
- Phase 03-G: Stabilization.
- Phase 04: GitHub integration.

Database architecture:
docs/PHASE_03_B_DATABASE_HUB.md

Database module and V5 migration not deployed yet.
