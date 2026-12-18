# Opsirra Phase 01 technical audit

18 December 2026 · Local working tree · **NOT READY FOR PHASE 02**

## 1. Executive summary

The project has a coherent modular Core, two independent lab builds and a credible route from a registered service to two external APIs. The Java package boundaries pass Spring Modulith verification. The evidence stops before the most important acceptance test. No successful PostgreSQL migration, packaged startup, cross-network query or ingestion of real telemetry was observed in this audit.

The second concern is correctness even if connectivity succeeds. A registration can associate a valid pair of sources with a service that neither monitors. A successful label probe cannot establish query access. Prometheus results are accepted without checking their service or environment. A scheduled evaluator could therefore mistake missing, stale or unrelated evidence for service health. Close these gaps before basing incidents on the results.

**Evidence convention.** Source references describe observed code. HTTP statuses and deployment flows describe expected behavior unless explicitly tested. Illustrations use invented identifiers and samples. Recommendations are proposals only. No application, configuration, test or database changes were made. The checkout has no commit identifier.

The governing inputs are the parent folder's `OPSIRRA_CONTEXT.txt` (19–45, 70–106, 158–174, 232–236, 326–360), `OPSIRRA_MULTI_AGENT_ARCHITECTURE.txt` (720–746, 810–846) and `OPSIRRA_PHASE_01_PROMPT.txt` (sections 1–20). The current instruction excludes CI/CD, superseding the roadmap mention at context line 452. No GitHub Actions workflow exists.

## 2. Actual implementation status

V = **Fully implemented and validated** within the specific check stated. I = **Implemented but not validated** in a running system. P = **Partially implemented** or only part of a composite acceptance criterion established. M = **Missing**. O = **Outside current scope**. Static inspection can establish repository contents and exclusions. It cannot prove a working deployment.

|Prompt section and requirement|Status|Evidence and boundary|
|---|---|---|
|1, 3 · Independent Core and lab projects, reserved frontend, requested layout|V|Tree below, three POMs and two independently rendered Compose models|
|1 · Modular monolith and selective ports|V|Module test and call graph in sections 3–5 below|
|1 · Events and hierarchical agents|O|ADR-002 defers events until a consumer exists. No Phase 01 event workflow specified|
|2 · Tools, prior files and compatibility|P|Current versions checked in section 15. No history to reconstruct all original setup actions. Docker client present, daemon inaccessible|
|4 · Java 21 Core coordinates, wrapper, JAR model and requested dependencies|V|POM, wrapper execution, 17 compiled main files. Executable packaging separately blocked|
|5 · Capability packages, constructor injection, integration contracts, verification|V|Production imports and ArchitectureTest. Persistence coupling below|
|6 · Core DB, source types, status, service mappings, migrations and Hibernate validation|I|V1 SQL and properties present. PostgreSQL test skipped|
|6, 13 · External credential references and response filtering|I|Source:44 and ExternalApi:41–63. Policy unit-tested, actual bearer exchange and serialized response untested|
|7 · Independent Order → Payment → PostgreSQL, simulated payments only|I|Both compile. Receipt sequence and HTTP path inspected|
|8 · Actuator, counts, duration, error fraction, CPU, memory and pool|I|Both properties files, registries, scrape config and README:81–83. Error fraction is a query, no recording rule|
|8 · Structured files → Alloy → Loki and consistent labels|I|Alloy:1–17 and Prometheus YAML:1–11. No ingestion observed|
|7 · Optional Grafana UI|O|No Grafana container. Visualization optional|
|9 · Separate projects and databases, configurable shared network, local addresses|V|Compose models validated structurally. No shared database network|
|9 · Actual isolation, independent startup, remote connectivity|I|Routing documented, requires external network and live tests|
|10 · Multiple sources and normalized contracts|P|UUID routing and ports present, parser fixtures pass. No two-source same-type routing test|
|11 · Instant query encoding, vector and matrix conversion|V|ExternalApiTest and PrometheusTest cover specific transformations|
|11 · Historical HTTP calls, jobs, targets, connectivity and authentication|I|Prometheus:28–103. No provider evidence|
|11–12 · Timeouts, controlled parameters, failures, response validation|P|URL, redirect, invalid metric and malformed shape tests. Identity, time and resource gaps in section 18|
|12 · Loki labels, service and time filtering, log retrieval|I|Loki:19–27. No live query|
|12 · Stream parsing, opaque text and wrong-service rejection|V|LokiTest:10–18 on one stream|
|13 · Register, list, get and test source|I|DataSources:25–43. Only invalid registration exercised through MVC|
|13 · Local-only publishing and approved destinations|P|Loopback bindings, exact policy and rejection tests. Peers on shared bridges still have access|
|14 · Candidate discovery and explicit registration|I|Active targets returned without automatic enrollment|
|14 · Service identity and selectors|P|Two typed source IDs and one derived label pair. No separate provider-specific identifiers or verified correspondence|
|15 · Normal, error, bounded delay and reset|I|Per-request scenarios in lab only. No runtime profile guard if lab binaries are deployed elsewhere|
|16 · Hub, parsing, failure, REST validation and architecture tests|V|Nine tests passed with startup agent. See test-specific limits in section 16|
|16 · PostgreSQL integration and real smoke test|I|Both present. Neither completed here|
|17 · Installation, examples, remote networking and six decisions|V|README, networking.md, ADR-001 through ADR-006 inspected. Execution remains unverified|
|18 · Excluded capabilities|O|No AI, agents, orchestration, RAG, pgvector, detection, diagnosis, Kafka, Redis, GitHub integration, production DB diagnostics, full auth/workspaces, React, Kubernetes or SaaS|
|20 · Incremental implementation, actual response inspection and final evidence|P|Build and run instructions exist. No reproducible live acceptance record or commit sequence|

### Definition of done cross-check

|Prompt section 19 item|Status|What establishes or prevents acceptance|
|---|---|---|
|1 Repository|V|Git initialized, zero tracked files|
|2 Compile and start|P|Compile passes, startup unverified|
|3 Core PostgreSQL|I|DDL only, container unavailable|
|4 Modulith|V|ArchitectureTest passed|
|5 Lab applications|I|Compile only|
|6 Prometheus collection|I|Scrape model only|
|7 Loki ingestion|I|File pipeline only|
|8 Independent Core operation|I|No lab dependency in Compose, no boot proof|
|9 Both external connections|I|No successful live probes|
|10 Configuration persistence and retrieval|I|No completed database round trip|
|11 Discovery|I|No observed active targets|
|12 Mapped metrics and logs|I|No end-to-end result|
|13 Observable failures|I|No observed counter increase and correlated log|
|14 Integration errors|P|Some failures tested, diagnostic distinctions lost|
|15 Automated tests pass|P|Default run errors, retry has a skip|
|16 Documentation|V|Procedures and examples present|

No mandatory subsystem is wholly absent. Missing evidence includes live results, and missing controls include returned metric identity checks. Neither is counted as a successful validation.

## 3. Repository structure

Snapshot before adding this report. Generated directories, Git metadata, dependency caches and private environment files are excluded. The template contains no passwords.

