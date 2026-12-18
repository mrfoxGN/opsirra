"""Run against the two live Compose projects. No simulated observability responses."""
import json
import time
from datetime import datetime, timezone
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

CORE = "http://127.0.0.1:8080"
ORDERS = "http://127.0.0.1:8081/orders"


def api(path, body=None):
    data = None if body is None else json.dumps(body).encode()
    request = Request(CORE + path, data, {"Content-Type": "application/json"})
    with urlopen(request, timeout=55) as response:
        return json.load(response)


def await_result(label, probe):
    deadline = time.monotonic() + 150
    while time.monotonic() < deadline:
        try:
            result = probe()
            if result:
                print("PASS", label, flush=True)
                return result
            last = "condition unmet"
        except (URLError, TimeoutError, ConnectionError) as error:
            last = str(error)
        time.sleep(3)
    raise RuntimeError(f"{label} timed out ({last})")


def register(collection, config):
    path = "/api/v1/" + collection
    for row in api(path):
        if row["name"] == config["name"] and row.get("environment") == config.get("environment"):
            if not config.items() <= row.items():
                raise RuntimeError("Conflicting registration " + config["name"])
            return path + "/" + row["id"]
    return path + "/" + api(path, config)["id"]


def source(kind, endpoint):
    path = register("data-sources", dict(name="demo-" + kind, integrationType=kind, endpoint=endpoint))
    await_result(kind, lambda: api(path + "/test-connection", {})["connectionStatus"] == "CONNECTED")
    return path


def order(mode):
    try:
        with urlopen(Request(ORDERS + "?scenario=" + mode, method="POST"), timeout=7) as response:
            return response.status
    except HTTPError as error:
        return error.code


def now():
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


def main():
    await_result("Core", lambda: api("/actuator/health")["status"] == "UP")
    metrics = source("PROMETHEUS", "http://prometheus:9090")
    logs = source("LOKI", "http://loki:3100")
    apps = {"order-service", "payment-service"}
    await_result("both targets up", lambda: apps <= {
        row["service"] for row in api(metrics + "/targets")
        if row["health"] == "up" and row["environment"] == "lab"})
    await_result("order to payment", lambda: order("NORMAL") == 200)
    await_result("Loki service labels", lambda: {"service", "environment"} <= set(api(logs + "/labels")))
    services = {app: register("services", dict(name=app, environment="lab",
                metricsId=metrics.split("/")[-1], logsId=logs.split("/")[-1])) for app in apps}

    def counter(app, path, status):
        route = "/orders" if app == "order-service" else "/payments"
        samples = api(path + "/metrics?metric=http_server_requests_seconds_count")
        return sum(float(sample["value"]) for sample in samples
                   if sample["labels"].get("status") == status
                   and sample["labels"].get("uri") == route
                   and sample["labels"].get("service") == app
                   and sample["labels"].get("environment") == "lab"
                   and sample["serviceId"] == path.split("/")[-1]
                   and sample["sourceId"] == metrics.split("/")[-1])

    baseline = {}
    for app, path in services.items():
        await_result(app + " normal traffic", lambda: counter(app, path, "200") > 0)
        baseline[app] = counter(app, path, "500")
        print(app, "verification at registration", api(path)["verification"])
    start = now()
    for mode, expected in [("ERROR", 500), ("SLOW", 200), ("NORMAL", 200)]:
        before = time.monotonic()
        if order(mode) != expected or (mode == "SLOW" and time.monotonic() - before < 0.7):
            raise RuntimeError("Unexpected response for " + mode)
        print("PASS", mode, expected)

    for app, path in services.items():
        def window():
            return urlencode(dict(start=start, end=now()))

        marker = "Payment failed" if app == "order-service" else "Simulated payment failure"
        await_result(app + " HTTP 500 increase", lambda: counter(app, path, "500") > baseline[app])
        await_result(app + " historical up", lambda: any(
            s["value"] == "1" for s in api(path + "/metrics?metric=up&" + window())))
        await_result(app + " failure log", lambda: any(
            marker in entry["message"] and entry["sourceId"] == logs.split("/")[-1]
            and entry["serviceId"] == path.split("/")[-1]
            for entry in api(path + "/logs?" + window())))
        print(app, CORE + path)


if __name__ == "__main__":
    main()
