#!/usr/bin/env bash
# Host operator only. "check" is offline and never calls a mutating command.
set -euo pipefail
cd "$(dirname "$0")/../.."
[[ $# == 1 && $1 =~ ^(check|deploy|rollback)$ ]] || {
  echo "Usage: bash deployment/ai/release.sh check|deploy|rollback" >&2
  exit 2
}
release="$PWD/releases/e11.3-c00024f"
(
  cd "$release"
  echo "43d4b9eb014d1da149c3ad679a9cc39e2b5eabe9f763d96308e28f9a30e5f961  SHA256SUMS" | sha256sum -c -
  sha256sum --strict -c SHA256SUMS
)
OPSIRRA_AI_GID=$(getent group opsirra-ai | cut -d: -f3)
[[ $OPSIRRA_AI_GID =~ ^[0-9]+$ ]]
export OPSIRRA_AI_GID OPSIRRA_AI_ENABLED=true OPSIRRA_AI_PROBE=false
export OPSIRRA_INVESTIGATION_PROBE=false OPSIRRA_DATABASE_PROBE=false
export OPSIRRA_DATABASE_ENABLED=false OPSIRRA_REASONING_PROBE=false
configure_core() {
  export OPSIRRA_CORE_JAR="$1/core.jar"
  compose=(docker compose --env-file deployment/.env -f deployment/docker-compose.yml
    -f "$1/ai.yml" -f deployment/docker-compose.database.yml
    -f deployment/docker-compose.investigation.yml -f deployment/docker-compose.collectors.yml
    -f deployment/docker-compose.reasoning.yml)
  "${compose[@]}" config --format json | python3 -IB -c '
import json, os, sys
core = json.load(sys.stdin)["services"]["core"]
mounts = {v["target"]: v for v in core["volumes"]}
for name, source in (("/app.jar", os.environ["OPSIRRA_CORE_JAR"]), ("/run/opsirra-ai", "/run/opsirra-ai")):
    mount = mounts[name]
    if mount["source"] != source or not mount.get("read_only") or mount["type"] != "bind":
        sys.exit("Unexpected release mount")
env = core["environment"]
if (env["OPSIRRA_AI_MODEL"] != sys.argv[1] or env["OPSIRRA_AI_TRANSPORT"] != "unix"
        or env["OPSIRRA_AI_PROVIDER"] != "ollama" or env["OPSIRRA_AI_ENABLED"] != "true"
        or os.environ["OPSIRRA_AI_GID"] not in core["group_add"]
        or any(v != "false" for k,v in env.items() if k.endswith("_PROBE"))):
    sys.exit("Unexpected inference configuration")
print("Verified read-only mounts, disabled probes and Unix transport for", sys.argv[1])' "$2"
}
configure_core "$release/rollback" qwen2.5:0.5b
configure_core "$release" qwen2.5:7b
if [[ $1 == check ]]; then exit 0; fi

# Run only in an approved maintenance window with a verified backup and no active runs.
bundle="$release"
if [[ $1 == rollback ]]; then
  bundle="$release/rollback"
  configure_core "$bundle" qwen2.5:0.5b
fi
proxy=/opt/opsirra-ai/proxy.py
unit=opsirra-ai-proxy
systemctl is-active --quiet "$unit.socket"
[[ $(stat -c '%u:%g:%a' /run/opsirra-ai/ollama.sock) == "0:$OPSIRRA_AI_GID:660" ]]
[[ $(docker image inspect opsirra-core:collectors-d --format '{{.Id}}') == sha256:21b4efce5a0249f4e269fd824bbbf133960102affd6bc0c6e01d65d39b8fc624 ]]
# Never start the database or upgrade an earlier schema.
"${compose[@]}" exec -T db psql -XAtq -v ON_ERROR_STOP=1 -U opsirra -d opsirra -c \
  "BEGIN READ ONLY; SELECT string_agg(version, ',' ORDER BY installed_rank) FROM flyway_schema_history WHERE success AND version IS NOT NULL; COMMIT;" | grep -qx '1,2,3,4,5,6,7'
if [[ $1 == deploy ]]; then
  cmp "$release/rollback/proxy.py" "$proxy"
  timeout 195 python3 -IB "$release/readiness.py" --warm
else
  cmp -s "$release/proxy.py" "$proxy" || cmp "$release/rollback/proxy.py" "$proxy"
fi
sudo install -o root -g root -m 0644 "$bundle/proxy.py" "$proxy.next"
cmp "$bundle/proxy.py" "$proxy.next"
"${compose[@]}" stop core
sudo mv -T "$proxy.next" "$proxy"
sudo systemctl try-restart "$unit.service"
systemctl is-active --quiet "$unit.socket"
"${compose[@]}" up -d --no-build --pull never --no-deps --force-recreate core
curl -q --noproxy '*' -fsS --max-time 3 --retry 30 --retry-delay 2 --retry-connrefused http://127.0.0.1:8080/actuator/health
