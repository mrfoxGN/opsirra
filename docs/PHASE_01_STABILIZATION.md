# Opsirra Phase 01 stabilization

**Decision — NOT READY FOR PHASE 02.** The standard backend test command succeeds, including Modulith verification. Docker-backed migrations, privilege assertions, executable packaging and live telemetry still need acceptance on a connected host.

## Changes and contracts

- The registry controller delegates to a package-private service and JDBC repository. All external checks precede one insert. Registry depends on the integration module's public Observability contract. The Hub retains separate provider ports.
- Existing registration bodies still work. V2 backfills selectors using the original name and environment and records UNVERIFIED on old rows. A provider ID plus identical ordered selector cannot be reused for another service. V1 is unchanged.
- VERIFIED requires matching active target labels, a recent instant up sample, matching Loki series metadata and a log entry from the last hour. The value of up need not be 1. This checks identity, not health. Missing evidence or a temporary transport outage records UNVERIFIED. Explicit contradictory environments for the selected provider service are rejected. Invalid responses, bad credentials and policy failures do not certify a mapping. Provider aliases are operator assertions. Provider evidence cannot prove two differently named services have the same business owner.
- Status is a registration snapshot. There is no revalidation job. Reads remain available for quiet and legacy mappings and independently validate every response. Normalized rows retain the existing fields plus serviceId, sourceId and selection. The provider metric name and both selected labels must match. Ranges use Prometheus millisecond precision and Loki's exclusive end. Instant evaluations older than five minutes report missing telemetry. More than 30 seconds into the future is invalid. This does not establish freshness of the underlying scrape.
- The service-only Loki series lookup reads metadata. Actual log queries always include both labels. Treat returned messages as untrusted text. The demo still limits logs to 100 entries and intervals to one hour.
- Successful empty telemetry stays HTTP 200 with an empty array and X-Telemetry-Status set to MISSING_TELEMETRY. Failed probes retain HTTP 200 and connectionStatus FAILED with a sanitized error. Query errors carry a code. INVALID_QUERY is 400, MISSING_TELEMETRY for stale results is 404, PROVIDER_UNAVAILABLE is 503 and REQUEST_TIMEOUT is 504. AUTHENTICATION_FAILURE, CONNECTION_FAILURE, INVALID_EXTERNAL_RESPONSE and revoked DESTINATION_DENIED are 502. The caller never receives provider error bodies or token references.
- Exact destination approval applies on registration and each call. Redirects remain disabled. Use read-only HTTPS credentials and dedicated trusted networks. Only host loopback ports 8080 and 8081 are published. Network peers can still contact listeners. Keep the unauthenticated demo private. Do not point it at sensitive systems.
- Core runtime uses opsirra_app for DML. Flyway uses opsirra_migrate for schema work. Core still has the restricted migration credential at startup. Payment uses shop_app with sequence usage only. The Java containers no longer use bootstrap superuser credentials. The protected environment files must remain outside Git.

Example POST /api/v1/services body with illustrative IDs. Omit either selector to use the logical name and environment for that provider. Label keys default to service and environment.

```json
{
  "name": "checkout",
  "environment": "production",
  "metricsId": "02345836-b582-4c93-ab53-ac2c3400b112",
  "logsId": "ad0ed5e2-c2bc-40ec-9de3-dc44d8cf300f",
  "metricsSelector": {"serviceLabel":"app","service":"checkout-api","environmentLabel":"env","environment":"prod"},
  "logsSelector": {"serviceLabel":"component","service":"orders","environmentLabel":"stage","environment":"live"}
}
```

## Local results

- Java 21 and Maven Wrapper 3.9.14. Standard clean test compiled 20 main and 10 test files. 27 tests discovered, 25 passed, zero failures/errors and two skipped by the existing Docker condition. Surefire now initializes Mockito as a JVM agent. No annotation processing or tests were disabled.
- Both lab applications compiled. Neither has separate Java tests. All three clean verify runs reached the packaging stage but the local Maven repository is read-only and Boot 3.5.16 buildpack-platform could not be loaded. Maven Central DNS lookup also failed.
- Both Compose configurations parsed with placeholder secrets. Python smoke syntax checked. Docker denied access to /var/run/docker.sock. No live PostgreSQL, discovery, collection, smoke or startup pass is claimed. No databases or volumes were changed.

## Acceptance commands for a normal terminal

Run from the Git root in Bash. Use Docker access, JDK 21, Python 3.11+, jq, curl, OpenSSL and working access to Maven Central and container registries. Use a dedicated host or free loopback ports. The following creates separate Compose projects and volumes, leaving the regular demo untouched. Use the same shell throughout.

