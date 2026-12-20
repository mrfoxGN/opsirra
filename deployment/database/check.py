"""Offline smoke check. Never contacts the Docker daemon or loads operator credentials."""
import json
import os
from pathlib import Path
import subprocess
import tempfile

deployment = Path(__file__).resolve().parents[1]
env = dict(PATH=os.environ["PATH"], CORE_PASSWORD="dummy", CORE_APP_PASSWORD="dummy",
           CORE_MIGRATION_PASSWORD="dummy", OPSIRRA_AI_GID="12345", OPSIRRA_AI_ENABLED="true")
base = ["docker", "compose", "--env-file", "/dev/null", "-f", "docker-compose.yml",
        "-f", "docker-compose.ai.yml"]

def config(*extra):
    return json.loads(subprocess.check_output([*base, *extra, "config", "--format", "json"],
                                             cwd=deployment, env=env))

old = config()
new = config("-f", "docker-compose.database.yml")
assert old["services"]["db"] == new["services"]["db"]
core = new["services"]["core"]
previous = old["services"]["core"]
assert previous["environment"].items() <= core["environment"].items()
assert previous["group_add"] == core["group_add"]
assert all(v in core["volumes"] for v in previous["volumes"])
assert set(core["networks"]) == {"private", "integration", "pg_probe", "my_probe"}
assert all(core["environment"]["OPSIRRA_DATABASE_"+k] == "false" for k in ("ENABLED", "PROBE"))
assert all(v["read_only"] for v in core["volumes"])
for service, network in (("probe-pg","pg_probe"), ("probe-my","my_probe")):
    spec = new["services"][service]
    assert set(spec["networks"]) == {network} and new["networks"][network]["internal"]
    assert not spec.get("ports") and spec["pull_policy"] == "never"
    assert all(v["source"] != "core-data" for v in spec["volumes"])
with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)/"fixture"
    subprocess.run(["bash", deployment/"database/prepare.sh", "--test", root],
                   check=True, stderr=subprocess.PIPE)
    for item in (root/"core").iterdir():
        assert item.stat().st_mode & 0o777 == 0o440
    assert not any(p.suffix==".key" for p in (root/"core").iterdir())
    for engine, ref in (("pg","PG_PASSWORD"), ("my","MY_PASSWORD")):
        password = (root/"core"/ref).read_text().strip()
        assert len(password)==64 and password in (root/engine/"init.sql").read_text()
        assert password != (root/engine/"admin").read_text().strip()
    subprocess.run(["keytool","-list","-alias","mysql","-keystore",root/"core/MY_STORE",
                    "-storepass:file",root/"core/MY_STORE_PASSWORD"],check=True,stdout=subprocess.DEVNULL)
    assert subprocess.run(["bash",deployment/"database/prepare.sh","--test",root],
                          stderr=subprocess.PIPE).returncode != 0
print("PASS: offline Compose isolation, AI preservation, certificates, credentials and no overwrite")
