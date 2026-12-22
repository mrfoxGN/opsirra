#!/usr/bin/env bash
# Host operator only. "check" is offline and never calls a mutating command.
set -euo pipefail
cd "$(dirname "$0")/../.."
[[ $# == 2 && $1 =~ ^(check|deploy|rollback)$ && $2 =~ ^[A-Za-z0-9._-]+$ ]] || {
  echo "Usage: bash deployment/ai/release.sh check|deploy|rollback RELEASE" >&2
  exit 2
}
action=$1
name=$2
release="$PWD/releases/$name"
[[ -d $release && -f $release/SHA256SUMS && -d $release/rollback ]] || {
  echo "Unknown release bundle: $name" >&2
  exit 2
}
# Pin each preserved bundle by the digest of its checksum manifest.
case $name in
  e11.3-c00024f) manifest=43d4b9eb014d1da149c3ad679a9cc39e2b5eabe9f763d96308e28f9a30e5f961 ;;
  e11.5-419c449) manifest=dadc7f0a3544a2d55295e32c8ec7b02ff3503a2a111da7127ff7d6b21e438088 ;;
  *) echo "Unpinned release bundle: $name" >&2; exit 2 ;;
esac
(
  cd "$release"
  echo "$manifest  SHA256SUMS" | sha256sum -c -
  sha256sum --strict -c SHA256SUMS
)
bundle_model() {
  awk '/OPSIRRA_AI_MODEL:/ { print $2; exit }' "$1/ai.yml"
}
candidate_model=$(bundle_model "$release")
rollback_model=$(bundle_model "$release/rollback")
[[ $candidate_model == qwen2.5:7b && $rollback_model == qwen2.5:7b ]] || {
  echo "Release and rollback must both use qwen2.5:7b" >&2
  exit 2
}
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
configure_core "$release/rollback" "$rollback_model"
configure_core "$release" "$candidate_model"
if [[ $action == check ]]; then exit 0; fi

# Run only in an approved maintenance window with a verified backup and no active runs.
bundle="$release"
if [[ $action == rollback ]]; then
  bundle="$release/rollback"
  configure_core "$bundle" "$rollback_model"
fi
proxy=/opt/opsirra-ai/proxy.py
unit=opsirra-ai-proxy
systemctl is-active --quiet "$unit.socket"
[[ $(stat -c '%u:%g:%a' /run/opsirra-ai/ollama.sock) == "0:$OPSIRRA_AI_GID:660" ]]
[[ $(docker image inspect opsirra-core:collectors-d --format '{{.Id}}') == sha256:21b4efce5a0249f4e269fd824bbbf133960102affd6bc0c6e01d65d39b8fc624 ]]
# Never start the database or upgrade an earlier schema.
"${compose[@]}" exec -T db psql -XAtq -v ON_ERROR_STOP=1 -U opsirra -d opsirra -c \
  "BEGIN READ ONLY; SELECT string_agg(version, ',' ORDER BY installed_rank) FROM flyway_schema_history WHERE success AND version IS NOT NULL; COMMIT;" | grep -qx '1,2,3,4,5,6,7'
cid=$("${compose[@]}" ps -q core)
[[ -n $cid ]]
live_jar=$(docker inspect "$cid" --format '{{range .Mounts}}{{if eq .Destination "/app.jar"}}{{.Source}}{{end}}{{end}}')
[[ -f $live_jar && -f $proxy ]]
live_jar_sum=$(sha256sum "$live_jar" | awk '{print $1}')
live_proxy_sum=$(sha256sum "$proxy" | awk '{print $1}')
rollback_jar_sum=$(sha256sum "$release/rollback/core.jar" | awk '{print $1}')
rollback_proxy_sum=$(sha256sum "$release/rollback/proxy.py" | awk '{print $1}')
candidate_jar_sum=$(sha256sum "$release/core.jar" | awk '{print $1}')
candidate_proxy_sum=$(sha256sum "$release/proxy.py" | awk '{print $1}')
if [[ $action == deploy ]]; then
  [[ $live_jar_sum == "$rollback_jar_sum" && $live_proxy_sum == "$rollback_proxy_sum" ]] || {
    echo "Deploy requires the currently mounted 7B JAR and installed proxy to match rollback" >&2
    exit 2
  }
  timeout 195 python3 -IB "$release/readiness.py" --warm
else
  [[ ( $live_jar_sum == "$candidate_jar_sum" && $live_proxy_sum == "$candidate_proxy_sum" )
     || ( $live_jar_sum == "$rollback_jar_sum" && $live_proxy_sum == "$rollback_proxy_sum" ) ]] || {
    echo "Rollback requires the live 7B pair to match the candidate or its rollback" >&2
    exit 2
  }
fi
sudo install -o root -g root -m 0644 "$bundle/proxy.py" "$proxy.next"
cmp "$bundle/proxy.py" "$proxy.next"
"${compose[@]}" stop core
sudo mv -T "$proxy.next" "$proxy"
sudo systemctl try-restart "$unit.service"
systemctl is-active --quiet "$unit.socket"
"${compose[@]}" up -d --no-build --pull never --no-deps --force-recreate core
curl -q --noproxy '*' -fsS --max-time 3 --retry 30 --retry-delay 2 --retry-connrefused --retry-all-errors http://127.0.0.1:8080/actuator/health
