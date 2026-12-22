#!/usr/bin/env bash
set -euo pipefail
if [[ $# -lt 1 || $# -gt 2 || ( $# == 2 && $2 != --accept ) || ! $1 =~ ^qwen2\.5:(0\.5|3|7)b$ ]]; then
    echo "Usage: bash backend/benchmark-reasoning.sh qwen2.5:{0.5b|3b|7b} [--accept]" >&2
    exit 2
fi
model=$1
mode=report
if [[ $# == 2 ]]; then mode=accept; fi
OLLAMA_HOST=127.0.0.1:11434 ollama list | awk -v name="$model" '$1==name {found=1} END {exit !found}' ||
    { echo "Selected model must already be installed locally" >&2; exit 1; }
cd "$(dirname "$0")"
work=$(mktemp -d /tmp/opsirra-benchmark.XXXXXXXX)
trap 'rm -rf -- "$work"' EXIT
cp -R .mvn mvnw pom.xml src "$work/"
cd "$work"
./mvnw -o -Dtest=ReasoningBenchmarkIT,ReasoningBenchmarkTest -Dbenchmark.model="$model" -Dbenchmark.mode="$mode" test
if [[ $mode == accept ]]; then
    grep -q 'acceptance=true enforced=true' target/surefire-reports/TEST-com.opsirra.reasoning.ReasoningBenchmarkIT.xml ||
        { echo "Missing passing benchmark result" >&2; exit 1; }
fi