```text
opsirra/
├── .github/
│   └── workflows/
│       └── .gitkeep
├── .gitignore
├── README.md
├── backend/
│   ├── .mvn/
│   │   └── wrapper/
│   │       └── maven-wrapper.properties
│   ├── Dockerfile
│   ├── mvnw
│   ├── mvnw.cmd
│   ├── pom.xml
│   └── src/
│       ├── main/
│       │   ├── java/
│       │   │   └── com/
│       │   │       └── opsirra/
│       │   │           ├── OpsirraApplication.java
│       │   │           ├── integration/
│       │   │           │   ├── Observability.java
│       │   │           │   ├── api/
│       │   │           │   │   ├── DataSources.java
│       │   │           │   │   └── IntegrationErrors.java
│       │   │           │   ├── application/
│       │   │           │   │   └── Hub.java
│       │   │           │   ├── domain/
│       │   │           │   │   └── Source.java
│       │   │           │   ├── infrastructure/
│       │   │           │   │   ├── ExternalApi.java
│       │   │           │   │   ├── loki/
│       │   │           │   │   │   └── Loki.java
│       │   │           │   │   └── prometheus/
│       │   │           │   │       └── Prometheus.java
│       │   │           │   └── ports/
│       │   │           │       ├── Destinations.java
│       │   │           │       ├── LogsPort.java
│       │   │           │       ├── MetricsPort.java
│       │   │           │       ├── Sources.java
│       │   │           │       └── UpstreamFailure.java
│       │   │           ├── registry/
│       │   │           │   └── Registry.java
│       │   │           └── shared/
│       │   │               ├── Identifier.java
│       │   │               └── RequestErrors.java
│       │   └── resources/
│       │       ├── application.properties
│       │       └── db/
│       │           └── migration/
│       │               └── V1__sources_and_services.sql
│       └── test/
│           └── java/
│               └── com/
│                   └── opsirra/
│                       ├── ArchitectureTest.java
│                       ├── integration/
│                       │   ├── HubTest.java
│                       │   └── infrastructure/
│                       │       ├── ExternalApiTest.java
│                       │       ├── loki/
│                       │       │   └── LokiTest.java
│                       │       └── prometheus/
│                       │           └── PrometheusTest.java
│                       └── registry/
│                           └── PersistenceTest.java
├── deployment/
│   ├── .env.example
│   └── docker-compose.yml
├── docs/
│   ├── architecture/
│   │   └── networking.md
│   └── decisions/
│       ├── ADR-001.md
│       ├── ADR-002.md
│       ├── ADR-003.md
│       ├── ADR-004.md
│       ├── ADR-005.md
│       └── ADR-006.md
├── frontend/
│   └── .gitkeep
└── lab/
    ├── alloy/
    │   └── config.alloy
    ├── docker-compose.yml
    ├── loki/
    │   └── config.yaml
    ├── order-service/
    │   ├── Dockerfile
    │   ├── pom.xml
    │   └── src/
    │       └── main/
    │           ├── java/
    │           │   └── example/
    │           │       └── order/
    │           │           └── OrderApplication.java
    │           └── resources/
    │               └── application.properties
    ├── payment-service/
    │   ├── Dockerfile
    │   ├── pom.xml
    │   └── src/
    │       └── main/
    │           ├── java/
    │           │   └── example/
    │           │       └── payment/
    │           │           └── PaymentApplication.java
    │           └── resources/
    │               ├── application.properties
    │               └── schema.sql
    ├── prometheus/
    │   └── prometheus.yml
    └── smoke.py
```

The root README covers build (5–21), local and standalone startup (23–45), manual operations (47–83) and shutdown (85–92). The Git ignore list excludes targets, environment files except the example, logs and IntelliJ metadata. It misses generated `build/generated-spring-modulith/javadoc.json`. Frontend and workflows contain placeholders only. The latter is optional housekeeping. The three input texts are outside the Git root.

Backend contains the only wrapper, Unix and Windows launchers, Maven model, application sources, runtime resources, migration and six test classes. Lab has two self-contained applications with their own sources, resources and POMs, three collector/storage configuration directories and one cross-project acceptance script. Deployment has only Core's Compose project and a sample environment. Docs contain the network trust model and six short decisions covering modularity, verification, ports, self-hosting, lab independence and external telemetry respectively. The three Dockerfiles are byte-identical. Repeated build settings preserve independent builds but need synchronized maintenance.

## 4. Backend architecture

```mermaid
flowchart LR
  Client --> DS[DataSources]
  Client --> R[Registry]
  subgraph registry
    R --> JDBC[JdbcClient]
  end
  subgraph integration
    DS --> H[Hub]
    O[Observability] -.implemented by.-> H
    H --> S[Sources / JPA]
    H --> D[Destinations]
    H --> MP[MetricsPort]
    H --> LP[LogsPort]
    MP --> P[Prometheus]
    LP --> L[Loki]
    D --> E[ExternalApi]
    P --> E
    L --> E
  end
  R --> O
  R --> I[shared.Identifier]
  O --> I
  DS --> I
  JDBC --> DB[(Core PostgreSQL)]
  S --> DB
  E --> Prom[Prometheus HTTP]
  E --> LokiHTTP[Loki HTTP]
```

Arrows show calls or dependency resolution, including Spring-selected implementations. Global MVC advice is omitted for clarity. The production graph is registry → integration and shared, integration → shared. No reverse dependency or cycle was found. The test checks default Modulith rules, not an explicit allowlist of future module relationships. No runtime service bus, event publisher, scheduled work or agent is present.

A single Core application ships the three capabilities. The HTTP side follows selective hexagonal architecture. Hub depends on interfaces and adapters own provider JSON. Persistence is deliberately less isolated. Sources exposes the entire Spring Data interface, Source carries JPA and Jackson annotations, and Registry writes SQL directly. ADR-003 permits simple JDBC. The class doing that SQL is also the HTTP controller, which becomes a problem when monitoring needs the same operations without MVC. Dedicated abstractions around every record would add little today.

## 5. Java class and method analysis

Paths in this section are relative to `backend/src/main/java/com/opsirra/`. Short names with line numbers elsewhere refer to the same files. No unused production class was found by following interface bindings, controller mappings and advice. Spring creates beans through constructors. Unannotated records use their component constructors and generated accessors.

