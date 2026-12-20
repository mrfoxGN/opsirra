# Phase 03-C · Investigation contracts and lifecycle

The public package `com.opsirra.investigation` defines an in-process Java 21 contract. Spring Modulith permits only the `shared` module, which supplies the existing identifier syntax. The C.1 contracts have no runtime components. C.2 adds an internal persistence service.

## Agent extension

A future implementation of `InvestigationAgent` declares immutable metadata with a stable ID, version, role and nonempty capability set. IDs and capabilities are case-sensitive values. A new agent can declare a new capability without editing a central list. The C.3 registry rejects duplicate IDs and matches the requested role and capability before dispatch. Each attempt records the agent metadata used for that call.

The existing AI agent contract describes model invocation and model-specific outcomes. A future reasoning agent can translate those outcomes internally. Incident evidence describes monitoring thresholds and counts. Future collectors can translate approved observations into this module's evidence without importing those schemas into the contracts.

## Investigation and execution

- An investigation identifies an incident, service, environment, correlation ID, observation window and absolute deadline. Sibling calls share the same immutable context.
- Assign a fresh attempt UUID for each call, including any retry. One attempt selects one advertised capability. Its budget limits the number of outputs and cannot extend the investigation deadline.
- A request snapshots authorized evidence by UUID. Keys must match evidence IDs. Inputs must originate in the same investigation and a different attempt. These consistency checks do not authorize access. A future caller must verify service scope and supply only approved, redacted inputs.
- The cancellation callback is separate from the immutable request. The C.3 engine checks time at dispatch, signals cancellation and isolates agent exceptions. Agents must propagate cancellation to blocking work. Record construction never reads a clock or schedules work.
- The result retains the request for correlation and citation checks. Avoid logging the full request or result. These records are not a persistence or network schema.

## Observations and conclusions

Collectors emit observations with a stable evidence ID, key, numeric value and unit or a state code. Provenance identifies the producing attempt, source UUID, operation and separate observation and collection times. Observations cannot claim a sibling's work, reuse an input ID or repeat an ID in a result. Source identity does not imply that a measurement is service-specific.

Reasoners require evidence. Each conclusion carries a nonblank summary and at least one citation drawn from the supplied snapshot. Reasoners cannot produce observations. A conclusion is an interpretation and cannot enter the evidence map as an observation.

| Status | Required outcome |
| --- | --- |
| SUCCESS | No failure. An empty result can record a completed search with no findings. |
| PARTIAL | At least one valid output plus an explicit failure, including cancellation or deadline if applicable. |
| CANCELLED | Cancellation without retained outputs. |
| TIMEOUT | Deadline exceeded without retained outputs. |
| FAILED | Another explicit failure without retained outputs. |

Elapsed duration is nonnegative. The budget bounds output count only. Runtime deadline enforcement, byte limits, redaction, scheduling, registration, failure handling and actual agents remain future work.

## C.1 targeted verification

From the repository root run the following command.

```sh
(cd backend && env -u OPSIRRA_AI_PROBE -u OPSIRRA_DATABASE_PROBE ./mvnw -o -Dtest=InvestigationContractsTest,ArchitectureTest test)
```

Six contract tests and one module architecture test passed with zero skips. The previous full regression baseline remains separate.

## Phase 03-C.2 · Persistence and lifecycle

The public `Investigations` interface exposes immutable runs and attempt history. Its implementation uses Spring JDBC and transactions inside `investigation.internal`. V6 adds three tables. The existing incident and service tables remain owned by their modules. Composite foreign keys enforce the incident, service and environment association. There are no additional Java module dependencies.

### Identity and consistency

Callers supply a stable request UUID and proposed investigation context. The unique request key serializes concurrent creation. A matching retry returns the stored run including its original investigation ID and current status. Reuse with different correlation, incident, service, environment, observation window or deadline fails. Use new request and investigation IDs to reinvestigate the same incident. Keep timestamps at PostgreSQL microsecond precision.

| From | Allowed destinations | Guard |
| --- | --- | --- |
| PENDING | RUNNING | One conditional update before the investigation deadline |
| PENDING | CANCELLED, TIMED_OUT | Explicit cancellation or deadline outcome |
| RUNNING | COMPLETED, PARTIAL, FAILED, CANCELLED, TIMED_OUT | Current owner with an unexpired lease |
| RUNNING | INTERRUPTED | Explicit recovery after lease expiry |

Every other state is terminal. Start and finish times use the database clock. Pending cancellation or timeout has no start time. A run records its final disposition separately from execution outcomes. COMPLETED accepts only successful attempts, including a run with no work. PARTIAL requires a retained successful or partial attempt and a failure code. FAILED requires an ordinary failure. CANCELLED and TIMED_OUT require CANCELLED and DEADLINE respectively. The caller decides that a budget has elapsed. No scheduler runs here.

