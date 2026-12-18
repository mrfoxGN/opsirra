"""Run only against the local Opsirra demo stacks from the repository root."""
import argparse
import json
import subprocess
import time
from urllib.request import Request, urlopen
import smoke

API = "/api/v1/"
HTTP = "HTTP_5XX_RATE"
UP = "SERVICE_AVAILABILITY"


def check(condition, message):
    if not condition:
        raise RuntimeError(message)


def compose(stack, *args):
    result = subprocess.run(["docker", "compose", "--env-file", stack + "/.env",
                             "-f", stack + "/docker-compose.yml", *args],
                            check=True, timeout=90, stdout=subprocess.PIPE, text=True)
    return result.stdout.splitlines()


def running(stack, service):
    check(service in compose(stack, "ps", "--services", "--status", "running"),
          service + " must already be running")


def put(path, body):
    request = Request(smoke.CORE + path, json.dumps(body).encode(),
                      {"Content-Type": "application/json"}, method="PUT")
    with urlopen(request, timeout=10) as response:
        return json.load(response)


def poll(label, probe, mode=None, seconds=210):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if mode:
            for _ in range(4):
                check(smoke.order(mode) == (500 if mode == "ERROR" else 200), "unexpected order response")
        result = probe()
        if result:
            print("PASS", label, flush=True)
            return result
        time.sleep(1)
    raise RuntimeError("timeout " + label)


def main(interrupt):
    for stack, name in [("deployment", "core"), ("lab", "order-service"), ("lab", "prometheus")]:
        running(stack, name)
    smoke.main()
    service = next(s for s in smoke.api(API+"services")
                   if s["name"] == "order-service" and s["environment"] == "lab")
    check(service["verification"] == "VERIFIED", "need VERIFIED order-service")
    path = API+"services/"+service["id"]+"/monitoring/rules"
    rules = {}
    for kind in (HTTP, UP):
        config = dict(type=kind, enabled=True, windowSeconds=30)
        old = next((r for r in smoke.api(path) if r["config"]["type"] == kind), None)
        if old:
            check(old["config"] == dict(config, severity="HIGH" if kind == HTTP else "CRITICAL",
                  openingThreshold=.20, recoveryThreshold=.05, minimumRequests=10, violations=2, recoveries=2),
                  "existing rule differs from smoke configuration")
        rule = old or smoke.api(path, config)
        rules[kind] = API+"monitoring/rules/"+rule["id"]

    def state(kind):
        return smoke.api(rules[kind]+"/state")

    def incidents(status=""):
        return smoke.api(API+"incidents?serviceId="+service["id"]+("&status="+status if status else ""))

    def active(kind):
        found = [i for i in incidents("OPEN") if i["scope"]["ruleType"] == kind]
        check(len(found) <= 1, "duplicate "+kind)
        return found[0] if found else None

    def history(item):
        return smoke.api(API+"incidents/"+item["id"]+"/history")

    def same(item):
        current = active(HTTP)
        check(current and current["id"] == item["id"], "lost open HTTP incident")
        return current

    def recovered(item):
        if active(HTTP):
            same(item)
            return False
        return [h["status"] for h in history(item)] == ["OPEN", "RESOLVED"]

    poll("healthy baseline", lambda: state(HTTP)["healthy"] >= 2 and state(UP)["healthy"] >= 2
         and not incidents("OPEN"), "NORMAL")
    baseline = [i["id"] for i in incidents()]
    check(smoke.order("ERROR") == 500, "expected transient failure")
    start = time.monotonic()
    before = state(HTTP)["evaluatedAt"]

    def transient():
        check([i["id"] for i in incidents()] == baseline, "incident during transient")
        current = state(HTTP)
        return time.monotonic()-start > 35 and current["evaluatedAt"] != before and current["healthy"] >= 2

    poll("transient tolerated", transient, "NORMAL")
    first = poll("sustained HTTP failure", lambda: active(HTTP), "ERROR")
    check(first["evidence"]["errorRate"] >= .2 and first["evidence"]["requestCount"] >= 10
          and first["evidence"]["providerId"] == service["metricsId"], "missing HTTP evidence")
    poll("same incident updated", lambda: same(first)["lastObservedAt"] != first["lastObservedAt"]
         and same(first)["observations"] > first["observations"], "ERROR")
    poll("automatic resolution", lambda: recovered(first), "NORMAL")
    second = poll("recurrence", lambda: active(HTTP), "ERROR")
    check(first["id"] != second["id"], "reused incident")

    if interrupt:
        running("deployment", "core")
        try:
            compose("deployment", "stop", "core")
        finally:
            compose("deployment", "start", "core")
        smoke.await_result("Core restarted", lambda: smoke.api("/actuator/health")["status"] == "UP")
        check(len(history(first)) == 2 and len(history(second)) == 1, "history lost")
        count = same(second)["observations"]
        poll("restart preserved open incident", lambda: same(second)["observations"] > count,
             "ERROR")
        running("lab", "prometheus")
        try:
            compose("lab", "stop", "prometheus")
            poll("provider unavailable", lambda: all(state(k)["reading"]["reason"] == "PROVIDER_FAILURE"
                 and state(k)["reading"]["outcome"] == "UNKNOWN" for k in rules))
            same(second)
            check(not active(UP), "false availability incident")
        finally:
            compose("lab", "start", "prometheus")
        poll("provider restored", lambda: state(UP)["healthy"] >= 2)
    poll("second resolution", lambda: recovered(second), "NORMAL")
    if interrupt:
        running("lab", "order-service")
        try:
            compose("lab", "stop", "order-service")
            outage = poll("availability failure", lambda: active(UP))
            check(outage["evidence"]["available"] == 0, "invalid outage")
        finally:
            compose("lab", "start", "order-service")
        poll("availability recovered", lambda: not active(UP) and history(outage)[-1]["status"] == "RESOLVED")
    smoke.main()
    print("PASS monitoring smoke", "including interruptions" if interrupt else "interruptions skipped")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--interrupt", action="store_true", help="restart Core and briefly stop lab services")
    main(parser.parse_args().interrupt)