|Source|Responsibility, dependencies, inputs and outputs|
|---|---|
|OpsirraApplication.java:6–10|`@SpringBootApplication`. Static main passes arguments to SpringApplication.run. Root for component, entity and repository discovery. No explicit startup integration calls.|
|shared/Identifier.java:3–6|Non-instantiable constant holder. VALID restricts names to 1–80 ASCII characters, initial alphanumeric or underscore, then also dots and hyphens. Shared by both request records and Selection.|
|shared/RequestErrors.java:8–20|Package-private `@RestControllerAdvice`. invalid, missing and duplicate globally map IllegalArgumentException, NoSuchElementException and DataIntegrityViolationException to 400, 404 and 409. No body contract.|
|integration/Observability.java:8–28|Module interface. verifyMapping takes two IDs, metrics takes ID, Selection, metric and optional times, logs takes ID, Selection and times. Candidate carries job, instance, service, environment and health. Sample carries labels, Instant and string value. Entry carries Instant and message. Selection validates both strings and renders a pair of quoted matchers.|
|integration/api/DataSources.java:13–43|`@RestController` injects Hub. Registration uses Jakarta constraints. add creates Source, list and get delegate, test invokes a probe, labels loads a Source then asks Hub, targets delegates by ID. Package-private HTTP handlers return entities or normalized lists.|
|integration/api/IntegrationErrors.java:7–12|Global `@RestControllerAdvice` maps UpstreamFailure to bodyless 502 through unavailable(). Also covers requests entering Registry.|
|integration/application/Hub.java:11–79|`@Service` implements Observability. Constructor takes Sources, Destinations, MetricsPort and LogsPort. add validates and saves, list/get read, requireType protects typed operations, test updates probe state, labels selects provider, targets requires Prometheus, verifyMapping checks both IDs, checkRange bounds duration, metrics/logs dispatch normalized requests. No client construction or direct network I/O.|
|integration/domain/Source.java:8–47|`@Entity` and `@Table`. Protected JPA constructor, public constructor takes name, Type, endpoint and reference. Creates UUID and times, initializes UNKNOWN through record(Status). String enums persist type and status. Getters expose state, `@JsonIgnore` excludes the reference. No network behavior.|
|integration/ports/Sources.java:7|JpaRepository of Source and UUID. Generated proxy supplies save, findAll, findById. Extra inherited mutation methods unused. No custom SQL.|
|integration/ports/Destinations.java:5–7|validate(Source) returns normally for approved configuration or throws. ExternalApi supplies policy.|
|integration/ports/MetricsPort.java:8–12|labels, targets and query take an explicit Source. Query also takes Selection, metric and times. Returns job strings, candidates or samples.|
|integration/ports/LogsPort.java:8–11|labels and search take Source. Search also needs Selection and interval, returns entries. No arbitrary log expression.|
|integration/ports/UpstreamFailure.java:3|Unchecked marker with no details. Used by shared HTTP validation and parsers, caught by probe or MVC advice.|
|integration/infrastructure/ExternalApi.java:16–94|`@Component` implements Destinations. Annotated constructor takes policy string and Boot ObjectMapper. Package constructor accepts a RestClient for tests. httpClient builds transport, validate checks destination, get sends GET and returns only data, labels converts arrays, text and require enforce shapes. Reads environment, calls external URLs.|
|integration/infrastructure/prometheus/Prometheus.java:19–184|`@Component` implements MetricsPort, takes ExternalApi. Public labels, targets, query and internal parse and sample translate Prometheus results. See section 7.|
|integration/infrastructure/loki/Loki.java:13–50|`@Component` implements LogsPort, takes ExternalApi. Public labels and search use Loki HTTP, internal parse checks and orders entries. See section 8.|
|registry/Registry.java:14–67|`@RestController` takes JdbcClient and Observability. Registration validates identity and two UUIDs. Mapping adds id and derives Selection. register, list and get access PostgreSQL, metrics and logs load a mapping then query through the module interface. See section 9.|

The two lab classes are covered in section 12 and all test classes in section 16. Public Java visibility inside integration subpackages does not itself export a Modulith API. Registry and nested records sit at a module root and are visible to other modules, although the current handlers are package-private. Avoid making controllers the Java interface of the future monitoring engine.

## 6. Integration Hub

POST registration binds JSON through DataSources.Registration. Bean validation precedes Source construction. Hub.add invokes Destinations.validate before saving through Sources. Registration performs no network request. There is no automatic polling, endpoint edit or credential rotation endpoint.

A probe uses Hub.get, selects MetricsPort.labels for PROMETHEUS and LogsPort.labels otherwise, then records CONNECTED even for an empty successful list. UpstreamFailure records FAILED. Both paths save and return a Source with HTTP 200. An unknown ID fails before the probe. A regular query does not refresh that status. It can remain CONNECTED after a subsequent query fails.

There is one stateless adapter bean per technology. The endpoint and reference come from the Source loaded by UUID on each call. This supports several destinations of the same type by construction. No Core code fixes a lab address. The sample environment and smoke client intentionally supply demo addresses.

**Transport path** (ExternalApi:22–93). A comma-separated exact policy binds type, URI and optional reference. Each fetch rechecks it. URI templates encode values separately from fixed paths. A reference requires HTTPS and resolves to a nonblank bearer token from an environment key with prefix `OPSIRRA_TOKEN_`. The client disables redirects and configures 3 s connect and 8 s read timeouts. No retry, circuit breaker, explicit concurrency budget or proven whole-body deadline. A response must be 2xx, at most 4 MiB (one extra byte read), parse as one JSON document with no trailing tokens, have success status and non-null data. labels requires an array of strings. Adapters never return raw envelopes. Runtime exceptions inside get become a fresh UpstreamFailure without cause. This prevents upstream body disclosure but hides the distinction between configuration, transport, provider and parsing faults.

## 7. Prometheus integration

|Method|Observed behavior|
|---|---|
|labels:28–33|GET `/api/v1/label/job/values`. Only job values, not every label name. Also the connectivity probe.|
|targets:35–63|GET `/api/v1/targets?state=active`. Requires activeTargets array, labels object and textual health. Maps job, instance, service and environment with asText(null). Missing labels can be null and nonstrings may coerce. Health can be down.|
|query:65–103|Builds metric plus braced matchers. Null start selects GET `/api/v1/query`. Otherwise GET `/api/v1/query_range` with ISO start/end and fixed step 15 seconds. Hub:64–78 rejects one-sided, reversed, equal or over-one-hour intervals. Metric matches ASCII letter/underscore then up to 127 letters, digits or underscores. No general PromQL or colon recording names.|
|parse:105–153|Requires vector for instant and matrix for range, array result and object metric. Each property value must be text. Uses TreeMap. Expands every values pair or single value to a flat sample list. Same map reused within one series. Empty list accepted.|
|sample:155–183|Exactly two elements. Numeric seconds in [0,253402300800), rounded to milliseconds. Text value up to 64 characters, accepts signed numeric/scientific values, NaN and signed Inf. Values stay strings. Native histograms and scalar results unsupported.|

Illustration with decoded query values for readability. For an order-service/lab mapping, Core GET `/api/v1/services/{id}/metrics?metric=up` sends `GET /api/v1/query?query=up{service="order-service",environment="lab"}` with actual percent encoding. A plausible provider reply and the expected Core array follow.

```json
{"status":"success","data":{"resultType":"vector","result":[{"metric":{"__name__":"up","job":"shop","service":"order-service","environment":"lab"},"value":[1735689600,"1"]}]}}
```
```json
[{"labels":{"__name__":"up","environment":"lab","job":"shop","service":"order-service"},"time":"2025-01-01T00:00:00Z","value":"1"}]
```

With `start=2025-01-01T00:00:00Z&end=2025-01-01T00:00:30Z` the provider receives the same selector, both times and `step=15`. A matrix series with `"values":[[1735689600,"1"],[1735689615,"0"]]` yields two samples 15 seconds apart. No check compares returned labels, metric or timestamps with the request. There is no aggregation, ordering guarantee across series, stale-series classification or warning propagation.

The previous Jackson iterator usage is gone. Line 127 uses `metric.properties().forEach`. Tests exercised label copying with Jackson 2.21.4 and a clean deprecation-enabled compile reported no Java deprecation warning. The separate annotation-processing notice is informational.

## 8. Loki integration

Loki.labels (19–21) GETs `/loki/api/v1/labels` through the shared client. These are label names. Loki.search (23–27) sends GET `/loki/api/v1/query_range` with query `{service="order-service",environment="lab"}`, ISO start and end, and limit 100. Both bounds are required and subject to the same one-hour maximum.

