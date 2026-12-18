# Connectivity and trust

The local bridge joins only Core, Prometheus and Loki. Each project requires its selected external network to exist before startup. The Core database uses a private network. Only payment and the lab database share the storage network. Prometheus scrapes both applications on the apps network. Alloy reads only two read-only log volumes and pushes over the logging network. No service mounts the Docker socket.

On the host, use 127.0.0.1 ports 8080 and 8081. In a container, loopback reaches that container. Docker DNS resolves prometheus and loki on the demo bridge at ports 9090 and 3100. These names are not host DNS records. Neither observability port is published. A host JVM needs reachable server URLs or separately configured host bindings. For a host JVM supply SPRING_DATASOURCE_URL, SPRING_DATASOURCE_USERNAME and SPRING_DATASOURCE_PASSWORD for a dedicated accessible PostgreSQL.

Core binds to loopback by default. Compose binds inside the container and publishes on host loopback. Bridge peers can still reach container ports. Use only trusted peers and a private development host. Lab Loki has authentication disabled. This setup does not establish multi-server isolation.

## Separate servers

Use the standalone outbound bridge and route it to company DNS over a private network or VPN. Allow only approved DNS and destination traffic through the host firewall. Use trusted internal DNS names, TLS certificates trusted by the JVM and read-only API credentials. Restrict inbound access at the observability gateway to Core's egress address. Verify routing, DNS, certificate chains, permissions and both probes from the actual deployment before accepting it.

Set DESTINATIONS to comma-separated exact type, URL and optional token reference combinations, without spaces or trailing slashes. For example,
`PROMETHEUS=https://metrics.corp.example|METRICS,LOKI=https://logs.corp.example`.
Pass OPSIRRA_TOKEN_METRICS to the Core process from a secret manager or an untracked Compose override under services.core.environment. A .env entry alone does not forward extra variables. Register the first source with
`{"name":"company","integrationType":"PROMETHEUS","endpoint":"https://metrics.corp.example","authenticationReference":"METRICS"}`.
Credentials require HTTPS. References are omitted from responses. Recreate Core when policy changes. Every fetch checks the exact policy, rejects redirects and caps response size at 4 MiB. The deployment administrator controls allowed hosts and their DNS. Apply network egress controls independently. No arbitrary PromQL, LogQL or raw credentials belong in the management API.

This version assumes single-tenant Loki and consistent service and environment labels. It has no user authorization, retention management or production ingress. Do not expose these development APIs publicly.
