#!/usr/bin/env bash
# Operator-run stages only. Run from repository root on the existing Docker host.
set -euo pipefail
umask 077
export OPSIRRA_AI_GID="$(getent group opsirra-ai | cut -d: -f3)"
test -S /run/opsirra-ai/ollama.sock
test "$(stat -c %g /run/opsirra-ai/ollama.sock)" = "$OPSIRRA_AI_GID"
export OPSIRRA_AI_ENABLED=true OPSIRRA_AI_PROBE=false
base=(docker compose --env-file deployment/.env -f deployment/docker-compose.yml -f deployment/docker-compose.ai.yml)
stack=("${base[@]}" -f deployment/docker-compose.database.yml)
space() {
    # Keep at least 7 GiB free plus 4 GiB headroom for this small deployment.
    for path in / "$(docker info --format '{{.DockerRootDir}}')"; do
        test "$(df -B1 --output=avail "$path" | tail -1)" -ge 11811160064
    done
}
ready() {
    for attempt in {1..60}; do
        if curl -fsS --max-time 2 http://127.0.0.1:8080/actuator/health 2>/dev/null | grep -q '"UP"'; then
            return 0
        fi
        sleep 2
    done
    echo "Core health check failed" >&2
    return 1
}
core() {
    space
    export OPSIRRA_DATABASE_ENABLED="$1" OPSIRRA_DATABASE_PROBE="$2"
    "${stack[@]}" up -d --pull never --no-build --no-deps --force-recreate core
    ready
}
case ${1:-} in
    prepare)
        space
        ready
        docker image inspect postgres:17-alpine mysql:8.4 >/dev/null
        docker network inspect $(docker network ls -q) | python3 -c '
import ipaddress as ip, json, sys, subprocess
reserved = ip.ip_network("10.237.86.0/28")
nets = [c.get("Subnet") for n in json.load(sys.stdin) for c in n["IPAM"].get("Config") or []]
nets.extend(r.get("dst") for r in json.loads(subprocess.check_output(["ip","-j","-4","route"])))
for n in nets:
    if n and n != "default" and reserved.overlaps(ip.ip_network(n, strict=False)):
        sys.exit("Probe subnet conflict: "+n)
'
        for vol in opsirra-core_probe_pg_data opsirra-core_probe_my_data; do
            if docker volume inspect "$vol" >/dev/null 2>&1; then echo "Existing fixture volume: $vol"; exit 1; fi
        done
        if docker image inspect opsirra-core:before-b6 >/dev/null 2>&1; then echo "Rollback tag exists"; exit 1; fi
        pgid=$(docker run --pull never --rm --network none --tmpfs /var/lib/postgresql/data --entrypoint id postgres:17-alpine -g postgres)
        mygid=$(docker run --pull never --rm --network none --tmpfs /var/lib/mysql --entrypoint id mysql:8.4 -g mysql)
        (cd backend && ./mvnw -o -DskipTests package)
        current=$("${base[@]}" ps -q core)
        docker tag "$(docker inspect -f '{{.Image}}' "$current")" opsirra-core:before-b6
        docker build --network=none --pull=false -t opsirra-core:database-b6 -f - backend/target <<'BUILD'
FROM opsirra-core:before-b6
COPY --chown=10001:10001 *.jar /app.jar
BUILD
        sudo bash deployment/database/prepare.sh "$pgid" "$mygid"
        space
        "${stack[@]}" up -d --pull never --no-build --no-deps --wait --wait-timeout 180 probe-pg probe-my
        ;;
    migrate)
        space
        test "$("${stack[@]}" ps --status running -q probe-pg probe-my | wc -l)" -eq 2
        mkdir -p -m 0700 "$HOME/.local/share/opsirra-backups"
        backup=$(mktemp "$HOME/.local/share/opsirra-backups/core-before-b6-XXXXXXXX.dump")
        echo "Core backup: $backup"
        "${base[@]}" exec -T db pg_dump -U opsirra -d opsirra -Fc > "$backup"
        "${base[@]}" exec -T db pg_restore -l < "$backup" >/dev/null
        space
        core false false
        "${base[@]}" exec -T db sh -ec 'PGPASSWORD="$CORE_APP_PASSWORD" exec psql -h 127.0.0.1 -U opsirra_app -d opsirra -X' < deployment/database/targets.sql
        ;;
    probe)
        core true true
        id=$("${stack[@]}" ps -q core)
        for attempt in {1..35}; do
            results=$(docker logs "$id" 2>&1 | grep 'DATABASE_PROBE provider=' || true)
            if [[ $results == *"passed=false"* ]]; then echo "$results"; exit 1; fi
            if [[ $results == *"provider=postgresql passed=true status=SUCCESS"* &&
                  $results == *"provider=mysql passed=true status=SUCCESS"* ]]; then
                echo "$results"
                exit 0
            fi
            sleep 1
        done
        echo "Missing probe evidence" >&2
        exit 1
        ;;
    disable)
        core false false
        "${stack[@]}" stop probe-pg probe-my
        ;;
    rollback)
        docker image inspect opsirra-core:before-b6 >/dev/null
        printf 'services:\n  core:\n    image: opsirra-core:before-b6\n' |
            "${base[@]}" -f - up -d --no-build --pull never --no-deps --force-recreate core
        ready
        "${stack[@]}" stop probe-pg probe-my
        ;;
    *) echo "Use prepare, migrate, probe, disable or rollback" >&2; exit 2 ;;
esac