Row locks serialize execution appends and finalization. V6 also guards transitions and closed history at the database boundary. The runtime role has column-specific insert and update privileges on runs, append and read access to history, and no delete privileges. The store never saves a raw request, provider response, input snapshot, exception message or free-form conclusion.

### Ownership and recovery

Each service instance creates a random owner UUID. Starting claims a lease for 60 seconds by default. The setting `opsirra.investigation.lease-seconds` accepts 1 through 3600. The C.3 coordinator renews while waiting for an agent. Standalone lifecycle clients must still renew explicitly. PostgreSQL time determines ownership. A paused process that misses renewal forfeits ownership even if it remains alive. It cannot resume writes after expiry.

Recovery is explicitly requested for a single investigation ID. A valid lease prevents recovery, including by another instance. Expired RUNNING work becomes INTERRUPTED with the investigation-only reason OWNER_LOST. Pending work remains pending. Previously committed attempts and evidence remain readable. There is no automatic start, takeover or replay. A new investigation requires a new request.

### History and disclosure limits

Each final execution result is appended once using its attempt UUID. The store records immutable attempt metadata, status, failure code, elapsed nanoseconds and recording time. Evidence rows reference the producer and retain ordered typed measurements or states, source, operation and observation and collection times. History is read in a single ordered query. Uncommitted attempts are absent after a crash.

The aggregate limits are 64 attempts and 100 evidence items per run. Attempt metadata is capped at 4096 bytes and 32 declared capabilities. Numeric values allow up to 38 significant digits and scale 0 through 12. A failed append rolls back all its rows. Configure `opsirra.investigation.storage-codes` as a comma-separated allowlist of reviewed nonsecret agent IDs, versions, capabilities, operations, keys, units and state codes. The default empty list rejects appends. Never populate it from incoming agent or provider data. Future collectors must supply authorized measurements and opaque source IDs. Approval of a label alone cannot verify the meaning of a number.

### C.2 targeted verification

Use the existing local PostgreSQL 17 Alpine and Testcontainers images. The fixture seeds an incident under V5 before applying V6 and runs lifecycle operations as opsirra_app.

```sh
(cd backend && env -u OPSIRRA_AI_PROBE -u OPSIRRA_DATABASE_PROBE ./mvnw -o -Dtest=InvestigationPersistenceTest,InvestigationContractsTest,ArchitectureTest test)
```

Eleven persistence tests, six contract tests and one architecture test passed. Restart coverage uses a fresh store instance against the same PostgreSQL fixture. No live migration or full regression was performed.

## Phase 03-C.3 · Agent registry and sequential execution

Spring injects all InvestigationAgent beans into an internal registry. Metadata is captured once at startup. IDs are unique across roles. Candidates match both role and capability and are sorted by case-sensitive ID in Java string order. The first candidate wins. No fallback, automatic retry or replay occurs. Production has no agent implementations. An empty registry is valid.

### Dispatch

The sequential entry point of InvestigationEngine accepts an ordered Plan with one stable request UUID, investigation context and 1–64 steps. Collector budgets together may reserve at most 100 outputs. Step deadlines are absolute and cannot exceed the investigation deadline. The trusted caller supplies a fast, nonblocking cancellation signal and authorizes the plan and evidence scope. Call outside any transaction.

Creation resolves concurrent conflicts on either the request or investigation key. Only the caller winning the conditional PENDING to RUNNING transition dispatches. Other calls return the current stored state without waiting for completion. Keep the same plan for retries of the same request. V6 stores outcomes, not the plan. Use a new request and investigation for a different plan.

The engine validates attempt metadata against the existing storage allowlist before invoking an agent. It creates a fresh attempt and runs the agent on a virtual thread without a transaction or borrowed persistence connection. Sequential plans run one step at a time. C.5 adds explicit independent stages. From C.4 onward, collectors and reasoners receive the same bounded view of prior committed observations for their run. Each result must match the dispatched request, satisfy the C.1 invariants, use approved evidence codes and have fresh evidence IDs. The coordinator measures elapsed time and persists a final attempt before moving to the next step. No pending attempt row is inserted. C.2 continues to exclude conclusion text.

### Outcomes

