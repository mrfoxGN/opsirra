# Opsirra · Phase 03-A.1 (Core 0.2.0)

Opsirra is a self-hosted Java platform for monitoring services through existing Prometheus and Loki integrations. [Phase 02](docs/PHASE_02_MONITORING.md) adds opt-in background monitoring and persistent incident history. See the guide for rule defaults, API examples, upgrades and live acceptance.

[Phase 03-A](docs/PHASE_03_A_AI.md) adds optional typed local inference. AI defaults to off. The synthetic probe requires explicit opt-in. Monitoring and incidents remain deterministic.

**Deployment validation** — The [acceptance audit](docs/audit/PHASE_03_A_1_ACCEPTANCE.md) records deployed GPU inference, outage tests and live monitoring regression. The [operator runbook](docs/PHASE_03_A_1_DOCKER_OLLAMA.md) covers installation, startup, SSD recovery and rollback. The Ubuntu demo retains Unix inference with the startup probe off. Use both Compose files when recreating its Core container.

## Layout and build

- `backend/` contains the Core Maven project, wrapper, Flyway migration, application and tests.
- `deployment/` runs Core and its own PostgreSQL.
- `lab/` runs an independent shop with two Maven projects, a separate PostgreSQL, Prometheus, Loki and Alloy.
- `docs/` covers [networking](docs/architecture/networking.md) and [decisions](docs/decisions/).
- `frontend/` is reserved.

Use JDK 21, Docker Engine with Compose v2 and access to Maven Central and the image registries. The wrapper downloads Maven 3.9.14. Examples use Bash, OpenSSL, GNU date, curl, jq and Python 3.11+. Run from this repository root.

```bash
./backend/mvnw -f backend clean verify
./backend/mvnw -f lab/order-service clean verify
./backend/mvnw -f lab/payment-service clean verify
```

Core tests cover the Hub, response parsing, request encoding, validation, Modulith boundaries and PostgreSQL persistence. The Testcontainers test skips without Docker. The lab builds have no separate unit suites. Exercise them through the live test below.

## Local demonstration

For existing volumes follow the [role upgrade and verification runbook](docs/PHASE_01_STABILIZATION.md) before recreating application containers. PostgreSQL only runs initialization scripts automatically on empty volumes.

For fresh deployments create passwords once. Keep the same passwords while reusing database volumes. Use a fresh named network dedicated to these two projects.

```bash
umask 077
if [ ! -f deployment/.env ]; then
  sed -e "s/^CORE_PASSWORD=.*/CORE_PASSWORD=$(openssl rand -hex 32)/" \
      -e "s/^CORE_APP_PASSWORD=.*/CORE_APP_PASSWORD=$(openssl rand -hex 32)/" \
      -e "s/^CORE_MIGRATION_PASSWORD=.*/CORE_MIGRATION_PASSWORD=$(openssl rand -hex 32)/" \
      deployment/.env.example > deployment/.env
fi
test -f lab/.env || printf 'LAB_PASSWORD=%s\nLAB_APP_PASSWORD=%s\n' "$(openssl rand -hex 32)" "$(openssl rand -hex 32)" > lab/.env
docker network inspect opsirra-demo >/dev/null 2>&1 || docker network create opsirra-demo
docker compose -f lab/docker-compose.yml up -d --build
docker compose -f deployment/docker-compose.yml up -d --build
python3 lab/smoke.py
```

The script retries startup, registers or reuses demo sources, probes both label APIs, waits for two healthy targets, maps both services and exercises the scenarios. It checks route-specific increases in HTTP error counters, historical up samples and failure messages through Core. A nonzero exit means verification failed. Inspect either stack with `docker compose -f lab/docker-compose.yml logs --tail=80` or `docker compose -f deployment/docker-compose.yml logs --tail=80`. Allow time for Alloy file discovery and Prometheus scrapes.

For **Core alone**, run the umask and deployment/.env setup block above, set `INTEGRATION_NETWORK=opsirra-outbound` and clear `DESTINATIONS` in deployment/.env or supply approved external endpoints. Run the following on a fresh installation.

```bash
docker network create opsirra-outbound
docker compose -f deployment/docker-compose.yml up -d --build
curl -fsS http://127.0.0.1:8080/actuator/health
```

## Manual walkthrough

Use these commands on a fresh demo instead of the automated registration. After a smoke run, reuse IDs from GET /data-sources and GET /services under the same API prefix. Duplicate names return 409.

```bash
api=http://127.0.0.1:8080/api/v1
post() { curl -fsS -H 'Content-Type: application/json' -d "$2" "$api/$1"; }
prom=$(post data-sources '{"name":"demo-PROMETHEUS","integrationType":"PROMETHEUS","endpoint":"http://prometheus:9090"}' | jq -er .id)
loki=$(post data-sources '{"name":"demo-LOKI","integrationType":"LOKI","endpoint":"http://loki:3100"}' | jq -er .id)
curl -fsS "$api/data-sources"
for id in "$prom" "$loki"; do
  curl -fsS "$api/data-sources/$id"
  post "data-sources/$id/test-connection" '{}' | jq .connectionStatus
  curl -fsS "$api/data-sources/$id/labels"
done
curl -fsS "$api/data-sources/$prom/targets" | jq .
service=$(post services "$(jq -n --arg m "$prom" --arg l "$loki" '{name:"order-service",environment:"lab",metricsId:$m,logsId:$l}')" | jq -er .id)
curl -fsS "$api/services"
for mode in NORMAL ERROR SLOW; do
  curl -i -X POST "http://127.0.0.1:8081/orders?scenario=$mode"
done
sleep 20
start=$(date -u -d '5 minutes ago' +%FT%TZ)
end=$(date -u +%FT%TZ)
url="$api/services/$service"
curl -fsS "$url/metrics?metric=up" | jq .
curl -fsS "$url/metrics?metric=http_server_requests_seconds_count&start=$start&end=$end" | jq .
curl -fsS "$url/logs?start=$start&end=$end" | jq .
```

Expect 200, 500 and 200 with a 750 ms payment delay. Each scenario applies to one request. A plain POST /orders resumes normal traffic. The payment simulation obtains a PostgreSQL sequence number and moves no money.

The Prometheus labels endpoint returns job names. Candidates may be infrastructure components. Select only known applications. By default both selectors use exact service and environment labels derived from the registration. For different label names or values supply metricsSelector and logsSelector as described in the [stabilization runbook](docs/PHASE_01_STABILIZATION.md). Verification captures evidence at registration. An UNVERIFIED mapping is not proof of telemetry availability. Metric names are identifiers. Omit both times for instant queries or supply an increasing UTC interval up to one hour for 15-second samples. Logs require the interval and return at most 100 entries. Treat messages as untrusted text. A probe reports CONNECTED or FAILED in its JSON body. Other calls use sanitized error codes and HTTP 400, 404, 502, 503 or 504. Empty lists carry X-Telemetry-Status on telemetry routes.

Actuator supplies request counts by status, duration histograms, JVM, CPU and payment pool metrics. In Prometheus, compute the HTTP error fraction with
`sum by(service)(rate(http_server_requests_seconds_count{status=~"5.."}[5m])) / sum by(service)(rate(http_server_requests_seconds_count[5m]))`.
Core accepts metric names only.

## Stop while retaining data

```bash
docker compose -f deployment/docker-compose.yml down
docker compose -f lab/docker-compose.yml down
docker network rm opsirra-demo
```

For standalone Core remove its dedicated outbound network instead. Keep the .env files. Adding -v to down deletes the corresponding volumes.
