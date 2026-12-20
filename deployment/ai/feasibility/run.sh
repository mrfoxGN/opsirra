#!/usr/bin/env bash
set -euo pipefail
umask 022
cd "$(dirname "$0")/../../.."
d="$PWD/deployment/ai/feasibility"
tmp=$(mktemp -d /tmp/opsirra-probe.XXXXXXXX)
trap 'rm -rf -- "$tmp"' EXIT
mkdir -m 750 "$tmp/socket"
export PROBE_SOCKET="$tmp/socket/ollama.sock"
src=backend/src/main/java/com/opsirra/ai
cp "$src"/internal/*.java "$src"/*.java "$tmp/"
backend/mvnw -q -f backend/pom.xml dependency:build-classpath -Dmdep.outputFile="$tmp/cp"
export CLASSPATH="$tmp:$(cat "$tmp/cp")"
javac -proc:none -d "$tmp" "$tmp"/*.java "$d/SocketProbe.java"
python3 -B "$d/check.py" "$@"
