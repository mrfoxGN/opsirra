# Database diagnostics through 03-B.4

The database module runs deterministic diagnostics on demand. Core still requires its own persistence database. It starts without any external target, diagnostic identity or network connection. No scheduler, HTTP administration endpoint, model or agent calls this module.

## Operator boundary

The global switch is `opsirra.database.enabled=false`. A trusted operator supplies typed configuration at startup. The following example is illustrative and grants no access by itself.

```properties
opsirra.database.postgresql.profiles.inventory.environment=prod
opsirra.database.postgresql.profiles.inventory.address=10.20.1.7
opsirra.database.postgresql.profiles.inventory.port=5432
opsirra.database.postgresql.profiles.inventory.database=inventory
opsirra.database.postgresql.profiles.inventory.user=opsirra_diag_inventory
opsirra.database.postgresql.profiles.inventory.credential-ref=INVENTORY_PASSWORD
opsirra.database.postgresql.profiles.inventory.ca-ref=INVENTORY_CA
```

* Pin a single private IPv4 address with a matching IP subject alternative name. Only lab permits 127.0.0.1. Use an independent CA trust file and verify-full. No caller can supply a URL, SQL, driver settings or a path.
* Mount operator-owned regular files under /run/secrets/opsirra-db, read-only to Core, mode 0400 or 0440 with restricted group access. Keep the directory and its parents outside application write control. No symlinks. Use uppercase references. Passwords are UTF-8, at most 1024 bytes including an optional trailing line break. Rotate by atomic replacement. Each request reads the files again.
* Require network egress isolation and server-side access controls. Core checks configured persistence and migration database names and resolved endpoint pairs before connecting. It cannot detect all NAT aliases, port forwarding or an operator editing a trusted profile. Review profile changes separately and assign distinct profiles to distinct physical targets.
* Use a dedicated opsirra_diag identity with CONNECT and minimum system view access. Deny application data access, object ownership, CREATE, TEMP and privileged role memberships. Review inherited and PUBLIC grants. pg_read_all_stats broadens visibility, including potential SQL visibility outside Core. Grant it only after review. The adapter checks identity, version, selected dangerous privileges and read-only mode. This cannot prove absence of all object grants.
* V5 stores aliases and service bindings, with matching environment foreign keys. The runtime role can register disabled targets, change activation and manage relationships. It cannot edit destination references, delete rows or insert enabled targets. The separate operator configuration owns destinations and secrets.
* Trusted in-process code uses DatabaseCatalog.register, enabled and bind. Enabling requires both the global switch and target activation. Service requests additionally require an enabled binding. Operator testConnection checks the target directly. Disable the binding or target to prevent subsequent requests. Restart with the global switch off to suspend all diagnostics. Leave V5 and its data intact.

## Execution and extension

DatabaseDiagnostics exposes providers, assess and diagnose. Assessment is a live operation. Request IDs, target revision, collection time, provider operation, capability, scope and optional source and reset times accompany results. Service association never converts a database counter into service-specific evidence. The target revision tracks catalog changes only.

Implement an internal DiagnosticsPort bean with a unique ProviderId, explicit capabilities, profile validation and bounded collection. The registry rejects duplicates. The adapter owns its protocol, authentication and failure mapping. The synthetic key-value fixture demonstrates extension without JDBC or router edits. The registry reports declared capabilities. Live execution distinguishes unconfigured instrumentation, permission failures, unsupported operations and unavailable providers.

Admission is per Core process. Four workers can run, one per target, without a request queue. The metadata lookup finishes before the external call. Each PostgreSQL request owns one on-demand socket and connection, without retries or pooling. A monotonic timer covers login including TLS (3 seconds), each query (2 seconds), and the request including cleanup (10 seconds by default, at most 30 seconds). Cancellation interrupts the worker and closes the physical socket. Uninterruptible cleanup may outlast the caller deadline and retains capacity until the worker exits. Limits are 8 capabilities, 25 facts per capability, 100 total and 65536 bytes using Core's JSON serializer. Oversize results fail closed.

## PostgreSQL 17 capabilities

| Capability | Interpretation |
| --- | --- |
| Connectivity and availability | Authenticated, verified read-only session and successful identity query |
| Active connections | Database client count and active subset, excluding the observer |
| Saturation | Instance client count divided by max_connections, with reserved slots reported separately |
| Lock contention | Instance waiting requests, without attribution |
| Long transactions | Database transactions at least 30 seconds old and oldest age when present |
| Deadlocks and engine metrics | Database cumulative deadlocks, commits and rollbacks |
| Resource utilization | Database cumulative block reads, hits and temporary bytes |
| Storage and indexes | Database bytes, user index count and available scan totals |
| Slow operations | Optional public.pg_stat_statements groups averaging at least 1 second, calls and maximum group mean |
| Replication | Partial instance role and sender counts. No inference about expected replicas or lag |
| Memory | Unsupported |

Counters have no incident window. Index population and statement group membership can change. No query text, business rows or arbitrary commands are returned. Missing statistics visibility fails conservatively. TLS hostname failures can surface as generic connection failures from pgJDBC.

## Verification

Use Java 21, the existing cached PostgreSQL 17 Alpine and Ryuk images, Docker and OpenSSL. Run from the repository root with the existing offline Maven cache and proxy dependencies.

```sh
(cd backend && ./mvnw -o clean verify)
PYTHONPATH=/opt/opsirra-ai python3 -B -m unittest discover -s deployment/ai -v
```

The isolated PostgreSQL fixture creates temporary certificates, dedicated diagnostic identities and restricted data. Only fixture setup uses its bootstrap role. The lifecycle regression saturates four synthetic external calls while two internal pool connections support incident processing. The live Ollama probe and deployed lab are outside these tests. No production migration or deployment is required for verification.

## Local checkpoint on 2026-12-20

Baseline 6153125. Offline clean verify passed 67 backend tests with no skips or failures in 30.893 seconds. Eight proxy tests passed. Backend totals include 9 isolated PostgreSQL integration tests, 3 profile and secret tests, 3 hub tests, Modulith verification, explicit V3 to V4 and V4 to V5 upgrades, and application regressions.

The TLS fixture returned reachable, zero other client sessions, 100 maximum connections, three superuser reservations, zero waiting lock requests, zero long transactions and cumulative counts of 10 commits, zero rollbacks and zero deadlocks. Storage, index and resource reads succeeded. Replication returned partial visibility. Missing pg_stat_statements returned NOT_CONFIGURED. With the extension enabled in the fixture, a controlled slow operation produced a positive group count without statement text.

Inventory comparison matched eight running container IDs, seven OPSIRRA volume names and fifteen network IDs. Across 3525 samples, internal free space reached a minimum of 17.49 GiB. The observed peak and closing changes from the initial host measurement were approximately 71 MiB and 14 MiB consumed respectively. Host-wide deltas include unrelated activity. No image pull or deployment was needed.

A future MySQL adapter should use a dedicated typed profile, identity and approved operations. Candidate for separate approval is the official Linux amd64 mysql:8.4 image pinned to sha256:539c92df902f18a8128404ed8f13ed30a5fb12ae6b0849187aafaa0e278cf7c0. Reserve up to 5 GiB temporary headroom and budget 1.3 to 3 GiB retained including data and build overhead. Recheck the tag, digest and free space before any approved pull.