Loki.parse (29–48) requires streams and an array, checks both stream labels against Selection, checks values arrays and enforces 100 entries across streams. Each timestamp is 1–19 decimal digits in a string. Long overflow becomes UpstreamFailure. Instant.ofEpochSecond normalizes nanoseconds from epoch. Message must be textual. Entries are sorted newest first. One mismatched stream rejects the entire result.

```json
{"status":"success","data":{"resultType":"streams","result":[{"stream":{"service":"order-service","environment":"lab"},"values":[["1735689600000000000","Payment failed scenario=ERROR"]]}]}}
```

Expected Core result for this illustrative plain-text line is `[{"time":"2025-01-01T00:00:00Z","message":"Payment failed scenario=ERROR"}]`. The lab's actual file format is structured JSON, which would remain a string inside message. No execution or markup interpretation occurs. Additional tuple fields are ignored. Returned timestamps are not checked against bounds. Stream metadata such as instance is discarded. No paging, truncation indicator, tenant header, custom label names, content search or redaction.

## 9. Service discovery and registry

DataSources.targets → Hub.targets → requireType → Prometheus.targets returns candidates, including infrastructure and unhealthy targets. No automatic import occurs. Callers inspect job, instance, service, environment and health, then submit name, environment, metricsId and logsId. There is no candidate ID or persistent target inventory.

Registry.register:35–40 verifies source existence and direction, generates a UUID, inserts a row with bound parameters and reloads it. Mapping.selection:29–31 derives the same service/environment equality pair for both providers. Registry.metrics:54–60 and logs:62–66 choose their respective source IDs. This works for the lab's aligned labels. Missing candidates, disconnected sources, mismatched environments and unrelated Loki streams are not ruled out during registration. A name typo can produce a valid registration and empty results. Instance-specific mappings from the broader context remain future work.

PersistenceTest now lives in `com.opsirra.registry`. It can call register and get without exporting handlers or changing production dependencies. It imports Hub and Source internals as test fixtures, so this is a cross-module integration test, not a demonstration of consumer-only API use. Modulith verification passes on the production graph. A later public registry read service could separate lookup from HTTP. Keep current handler visibility narrow.

## 10. Database design and ERD

Source of truth is `backend/src/main/resources/db/migration/V1__sources_and_services.sql`, lines 1–10 and 12–19. Only the two application tables are drawn. Flyway manages its own migration history. The lab receipt sequence is unrelated.

```mermaid
erDiagram
    data_source ||--o{ monitored_service : metrics_id
    data_source ||--o{ monitored_service : logs_id
    data_source {
        uuid id PK
        varchar name UK "80"
        varchar integration_type "20"
        varchar endpoint "512"
        varchar authentication_reference "64 nullable"
        varchar connection_status "16"
        timestamptz created_at
        timestamptz updated_at
    }
    monitored_service {
        uuid id PK
        varchar name "80 composite unique with environment"
        varchar environment "80"
        uuid metrics_id FK
        uuid logs_id FK
    }
```

Source is the sole JPA entity. String enums match SQL checks for PROMETHEUS/LOKI and UNKNOWN/CONNECTED/FAILED. Every column except authentication_reference is mandatory. Source names are globally unique. Service names are unique within environment. UUIDs and times originate in Java. The database has no timestamp defaults or update trigger. Each service references two existing sources. No cascading delete is specified. PKs and unique keys supply indexes. There are no separate referencing-column indexes or cross-row type checks. Neither service identity syntax nor endpoint policy is enforced by DDL. Duplicate endpoint aliases can be legitimate.

Registry uses JdbcClient record mapping rather than a JPA association. Hibernate validation therefore cannot establish that monitored_service maps correctly. The test that exercises snake_case to record components has not run here. No competing schema generator was found. The lab uses only `payment-service/src/main/resources/schema.sql:1` with SQL initialization always enabled.

No explicit application transaction spans source checks, insert and subsequent select. Repository operations use Spring Data defaults. JdbcClient operations have no enclosing transaction in Registry. A read failure after insert can leave a row committed. Concurrent probes have no version control, so completion order determines the stored state. Avoid holding a transaction open across HTTP. Validate changes on fresh PostgreSQL and restart against the same volume. Use new migrations for changes to deployed V1.

## 11. REST API inventory

These are all explicit application routes. D = `/api/v1/data-sources` and S = `/api/v1/services`. IDs are UUIDs. None requires user authentication or authorization in application code. Restrictions on outbound destinations do not authenticate callers.

|Method and path|Controller and operation|Input|Expected success|Expected exceptional outcomes|
|---|---|---|---|---|
|POST D|DataSources:25 → Hub.add|Source registration JSON|201 Source|400 validation/policy, 409 duplicate|
|GET D|DataSources:32 → Hub.list|None|200 Source[]|500 persistence failure|
|GET D/{id}|DataSources:34 → Hub.get|id|200 Source|400 bad UUID, 404 missing|
|POST D/{id}/test-connection|DataSources:36 → Hub.test|id, no required body|200 Source including FAILED on probe failure|400, 404, persistence errors|
|GET D/{id}/labels|DataSources:39 → Hub.labels|id|200 string[] of jobs or label names|400, 404, 502|
|GET D/{id}/targets|DataSources:42 → Hub.targets|Prometheus id|200 Candidate[]|400 wrong type or UUID, 404, 502|
|POST S|Registry:33 → verifyMapping, insert, get|Service registration JSON|201 Mapping|400 invalid/type, 404 source, 409 conflict|
|GET S|Registry:43 → JDBC list|None|200 Mapping[]|500 persistence failure|
|GET S/{id}|Registry:48 → JDBC lookup|id|200 Mapping|400, 404|
|GET S/{id}/metrics|Registry:54 → Hub.metrics|id, metric, optional start and end together|200 Sample[]|400 syntax/range/type, 404, 502|
|GET S/{id}/logs|Registry:62 → Hub.logs|id, required start and end|200 Entry[]|400 syntax/range/type, 404, 502|
|POST /orders|OrderApplication:33–46 → payment HTTP|scenario query parameter|200 receipt text|400 enum, 500 payment server error, 503 client/transport failure|
|POST /payments|PaymentApplication:26–37 → JDBC|scenario query parameter|200 receipt text|400 enum, intentional 500 or unexpected server error|

**Schemas.** Source registration requires name (Identifier), integrationType (one of the two enum names) and nonblank endpoint ≤512 characters. Optional authenticationReference is 1–64 uppercase ASCII letters, digits or underscores. Source output includes id, name, integrationType, endpoint, connectionStatus, createdAt and updatedAt. Service registration requires name and environment (Identifier) and non-null metricsId and logsId. Mapping adds id. Candidate keys are job, instance, service, environment and health. Sample and Entry examples are in sections 7–8. No paging. Both lab enums accept NORMAL (default), ERROR and SLOW.

The time parameters bind to Instant. Use UTC ISO timestamps. Missing required parameters, conversion errors and invalid JSON normally return 400 through MVC. Unsupported methods and content types can return 405 and 415. Shared advice broadly maps any integrity failure to 409 and any IllegalArgumentException to 400. Other unhandled failures may produce 500. No stable machine-readable error schema. Response statuses in the table are code expectations except where exercised in section 16.