| Condition | Decision |
| --- | --- |
| All steps succeed | COMPLETED |
| Missing candidate, unapproved metadata or missing reasoning inputs | Record a planning issue as UNSUPPORTED or INVALID_INPUT. Skip dispatch without inventing an attempt |
| Agent exception | Persist FAILED with INTERNAL_ERROR and continue |
| Null, mismatched or rejected output | Persist FAILED with INVALID_OUTPUT and continue |
| Ordinary issues after the plan | PARTIAL if a SUCCESS or PARTIAL attempt was retained, otherwise FAILED. First issue supplies the reason |
| Cancellation or timeout | Stop immediately with CANCELLED or TIMED_OUT. Retain previous history. Persist the interrupted attempt if dispatched |
| Agent returns valid PARTIAL with cancellation or deadline | Preserve its evidence, stop with PARTIAL and the supplied reason |

### Ownership and limitations

The coordinator renews before dispatch and at one third of the configured lease during a call. It polls the cancellation signal and deadline at intervals of up to 25 ms between database operations. It signals cancellation, interrupts the worker and discards late output. Java cannot forcibly stop an uncooperative agent. Blocking database operations can delay polling. C.5 adds global admission and reduces the polling interval.

All writes remain subject to owner, lease and lifecycle checks. Losing a claim stops scheduling. An expired lease requires explicit recovery. If the investigation deadline passes during renewal, a conditional timeout can close only a valid local claim. Database errors propagate to the caller and may leave work requiring recovery. There is no background scheduler or automatic incident dispatch.

### C.3 targeted verification

```sh
(cd backend && env -u OPSIRRA_AI_PROBE -u OPSIRRA_DATABASE_PROBE ./mvnw -o -Dtest=AgentRegistryTest,InvestigationPersistenceTest,InvestigationContractsTest,ArchitectureTest test)
```

The targeted run passed 33 tests with zero skips or failures. It used synthetic agents and isolated PostgreSQL only.

## Phase 03-C.4 · Shared evidence snapshots

The first agent receives an empty view. After a collector commits observations, the sequential engine rebuilds the view from V6 history before dispatching another step. Both roles receive an immutable Execution.Request.snapshot(). The existing inputs() accessor returns its ordered, read-only UUID map. Earlier requests keep their original snapshots. No process-wide cache or mutable data is shared across investigations.

Use Investigations.snapshot(id) to reconstruct a view without executing agents. The same pure aggregation function handles live and reconstructed history, including PostgreSQL timestamp precision. No schema change is needed. The extra bounded history read after a contributing step avoids maintaining a second representation of observation timestamps. It does not hold a database connection during agent execution.

### Identity and order

Only committed SUCCESS and PARTIAL observations qualify. Every record must belong to the requested investigation. Each observation must match the entire producing attempt, including agent identity, version, capability and execution UUID. Its evidence UUID, source UUID, operation, observation and collection times and typed value remain intact. Failed attempts supply no evidence. An inconsistent history is rejected instead of partially trusted.

Reprocessing the same record or identical evidence UUID and content is idempotent. Reusing an identity with different content is invalid. Different evidence IDs survive even when source, time and key match or values contradict each other. No winner, averaging or truth ranking is inferred. The engine also tracks omitted IDs to prevent their reuse in later attempts.

The reduction sorts by ascending observation time, then producer UUID and evidence UUID using Java UUID order. Capability metadata is sorted by identifier. Ordering is independent of arrival order. A later snapshot may include an earlier observation that displaced a previously visible item. Existing snapshots remain unchanged. C.5 reuses this reduction at stage boundaries.

### Limits and trust

| Limit | Behavior |
| --- | --- |
| 64 attempts and 100 evidence items | Matches the V6 and plan bounds |
| 32 capabilities and 4096 bytes of producer metadata | Reuses persistence limits. Excess metadata is invalid |
| 2048 bytes per observation including provenance | Limits the share of a single observation to 1/32 of the total |
| 65536 bytes per evidence map | Bounds the data copied to each agent independently of the number of agents |

Size is measured as compact UTF-8 JSON with ISO timestamps. The map budget includes UUID keys, separators and braces. It excludes the enclosing request and fixed omission counters. Visit observations in sorted order, skipping an oversized item, an item beyond the count cap, or an item that does not fit the remaining bytes, in that priority order. Later smaller items may still fit. EvidenceSnapshot.truncated() and omissions() expose separate counts for all three cases. A reasoner with no visible evidence due to truncation is skipped with LIMIT. Truncation never alters durable rows or marks conflicting values as resolved. Full authorized history remains available through Investigations.history(id).

All provider data remains untrusted. The existing approved codes, bounded decimal values and typed states are the only stored observations. Conclusions, commands and raw responses never enter the evidence map. Treat even approved codes as data. Callers must still authorize investigation access. Constructing an input map directly does not establish durable ownership.

### C.4 targeted verification

