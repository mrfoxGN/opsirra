#!/usr/bin/env bash
# Run manually as a regular user on the Docker host. No changes to Ollama.
set -euo pipefail
cd "$(dirname "$0")"
[[ $EUID -ne 0 && ( ${1:-} == --install || ${1:-} == --check ) ]] || {
  echo "Run as a regular user with --check or --install" >&2
  exit 2
}
umask 022
target=/opt/opsirra-ai
unit=opsirra-ai-proxy
units=/etc/systemd/system
check_space() {
  (( $(df --output=avail -B1 / | tail -1) >= 8000000000 )) || {
    echo "Need 8 GB free before staging" >&2
    exit 1
  }
}
check_space
systemd-analyze verify "$unit.socket" "$unit.service"
stage=$(mktemp -d /tmp/opsirra-ai.XXXXXXXX)
trap 'rm -rf -- "$stage"' EXIT
/usr/bin/python3 -m pip --isolated install --no-cache-dir --no-compile --only-binary=:all: \
  --require-hashes --ignore-installed --target "$stage" -r requirements.txt
install -m 0644 proxy.py "$stage/proxy.py"
PYTHONPATH="$stage" /usr/bin/python3 -BS -m unittest discover -s . -p test_proxy.py
# Match the interpreter flags and dependency layout used by the service.
printf 'import proxy\nproxy.application()\n' > "$stage/check.py"
/usr/bin/python3 -ESB "$stage/check.py"
rm "$stage/check.py"
du -sh "$stage"
check_space
if [[ $1 == --check ]]; then exit 0; fi
for file in "$target" "$units/$unit.socket" "$units/$unit.service" /run/opsirra-ai; do
  if [[ -e $file || -L $file ]]; then echo "Already exists: $file" >&2; exit 1; fi
done
if getent group opsirra-ai >/dev/null; then
  echo "Review existing group opsirra-ai before reusing it" >&2
  exit 1
fi
sudo groupadd --system opsirra-ai
sudo install -d -o root -g root -m 0755 "$target"
sudo cp -R --no-preserve=ownership "$stage/." "$target/"
sudo chmod -R u=rwX,go=rX "$target"
sudo install -o root -g root -m 0644 "$unit.socket" "$unit.service" "$units/"
sudo systemctl daemon-reload
sudo systemctl enable --now "$unit.socket"
systemctl is-active "$unit.socket"
stat -c '%U:%G %a %n' /run/opsirra-ai/ollama.sock
getent group opsirra-ai