**Management surface.** Core uses Boot defaults and the smoke script expects GET `/actuator/health` with a status object. Both labs explicitly expose health and GET `/actuator/prometheus` (scrape text). Health normally returns 200 when UP and 503 when DOWN. Actuator discovery at GET `/actuator` and health subpaths are framework-managed where enabled. These are not custom controllers. Effective runtime mappings, framework error dispatch and third-party endpoints were not enumerated from a live process. No missing custom endpoint was found among README examples. The documented error fraction is a Prometheus expression, not a Core endpoint. The shared labels path has different semantics by provider.

## 12. Opsirra Lab

Paths relative to `lab/`. Both Java files combine `@SpringBootApplication` and `@RestController`. Their public main methods start separate applications. Neither imports Core.

1. `order-service/src/main/java/example/order/OrderApplication.java:14–46` takes payment.url via constructor, builds a RestClient with 2 s connect and 4 s read settings, and accepts a scenario. order posts it to /payments synchronously. It logs acceptance and returns the receipt. A downstream HTTP 5xx becomes an order 500. Other RestClient exceptions become 503.
2. `payment-service/src/main/java/example/payment/PaymentApplication.java:10–37` injects JdbcTemplate. pay consumes nextval from receipt **before** branching. ERROR logs a simulated failure and returns 500. SLOW sleeps 750 ms on the request thread. Otherwise it logs approval and returns simulated receipt text. No orders or actual payments are stored. Even failures advance the sequence.
3. Both `src/main/resources/application.properties:1–5` files set application names, expose Actuator health and Prometheus, enable HTTP histograms and write Logstash-format files. Payment line 6 enables its SQL initializer. Micrometer should supply status-tagged request counts, latency, JVM, CPU and applicable pool data. No observed measurements are claimed.
4. `prometheus/prometheus.yml:1–11` scrapes both internal ports every 5 s with 4 s timeout, job shop and distinct service labels in environment lab. Counters provide inputs for error rates. `alloy/config.alloy:1–17` matches each application.log, adds matching labels and forwards to Loki's push API. No Docker socket is mounted. Loki stores TSDB v13 indexes and filesystem chunks using a single replica and an in-memory ring (`loki/config.yaml:1–24`). No explicit retention policy.
5. `smoke.py:13–60` uses Python standard-library HTTP with 12 s API and 7 s order timeouts. It polls conditions for up to about 150 s each at 3 s intervals, reuses matching registrations and rejects conflicts. Lines 63–96 check health, both probes, both up targets, mappings, normal traffic, ERROR 500, SLOW 200 with ≥0.7 s elapsed, recovery 200, recent nonzero 500 metrics, historical up and failure text for each service.

The scenarios have no global mode to reset. A normal request resumes normal operation. The injected delay is bounded, although total request duration and concurrency are not bounded by that sleep. Isolation is by artifact and deployment only. Any caller able to reach the lab binaries can request these modes. No profile disables them elsewhere. The lab runs without Core by design. The smoke client intentionally needs both.

## 13. Docker and network architecture

```mermaid
flowchart LR
  Host[Host loopback] -->|8080| C[Core 8080]
  Host -->|8081| O[Order 8080]
  C -->|private| D[(Core db 5432)]
  C -->|integration 9090| P[Prometheus]
  C -->|integration 3100| L[Loki]
  P -->|apps scrape| O
  P -->|apps scrape| A[Payment 8080]
  O -->|apps HTTP| A
  A -->|storage| B[(Lab database 5432)]
  O --> V1[order-logs]
  A --> V2[payment-logs]
  V1 -->|read only| G[Alloy]
  V2 -->|read only| G
  G -->|logging push| L
```

Arrows describe intended traffic, not firewall rules. The diagram assumes the demo network override. Compose project names are opsirra-core and opsirra-lab.

|Configuration|Behavior|
|---|---|
|All three Dockerfiles:1–11|Maven 3.9 Temurin 21 build copies pom and src, runs package with test execution disabled in the image build. Runtime Temurin 21 JRE, /logs owned by UID/GID 10001, copied JAR, non-root java -jar entry point. No wrapper invocation in images.|
|deployment/docker-compose.yml:1–26|postgres:17-alpine db on private only, core-data volume. CORE_PASSWORD required. Core uses SPRING_DATASOURCE_URL/USERNAME/PASSWORD, BIND_ADDRESS and DESTINATIONS. Depends on database health, publishes 127.0.0.1:8080 to 8080.|
|deployment/docker-compose.yml:27–35, .env.example:1–3|private is internal. External network defaults to opsirra-outbound. Template overrides to opsirra-demo and approves both lab HTTP addresses. Empty password must be populated.|
|lab/docker-compose.yml:1–33|Separate postgres:17-alpine database on internal storage with lab-data and LAB_PASSWORD. Payment waits for database health, joins storage and apps. Order joins apps only, uses PAYMENT_URL and publishes 127.0.0.1:8081 to 8080. Both set LOG_PATH and own separate file volumes.|
|lab/docker-compose.yml:34–57|prom/prometheus:v3.5.0 joins apps and integration with metrics volume. grafana/loki:3.5.3 joins logging and integration with logs volume. grafana/alloy:v1.10.2 joins logging, persists positions, reads both log mounts. Config files read-only. Alloy depends on both applications and Loki starting.|
|lab/docker-compose.yml:58–73|Separate data, logs, metrics and positions volumes. apps is ordinary bridge, storage and logging internal, integration external by name, default opsirra-demo.|

Both databases use pg_isready every 3 seconds with 30 retries. That checks server readiness, not successful migrations. No application or collector health checks, restart policies or dependency readiness gates beyond databases. Order can start before payment. Polling mitigates startup races only for the smoke client.

Core has no Compose dependency on the shop. A pre-created network is required even standalone. The two default network names differ. A demo requires matching names and destination approval. Container loopback is local to that container. Host loopback reaches published ports. Docker DNS names resolve on shared networks. Remote company names require routable DNS, firewall egress and trusted TLS as described in `docs/architecture/networking.md`. No database ports are published or attached to integration. The model has no direct Core-to-lab-database link. Runtime reachability, firewall behavior, independent boot and multi-server isolation remain untested.

## 14. Security assessment