```sh
(cd backend && env -u OPSIRRA_AI_PROBE -u OPSIRRA_DATABASE_PROBE ./mvnw -o -Dtest=EvidenceSnapshotTest,AgentRegistryTest,InvestigationPersistenceTest,InvestigationContractsTest,ArchitectureTest test)
```

All 44 targeted tests passed. Isolated PostgreSQL coverage includes sequential collector and reasoner handoff, failure isolation, fresh-store reconstruction and preservation of 100 durable observations when the view exceeds its byte budget.

## Phase 03-C.5 · Bounded parallel execution

### Stages and compatibility

The existing Plan entry point wraps each step in its own stage. A StagedPlan accepts an ordered list of nonempty Stage values. The caller declares independent steps within each stage and places dependent steps in subsequent stages. A single stage can be wider than the concurrency limit. Steps start in declared order as capacity becomes available. Scheduling order does not imply that an agent will finish first. Registry beans may be selected for concurrent calls and must keep mutable state local to each invocation.

The flattened plan has the same 64-step limit, 100 reserved collector outputs and absolute budgets as before. Every member of a stage receives the same immutable snapshot instance, including members admitted later. Workers publish candidates only. The coordinator waits for a terminal outcome for each stage member, validates sibling IDs and commits in declared order. A later duplicate evidence ID fails as INVALID_OUTPUT. Distinct contradictory observations are retained. After a contributing stage, the coordinator rebuilds one snapshot from committed V6 history with the C.4 count, size, provenance and omission rules.

Each attempt commits independently under the existing owner and lease conditions. A crash can therefore leave a prefix of a stage committed. No step is automatically retried or replayed. No transaction or pooled connection spans agent work. The coordinator makes short separate lease calls during execution.

### Per-instance admission

| Spring property | Default | Resource |
| --- | ---: | --- |
| opsirra.investigation.max-concurrent | 2 | Admitted investigations |
| opsirra.investigation.max-agents-per-run | 3 | Active agent tasks in one investigation |
| opsirra.investigation.max-agents-global | 4 | Active agent tasks across the Core process |

All three settings must be positive. The lowest applicable limit governs. Admission and worker reservations share one lock. No executor queue is used. A full or closing engine rejects the caller with InvestigationEngine.Busy before any database mutation. Only admitted plans keep pending steps. One virtual thread is created per reserved execution. While siblings are running the coordinator waits for their slots. When no sibling can progress and capacity remains unavailable for 250 ms, undispatched members receive BUSY. Earlier absolute deadlines take precedence. This wait never resets an agent budget.

### Isolation, deadlines and shutdown

The coordinator checks remaining deadlines, caller interruption, cancellation and shutdown on each polling pass, with a nominal 10 ms interval between passes. Database calls and JVM scheduling may delay the next pass. Workers also check their original deadlines before invocation and publication. The coordinator rechecks ownership at each stage and renews at one third of the lease while waiting and committing. On a claim conflict it cancels outstanding work. Fenced updates prevent a stale coordinator from replacing another owner's state.

- An agent exception becomes INTERNAL_ERROR. Invalid results and sibling collisions stay local to the affected attempt. Independent steps continue. Planning and execution failures are reduced in declaration order.
- A single agent timeout or cancellation leaves its siblings running. Once that stage drains, dependent stages stop. Retained successful or partial work in that stage yields PARTIAL with the first issue. Otherwise the first cancellation or timeout determines the stop status. Ordinary failures retain the C.3 outcome rules.
- Investigation cancellation, caller interruption, shutdown or investigation deadline stops dispatch across the plan. Outstanding workers receive cooperative cancellation and interruption. Late results cannot enter history. The coordinator restores an interrupted caller's interrupt flag on exit.
- An uncooperative worker keeps both agent slots and its investigation admission until the task exits. A completed or cancelled coordinator never releases a worker's slot. This bounds stuck workers but cannot forcibly terminate Java code. Persistent saturation can require operator intervention.
- Spring closes the engine on shutdown. It stops admission, interrupts workers and waits up to five seconds for coordinators and workers to drain. Unfinished durable claims remain subject to explicit expired-lease recovery. These limits are local to a Core process.

### C.5 targeted verification

```sh
(cd backend && env -u OPSIRRA_AI_PROBE -u OPSIRRA_DATABASE_PROBE ./mvnw -o -Dtest=EvidenceSnapshotTest,AgentRegistryTest,InvestigationPersistenceTest,InvestigationContractsTest,ArchitectureTest test)
```

All 54 tests passed, including ten additional concurrency and lifecycle cases. The tests used synthetic agents and cached isolated PostgreSQL. Latches coordinated actual overlap, admission pressure, delayed worker exit, lease fencing, interruption and shutdown. The suite also verified original deadlines during capacity waits, deterministic stage order and sequential compatibility.