```bash
set -euo pipefail
docker info >/dev/null
(cd backend && ./mvnw clean test)
grep -q 'skipped="0"' backend/target/surefire-reports/TEST-com.opsirra.registry.PersistenceTest.xml
for project in backend lab/order-service lab/payment-service; do
  ./backend/mvnw -f "$project" clean verify
done

umask 077
checkdir=$(mktemp -d)
echo "Keep this directory for repeat runs: $checkdir"
sed -e "s/^CORE_PASSWORD=.*/CORE_PASSWORD=$(openssl rand -hex 32)/" \
    -e "s/^CORE_APP_PASSWORD=.*/CORE_APP_PASSWORD=$(openssl rand -hex 32)/" \
    -e "s/^CORE_MIGRATION_PASSWORD=.*/CORE_MIGRATION_PASSWORD=$(openssl rand -hex 32)/" \
    deployment/.env.example > "$checkdir/core.env"
printf 'LAB_PASSWORD=%s\nLAB_APP_PASSWORD=%s\n' "$(openssl rand -hex 32)" "$(openssl rand -hex 32)" > "$checkdir/lab.env"
export INTEGRATION_NETWORK="opsirra-check-$(openssl rand -hex 5)"
echo "$INTEGRATION_NETWORK" > "$checkdir/network"
docker network create "$INTEGRATION_NETWORK"
check_core() { docker compose --env-file "$checkdir/core.env" -p "$INTEGRATION_NETWORK-core" -f deployment/docker-compose.yml "$@"; }
check_lab() { docker compose --env-file "$checkdir/lab.env" -p "$INTEGRATION_NETWORK-lab" -f lab/docker-compose.yml "$@"; }
check_core config -q
check_lab config -q
check_core up -d --build
curl -fsS --retry 40 --retry-all-errors --retry-delay 2 http://127.0.0.1:8080/actuator/health | jq -e '.status=="UP"'
check_core exec -T db psql -U opsirra -d opsirra -c 'select version,success from flyway_schema_history order by installed_rank'
check_core exec -T db psql -U opsirra -d opsirra -c "select rolname,rolsuper from pg_roles where rolname in ('opsirra_app','opsirra_migrate')"
check_lab up -d --build
python3 lab/smoke.py
check_lab exec -T database psql -U shop -d shop -c "select rolsuper,has_sequence_privilege('shop_app','receipt','usage') from pg_roles where rolname='shop_app'"
docker network inspect "$INTEGRATION_NETWORK" --format '{{range .Containers}}{{println .Name}}{{end}}'
check_core restart core
curl -fsS --retry 40 --retry-all-errors --retry-delay 2 http://127.0.0.1:8080/api/v1/services | jq -e 'length == 2 and all(.[]; .verification == "VERIFIED")'
python3 lab/smoke.py
```

Check V1–V3 succeeded, both Core roles have rolsuper false, payment reports false/true, and only Core, Prometheus and Loki share the external bridge. The final service check requires a fresh demo with both labels and telemetry available during registration. If it fails, inspect the mapping states and collector logs. A retry reuses mappings and cannot change the stored verification snapshot. A smoke pass alone does not establish VERIFIED. On startup failure use check_core logs or check_lab logs locally, taking care to redact output before sharing.

Optional shutdown retains volumes. Keep the password files and network name to reuse the same data.

```bash
check_core down
check_lab down
docker network rm "$INTEGRATION_NETWORK"
unset INTEGRATION_NETWORK
```

## Existing regular demo volumes only

Use a separate shell from the isolated check. Back up the dedicated databases first. Keep original admin passwords and volume names. Review roles.sql before applying. It transfers only existing Core migration and Phase 01 tables to the migration role and provisions the named logins. Run during a maintenance window. New empty volumes execute these files automatically. The following assumes existing working deployment/.env and lab/.env with the original required passwords and demo network.

```bash
set -euo pipefail
umask 077
test -f deployment/.env && test -f lab/.env || exit 1
ensure_role_password() {
  if ! grep -q "^$2=" "$1"; then
    printf '\n%s=%s\n' "$2" "$(openssl rand -hex 32)" >> "$1"
  fi
}
ensure_role_password deployment/.env CORE_APP_PASSWORD
ensure_role_password deployment/.env CORE_MIGRATION_PASSWORD
ensure_role_password lab/.env LAB_APP_PASSWORD
demo_core() { docker compose -f deployment/docker-compose.yml "$@"; }
demo_lab() { docker compose -f lab/docker-compose.yml "$@"; }
demo_core config -q
demo_lab config -q
demo_core stop core
demo_lab stop order-service payment-service
demo_core up -d --wait db
demo_lab up -d --wait database
demo_core exec -T db psql -U opsirra -d opsirra -f /docker-entrypoint-initdb.d/roles.sql
demo_lab exec -T database psql -U shop -d shop -f /docker-entrypoint-initdb.d/roles.sql
demo_core up -d --build
demo_lab up -d --build
python3 lab/smoke.py
```

## Changed files

- backend/pom.xml, application.properties, V2__provider_selectors.sql and V3__runtime_privileges.sql.
- Core Java under com.opsirra, integration/Observability, api/DataSources and IntegrationErrors, application/Hub, ports/MetricsPort, LogsPort and UpstreamFailure, infrastructure/ExternalApi, prometheus/Prometheus and loki/Loki, registry/Registry, RegistryService, Mapping and MappingRepository, shared/RequestErrors.
- Backend tests for Prometheus, Loki, persistence, provider contracts, integration errors, source security and registry HTTP behavior.
- Both docker-compose.yml files, deployment/.env.example, both roles.sql files, lab/smoke.py, README.md and this report.