**Immediate trust boundary.** Use a dedicated development host with trusted bridge peers only. Core defaults to localhost on the host JVM but binds all container interfaces in Compose. Loopback publishing limits ordinary host exposure. It does not restrict access by containers sharing networks. Loki has authentication disabled. Core lists internal addresses, candidates and opaque logs to any caller with access. Limit membership and ingress before using confidential data. See [Docker port publishing](https://docs.docker.com/engine/network/port-publishing/) and [Docker bridge networking](https://docs.docker.com/engine/network/drivers/bridge/).

**Secrets.** No literal passwords or bearer tokens were found in inspected application/configuration files. .env files are ignored, the example password is blank and source responses omit the reference. Database bootstrap users are reused by both applications within their respective databases. Environment values remain available to privileged operators. The supplied Compose file does not forward arbitrary token variables, so deployments need an explicit protected override. Ignore rules do not cover every possible override filename. Use least privilege and keep secrets out of tracked files and logs.

**Outbound access.** Exact type, URI and reference binding, approved path segments, rejection of user info/query/fragment, no redirects, HTTPS for bearer tokens and encoded query values reduce SSRF exposure. Default empty approval rejects registrations. Administrators still control hostname resolution, allowed IPs and ports. The application does not pin DNS or enforce network egress policy. Restrict outbound access at the network as well. No untrusted free-form query or raw SQL execution path was found.

**Data handling.** Provider messages, labels and endpoints can contain sensitive information. Lab logging uses fixed text, sequence IDs and enums. Core's adapter avoids including provider bodies in exceptions. No evidence establishes complete runtime redaction. Treat all returned text as untrusted, enforce downstream output escaping, and exclude credentials and sensitive lines before any future model access. Size limits do not bound total concurrent heap usage. See [OWASP SSRF guidance](https://cheatsheetseries.owasp.org/cheatsheets/Server_Side_Request_Forgery_Prevention_Cheat_Sheet.html).

**Deferred.** Full user authentication, workspace authorization, multi-tenant isolation and agent policies are outside Phase 01. This deferral is appropriate only for a restricted local demo. No critical public exposure was demonstrated. No intrusive tests or live security scans were performed.

## 15. Dependency assessment

The audit used OpenJDK 21.0.13.1, Maven wrapper 3.3.4 (script-only distribution, Maven 3.9.14), Docker client 29.1.3 and Compose 2.40.3. All POMs inherit Spring Boot starter parent 3.5.16, Java 21 and version 0.1.0. Default packaging is JAR. No aggregate build is required. Backend coordinates are com.opsirra:opsirra-core and lab group is example.shop. The wrapper properties pin the distribution URL but omit a checksum. Container builds use a floating Maven 3.9 image.

|Location|Purpose and evidence|
|---|---|
|All POMs:1–13 and starter dependencies|Parent manages versions and build defaults. Web brings MVC, JSON, embedded servlet server and RestClient. Actuator supplies health and instrumentation. Test starter supplies JUnit, Spring test utilities, assertions and Mockito. Lab has no test sources yet.|
|backend/pom.xml:13–24, 55–65|Modulith BOM 1.4.14 manages starter-core and starter-test. Test verifies module access and cycles. Core includes documentation processing. [Spring Modulith compatibility](https://docs.spring.io/spring-modulith/1.4/appendix.html) associates 1.4 with Boot 3.5. [Boot requirements](https://docs.spring.io/spring-boot/3.5/system-requirements.html) cover Java 21.|
|backend/pom.xml:25–55|Data JPA supplies Hibernate and JDBC facilities used by both repositories and JdbcClient. Validation supplies Jakarta constraints. Flyway core and PostgreSQL support are complementary, not duplicates.|
|backend/pom.xml:65–78|Testcontainers PostgreSQL provides the container, junit-jupiter integrates it with JUnit. PostgreSQL driver has runtime scope. Same artifact name in different groups is intentional.|
|lab/order-service/pom.xml:13–39, lab/payment-service/pom.xml:13–48|Both add Micrometer's Prometheus registry. Payment alone adds JDBC and runtime PostgreSQL. No Lab-to-Core artifact dependency.|
|All POMs, build/plugins|Boot Maven plugin repackages executable jars. Compiler 3.14.1 and Surefire 3.5.6 inherited in observed build. No custom disablement of processing, tests or warnings in POMs.|

**Resolved Core versions** from the Surefire classpath, rather than directory names in the Maven cache: Boot 3.5.16, Spring Core/Web 6.2.19, Modulith 1.4.14, Hibernate 6.6.53.Final, Flyway core and PostgreSQL module 11.7.2, JDBC driver 42.7.11, Jackson databind 2.21.4, Testcontainers 1.21.4, JUnit Jupiter 5.12.2, Mockito 5.17.0 and embedded Tomcat 10.1.55. No conflicting direct declarations found. Compiler and test evidence supports this combination for the tested paths. It does not establish Hibernate schema validation, Flyway execution on PostgreSQL 17, Testcontainers daemon compatibility or packaged runtime compatibility.

**Security evidence.** [Apache Tomcat's advisory list](https://tomcat.apache.org/security-10.html) identifies CVE-2026-86350, an HTTP/2 header mix-up affecting 10.1.55–10.1.59. The resolved version matches. No HTTP/2 enablement appears in the supplied configuration. This is a dependency finding, not a demonstrated reachable vulnerability. Review the full current advisory set and use a compatible patched release before wider deployment. Neither Grype nor Trivy was installed. No complete dependency or image scan was established. No dependencies were changed.

## 16. Test coverage and actual results

### Commands and observed outcomes

|Check|Result|
|---|---|
|`cd backend` followed by `./mvnw clean test`|17 production and 6 test files compiled. 10 discovered, 5 passed, 0 assertion failures, 4 errors, 1 skipped. All four HubTest methods failed during Mockito initialization with “Could not self-attach to current VM using external process”.|
|Offline diagnostic retry using Surefire 3.5.5 plus explicit Mockito agent|9 passed, 0 failed, 0 errors, 1 skipped. Temporary command-line override only.|
|Offline clean test with default Surefire 3.5.6, explicit Mockito agent and deprecation reporting|**BUILD SUCCESS**, 10 tests, 9 passed, 0 failures, 0 errors, 1 skipped. This isolates JVM attachment as the observed default-run problem.|
|`backend/mvnw -f lab/order-service clean test` and corresponding payment-service command|Both BUILD SUCCESS, one Java file compiled in each. “No tests to run” in both.|
|Offline clean verify of all three with startup agent|All three failed at Boot 3.5.16 repackage. Missing cached artifacts include spring-boot-buildpack-platform and spring-boot-loader-tools. Maven Central host resolution failed independently with curl error 6. Plain jar creation does not prove executable jars.|
|Compose config --services for both projects with transient nonsecret password placeholders|Both parsed, 2 Core and 6 lab services. No image build, pull, network or actual DB change. Compose cannot validate Alloy, Prometheus or Loki application semantics.|
|Docker version and Testcontainers|Client available. Permission denied connecting to unix:///var/run/docker.sock. Testcontainers found no usable Docker environment.|
|Smoke script|Python AST parsing passed. No live run because Docker access prevented validating the intended targets. Script registers state and generates traffic, so it was not pointed at unknown local services.|

Reproduction of the successful test-only check from backend, with the already resolved Mockito artifact:

```bash
./mvnw -o -Dmaven.compiler.showDeprecation=true \
  -DargLine="-javaagent:$HOME/.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar" \
  clean test
```

No tests were removed, excluded or disabled by the audit. Processing remained enabled for both compile phases. The generated Modulith Javadoc file confirms processor activity. The default JVM warning about future processor discovery is distinct from deprecated source API usage. No deprecation warning appeared with reporting enabled.

### Every test and its limits

All paths below are relative to `backend/src/test/java/com/opsirra/`. Tests use JUnit Jupiter. No constructor injection is required. PersistenceTest uses parameter injection.

|Class and method|Type and assertions|Evidence limit|
|---|---|---|
|ArchitectureTest:6–9 boundaries|Architecture. ApplicationModules.of(OpsirraApplication.class).verify() completes without exception.|No context boot or behavior validation.|
|integration/HubTest:18–29 failedProbeIsSaved|Mockito unit. Fake Sources returns a Source. MetricsPort.labels throws. Assert FAILED and verify save of same object.|No real timeout, successful transition or reload.|
|HubTest:31–36 rejectsExpressionInjection|Rejects a compound expression with IllegalArgumentException and verifies no metrics call.|One malicious expression only.|
|HubTest:38–46 bindsSecretsToExactDestination|Real ExternalApi policy accepts the approved HTTPS reference and rejects other host, user info, HTTP and changed reference.|No environment token lookup or TLS exchange.|
|HubTest:48–54 invalidRegistrationIsBadRequest|Standalone MockMvc sends invalid name. Expects 400 and no repository interaction.|No success serialization, registry endpoints or full advice stack.|
|integration/infrastructure/ExternalApiTest:16–32 encodesSelectorAndRejectsRedirect|MockRestServiceServer checks exact encoded instant URI and empty vector. A 302 on labels must throw UpstreamFailure. Verifies both requests.|Injected client replaces production transport. No real redirect, socket, timeout or size-limit exercise.|
|integration/infrastructure/prometheus/PrometheusTest:11–17 matrix|Fixture checks second sample time equals 2500 ms and first job label equals shop.|No range HTTP call or selector verification.|
|PrometheusTest:19–24 vector|Fixture checks value string and rejects missing structure.|No target/label parsing, special values or mismatched returned identity.|
|integration/infrastructure/loki/LokiTest:10–19 scopesLogsAndPreservesOpaqueText|Checks 123 ns precision, markup retained as text and rejection of different service.|No HTTP, sorting across streams, malformed timestamp or cap coverage.|
|registry/PersistenceTest:13–32 storesMappings|Boot integration. PostgreSQL 17 container, dynamic URL and credentials. Hub adds two sources, Registry round-trips mapping, asserts count two and reversed types throw.|**Skipped** by existing disabledWithoutDocker condition. No live assertion reached. Even when run, direct Java calls bypass MVC validation.|

Tests show policy and transformation behavior. They do not establish independent startup, successful persistence, provider conformance or data provenance. The smoke script can accept an old nonzero counter re-scraped after the start time. The adjacent log check helps but does not show an increment attributable to the request.

## 17. End-to-end execution flows

Source-derived happy path, not a trace captured from a running deployment.

```mermaid
sequenceDiagram
    participant U as Operator
    participant B as Boot and Flyway
    participant D as DataSources
    participant R as Registry
    participant H as Hub
    participant DB as Core PostgreSQL
    participant P as Prometheus adapter
    participant L as Loki adapter
    participant X as ExternalApi
    participant M as Prometheus server
    participant K as Loki server
    B->>DB: Connect and migrate V1
    B->>DB: Hibernate validate Source
    U->>D: POST sources once for each type
    D->>H: add Source
    H->>X: validate policy
    H->>DB: Sources.save
    DB-->>U: IDs via Hub and controller
    U->>D: POST test-connection for each ID
    D->>H: test and load source
    alt Metrics source
        H->>P: labels
        P->>X: job values
        X->>M: GET job values
        M-->>X: success and data
    else Log source
        H->>L: labels
        L->>X: label names
        X->>K: GET labels
        K-->>X: success and data
    end
    H->>DB: Save probe status
    H-->>U: Source via DataSources
    U->>D: GET targets
    D->>H: targets
    H->>P: targets
    P->>X: active targets
    X->>M: GET targets
    M-->>X: activeTargets
    P-->>U: Candidates via Hub and DataSources
    U->>R: POST explicit registration
    R->>H: verifyMapping
    H->>DB: Check both source types
    R->>DB: Insert and reload mapping
    R-->>U: Mapping
    U->>R: GET service metrics
    R->>DB: Load mapping
    R->>H: metrics with selection
    H->>DB: Resolve typed source
    H->>P: query
    P->>X: encoded instant or range
    X->>M: GET query or query_range
    M-->>X: vector or matrix
    X-->>P: data
    P-->>H: Samples
    H-->>R: Samples
    R-->>U: JSON
    U->>R: GET service logs
    R->>DB: Load mapping
    R->>H: logs with selection and interval
    H->>DB: Resolve typed source
    H->>L: search
    L->>X: encoded selector
    X->>K: GET query_range
    K-->>X: streams
    X-->>L: data
    L-->>H: Entries
    H-->>R: Entries
    R-->>U: JSON
```

1. Compose starts the dedicated database. Its health condition releases Core. OpsirraApplication.main invokes Boot, which resolves properties, discovers beans and configures the data source.
2. Flyway applies pending migrations. JPA validates the Source mapping. Registry uses the same database through JdbcClient. No company endpoint is required for startup.
3. DataSources.add validates the request. Source creates the initial ID and status. Hub.add checks policy and persists. Repeat for Loki.
4. DataSources.test runs Hub.test. Label results establish metadata access only. FAILED is stored on UpstreamFailure.
5. DataSources.targets and Prometheus.targets convert active target metadata. The caller selects a service explicitly.
6. Registry.register calls Hub.verifyMapping. Missing IDs become 404 and wrong kinds become 400.
7. Registry stores both foreign keys and the identity. Mapping.selection constructs matchers when queried.
8. Registry.metrics, Hub.metrics and Prometheus.query issue the requested instant or range query through ExternalApi.get. Prometheus.parse and sample flatten it.
9. Registry.logs, Hub.logs and Loki.search use the other ID. Loki.parse enforces stream labels and returns sorted entries.
10. Spring MVC serializes the records. Queries with upstream failures normally reach IntegrationErrors and return 502. Empty matching results return ordinary empty arrays.

## 18. Code quality findings

Severity reflects the current local Phase 01 use case. CRITICAL means proven security exposure or fundamental correctness failure. HIGH means significant functionality, architecture or acceptance risk. MEDIUM means reliability, maintenance or test risk. LOW means minor cleanup. No CRITICAL finding was established. Each item includes impact and a proposed remedy. None was implemented.

|ID and severity|Evidence|Problem and impact|Recommended correction and reason|
|---|---|---|---|
|01 HIGH|PersistenceTest:13–31, smoke.py:63–96, Dockerfiles:5|The only DB test can skip and no live telemetry evidence exists here. A successful test phase can conceal broken deployment.|Run the complete suite on a Docker-capable host and retain migration, startup and smoke evidence before acceptance.|
|02 HIGH|Registry:35–40, Observability:12–22, Hub:59–62|Correct source types do not prove common service identity. Misconfiguration can silently produce empty or unrelated telemetry.|Verify both mappings with representative labels and an explicit unavailable/no-data state. Permit an intentional pending state for quiet services. Test mismatched environments and identifiers.|
|03 HIGH|Prometheus:99–153, Loki:29–48|Metric responses are detached from requested identity. Neither adapter checks returned time against the requested interval. Cross-service or stale data can drive wrong assessments.|Validate metric name and required labels against Selection and distinguish stale or out-of-window data. Preserve legitimate provider timing semantics with boundary fixtures.|
|04 HIGH|Hub:40–53, ExternalApi:64–75, UpstreamFailure:3|Metadata success is presented as connectivity. Policy, auth, timeout, invalid payload and provider outage collapse into one failure. Automated evaluation cannot reliably distinguish unavailable evidence.|Document probe scope, preserve safe failure categories and test denied, malformed, empty and timed-out reads. Keep response bodies and secrets private.|
|05 HIGH|deployment/docker-compose.yml:3–26, lab/docker-compose.yml:3–25,41–52, loki/config.yaml:1|Trusted peers can access unauthenticated services. Applications reuse bootstrap DB identities. Broad access would increase impact of a compromised peer.|Keep real data off shared demo networks, restrict ingress and use separate least-privilege application roles with controlled migration rights before company use.|
|06 MEDIUM|backend/pom.xml:25–39, resolved Tomcat in section 15|Version falls within a published HTTP/2 advisory. Wider deployment may change protocol exposure.|Review reachability and supported security patches, scan packaged images and verify fixes before enabling external ingress.|
|07 MEDIUM|Registry:14–66, V1 SQL:12–19|HTTP, source validation, SQL and readback share one class. A failed readback may follow a committed write. Other modules have no lookup API independent of MVC.|Move reusable registration and lookup behind a small registry application service when needed. Keep local write/read atomic and avoid network I/O inside transactions.|
|08 MEDIUM|V1 SQL:1–19, Hub:34–61|FKs ensure existence only. Out-of-band writes can reverse types or reuse one ID. FK lookup indexes absent.|Test invalid writes and recheck direction on read as today. Add distinct-ID and stronger DB invariants if additional writers appear. Add indexes when lookup/deletion plans justify them.|
|09 MEDIUM|ExternalApi:33–37,64–71, Prometheus:115–150, Registry:44–45, Hub:30|Per-request byte bound still allows many JSON trees, sample lists and blocking reads concurrently. Unpaged listings scale poorly.|Measure slow body behavior and peak cardinality. Bound concurrent requests and work per source before scheduling. Add paging when listings grow.|
|10 MEDIUM|Source:35–37, Hub:40–48|Overlapping probes can overwrite status, and updatedAt conflates record update and probe time.|Define freshness and ordering before relying on status. Test concurrent probes and use conditional updates if overlap is possible.|
|11 MEDIUM|DataSources:27–43, Source:8–47, RequestErrors:8–20|Persistence entity doubles as response. New getters can leak metadata. Broad exception handlers can mislabel bugs as client errors.|Add response allowlist tests and use an explicit response shape as the entity grows. Narrow exception mappings and return safe error codes for diagnosis.|
|12 MEDIUM|smoke.py:74–95|Fresh query time and a nonzero cumulative count do not prove this request raised the count. Historical up check only needs one good sample.|Compare per-route counter baselines and deltas, handle counter resets, check environment and correlate a fresh failure log. Verify a subsequent healthy observation.|
|13 MEDIUM|HubTest:18–20, backend/pom.xml:79–86|Mockito inline self-attachment fails in this environment and breaks even policy tests that do not need mocks.|Use a supported startup agent in the test environment or an appropriate interface mock strategy. Keep plain clean test reproducible and isolate unrelated fixtures.|
|14 MEDIUM|OrderApplication:31–46, PaymentApplication:24–37, lab POMs|Lab failure controls are always active in those binaries. No isolated tests cover HTTP propagation, database failure or delays.|Keep artifacts lab-only. Add scenario and timeout tests and a positive lab configuration guard if binaries can run outside that boundary.|
|15 MEDIUM|Loki:23–48, Observability:10–11|Entry loses source stream context. Limit 100 has no truncation indication. Sample strings include non-finite numbers.|Define how partial data, instance identity and non-finite values are represented before evaluation. Otherwise downstream evidence can look complete when it is not.|
|16 MEDIUM|Git index, .gitignore:1–6|No tracked files or baseline commit. Generated build metadata appears as untracked work.|Review the intended source set and create a clean baseline after approval. Exclude generated metadata to make future audits reproducible.|
|17 LOW|Three Dockerfiles:1–11, wrapper properties:1–3, lab POMs:22–26|Duplicated image recipe, floating build tags, unused lab test dependencies and no wrapper checksum create drift risk.|Keep independent builds, align tested versions, verify wrapper distribution integrity and use the test starters when adding lab tests.|
|18 LOW|DataSources:39–40, Hub:51–53, Prometheus:28–63|labels returns different concepts, the controller loads a Source for Hub and the two-way conditional assumes every future type is Loki.|Document provider semantics and make dispatch exhaustive when expanding types. Use an ID-based Hub method for consistency.|
|19 LOW|ExternalApi:22–30, Prometheus:28–184, Loki:23–48, shared/Identifier:3–6|Inconsistent spacing, wildcard imports, fully qualified annotations and compressed validation make adapter review uneven.|Apply consistent formatting and imports. Preserve compact ports and shared identity validation. No additional framework is justified.|

Good foundations include constructor injection, explicit record contracts, bound SQL values, a single shared outbound HTTP implementation, limited label grammar and an uncomplicated application graph. The main SOLID concern is responsibility concentration in Registry and ExternalApi. There is no demonstrated need for a generic plugin framework, a message broker or individual microservices for Core modules.

## 19. Prioritized corrective actions

**Before declaring Phase 01 complete**

1. Reproduce a normal clean test and clean verify of all three projects with required dependencies available. Resolve the JVM attachment issue consistently. Require zero failed, errored and skipped Core tests on the acceptance host. Inspect the executable jars and build the images. This separates environment failures from product failures.
2. Use dedicated nonproduction networks and test volumes. Start standalone Core first. Confirm health, Flyway history, schema validation and persistence after restart. Start the shop independently and verify both scrape targets and the Alloy-to-Loki path. Check actual network membership and absence of published database ports. Do not reset existing volumes.
3. Run `python3 lab/smoke.py` only against the intended demo. Record both probe results, candidate labels, mappings, instant and range samples, counter changes and matching failure messages with sensitive data removed. Confirm recovery, distinguish wrong mappings, and test two sources of the same type. Demonstrate Core remains healthy if telemetry is unavailable.
4. Address findings 02–04 before using results as monitoring inputs. Agree on time, identity, empty, stale, partial, failed and non-finite semantics. Include negative tests for wrong labels, ranges, redaction, malformed payloads, body limits and permission failures.
5. Retain a reviewed source baseline and environment/version evidence. Confirm local network restrictions. Review dependency advisories and least privilege before using any real company endpoints.

**As the first monitoring consumer is designed**, expose a minimal registry read contract independent of MVC, decide the transaction scope of changes and set query concurrency budgets. Broader multi-tenancy, AI and operational automation remain deferred.

## 20. Phase 02 readiness assessment

|Capability|Current foundation|Remaining design or evidence needed|
|---|---|---|
|Monitoring engine|Observability.metrics and typed source IDs|Stable registry read API, trustworthy sample identity and unavailable-data semantics|
|Scheduled metric evaluation|Instant/range calls, 15-second step and one-hour cap|Scheduling, deadlines, bounded concurrency, overlap prevention and freshness policy|
|Monitoring rules|Named raw series only|Thresholds, aggregation, rates, sustained windows, resets and severity. README PromQL cannot pass Hub's identifier grammar|
|Incident creation|Mapped service UUID and environment|Explicit lifecycle and reliable distinction between integration outage and service failure|
|Fingerprinting and deduplication|Unique service/environment pair|Stable rule and affected-scope identity, replica policy, atomic duplicate prevention and recovery behavior|
|Incident persistence|Flyway and dedicated PostgreSQL configuration|Prove persistence first. Incident schema and transactions belong to the next phase|
|Events|Modulith module graph verified|No event producer or consumer today. Define transaction timing and idempotency with the first consumer|
|Future investigations|Constrained HTTP paths and normalized DTOs|Evidence provenance, instance identity, privacy controls and human review. Keep deterministic monitoring independent of model availability|

**Decision — NOT READY FOR PHASE 02.** Missing Phase 02 features are expected and do not count against Phase 01. The blockers are unmet Phase 01 evidence for PostgreSQL, independent startup, real cross-network telemetry and failure recovery, plus insufficient assurance that returned data belongs to the intended service. The existing modular design is worth retaining. Reassess after the acceptance run and targeted correctness checks above.

