# Phase 03-A.1 · Deployment evidence

Ubuntu demo, 2026-12-20 UTC. Base revision 7c93f00 plus the uncommitted
Phase 03-A.1 working tree. The [operator runbook](../PHASE_03_A_1_DOCKER_OLLAMA.md)
covers first installation, Core-only deployment, restart, SSD recovery and rollback.

## Identity and isolation

- Saved the running image as `opsirra-core-core:phase-03a-rollback`
  (`08262096e636f6d9a97223690d74f60b0b2e22d08f87a342f0fb4409823ed6d8`).
  Rebuilt Core alone with Compose --no-deps. New image
  `5c038696f9a419bff137e97a1e9d3fd2c253a4ea5692eeaf5079b5d3c88064f3`.
- Installed proxy.py and repository SHA-256 both
  `64ec110a4644b84abe9c7c461c945442f73c5f3edc0de971b9c35894da2ffeb4`.
  Socket enabled, active, root:opsirra-ai 0660 in a root-owned 0711 directory.
  Core ran as 10001 with supplementary GID 983 resolved from getent on this host.
  Docker reported RW=false for the socket directory.
- A regular host user without group membership received errno 13.
  A disposable, network-disabled client with socket group access and UID 10002
  reached the installed proxy and received HTTP 403 on POST /api/chat.
- Activated service PID 131699 ran as dynamic UID 62299 at inspection.
  /proc reported empty effective and bounding capabilities, NoNewPrivs 1,
  seccomp mode 2 and 19 filters. systemd reported strict filesystem protection,
  private devices, AF_INET and AF_UNIX only, SocketBindDeny=any,
  IPAddressDeny=any with 127.0.0.1/32 allowed, 128 MiB and eight tasks.
  systemd-analyze security rated the unit 3.4 OK. These are unit and process
  observations. No independent firewall ruleset or exhaustive sandbox audit
  was performed.

## Deployed application

At 16:46:35 UTC the actual Spring Boot process (PID 1) logged
`FOUNDATION_PROBE passed=true status=SUCCESS transport=unix elapsedMs=1087`.
Ollama showed qwen2.5:0.5b, a8b0c5157701, 481 MB, 4096 context and 100% GPU.
The fixed sample requires HEALTHY, the demo evidence ID, a bounded summary
and provider identity. This is transport evidence for one synthetic task.

A separate curl request from deployed Core uploaded 674 bytes and timed out
after 35 ms. A subsequent call after a 300 ms pause returned HTTP 200 in
193 ms. The isolated Java stall tests observed client disconnect at 494 ms
before headers and 485 ms mid-body with a 500 ms budget. The asynchronous
proxy test observed upstream disconnect and admission recovery. These checks
cannot establish when the model server stops GPU work.

## Validation scope

Backend clean verify passed 51 tests with zero failures, errors or skips.
Both lab builds passed with no test sources. Explicit HTTP LiveProbeIT passed
in 4660 ms. All eight Python proxy tests passed including a stopped and
restarted Unix upstream. No production traffic was used.

Phase 01 initially waited for Loki labels after the lab had been idle.
Fresh order traffic restored the labels. The live script then passed with
both registered mappings VERIFIED. A temporary Compose override mounted
an empty private directory at the socket path for Core only. At 16:51:13
the startup probe returned UNAVAILABLE in 159 ms while health was UP.

The full Phase 01 smoke and Phase 02 monitoring smoke with --interrupt
passed while the socket was masked. The restart probe also returned
UNAVAILABLE in 196 ms. Monitoring tolerated a transient, opened and
updated a sustained incident, resolved it, preserved its recurrence
across Core restart and recovered from Prometheus and order-service
interruptions. The closing telemetry smoke passed.

For the separate provider failure test a temporary instance of the installed
Python handler served that private mount. Its test-only upstream pointed at
a reserved non-listening loopback port to cause a real connection refusal.
Core's startup request received HTTP 502 at 17:01:42, returned UNAVAILABLE
in 231 ms and health stayed UP. Both rule evaluation timestamps advanced
from 17:01:25 to 17:01:55. No stop of native Ollama was observed. This
tests the connection failure through deployed Core without claiming a
native service stop or restart. The installed proxy was never reconfigured.

At 17:02:35 after restoring the actual socket, deployed Core logged
`FOUNDATION_PROBE passed=true status=SUCCESS transport=unix elapsedMs=6829`.
Ollama again showed 100% GPU. Core was then recreated with the same image,
AI enabled, Unix selected and the probe disabled. The final logs had zero
probe lines. The local ignored deployment/.env (0600) holds the resolved
group ID and flags. The portable override still defaults to disabled.

## Preservation checks

| Inventory | Before | After |
|---|---:|---:|
| Running OPSIRRA containers | 8 | 8 |
| OPSIRRA volumes | 7 | 7 |
| Docker networks across host | 15 | 15 |
| Successful migration versions | 4 | 4 |
| Data sources / services / rules | 2 / 2 / 2 | 2 / 2 / 2 |
| Incidents | 13 | 16 |
| History transitions | 26 | 32 |

All seven non-Core container IDs, volume names and creation times, and
network names and IDs matched. Core still joins only opsirra-core_private
and opsirra-demo. Before/after queries preserved every original source,
service, rule and incident ID and all original history row fingerprints.
The three new incidents resolved. This comparison covers application keys
and history, not a bytewise database backup. The lab receipt sequence
advanced from 6945 to 8453 during the smoke tests.

Final Core health UP. Native Ollama remained on 127.0.0.1:11434. Free
space measured 18 GiB internal and 195 GiB external. The rollback image
was verified by ID and retained. No image rollback or host reboot was run.

At 17:03:30 UTC under normal traffic the availability rule reported
HEALTHY / ALL_UP and the HTTP rule HEALTHY / LOW_RATE. Zero incidents
remained open. The last 36 normal requests advanced the receipt to 8489.

**Decision: PASS for the deployed integration and regression gates.**
The unavailable-provider test uses connection-refusal injection. A physical
stop/start of the native provider and effective firewall inspection remain
outside the observed evidence. No Phase 03-B work was performed.
