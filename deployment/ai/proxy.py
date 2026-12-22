"""Linux socket-activated, single-flight adapter for approved OPSIRRA inference schemas."""
import asyncio
import json
import logging
import os
import socket
import struct
from copy import deepcopy
from decimal import Decimal
from uuid import UUID

from aiohttp import ClientError, ClientSession, ClientTimeout, web

UPSTREAM = "http://127.0.0.1:11434/api/chat"
MODEL = "qwen2.5:7b"
SOCKET = "/run/opsirra-ai/ollama.sock"
CORE_UID = 10001
MAX_REQUEST = 32768
MAX_RESPONSE = 65536
DEADLINE = 29
OPTIONS = {"temperature": 0, "num_predict": 256, "num_ctx": 4096}
# Original FoundationProbe.Signal wire contract.
SCHEMA = {
    "$schema": "https://json-schema.org/draft/2020-12/schema",
    "type": "object",
    "properties": {
        "evidenceIds": {"type": "array", "items": {"type": "string"}},
        "signalType": {"type": "string", "enum": ["HEALTHY", "ERROR", "UNKNOWN"]},
        "summary": {"type": "string"},
    },
    "required": ["evidenceIds", "signalType", "summary"],
    "additionalProperties": False,
}


def _object(**properties):
    return {"type": "object", "properties": properties,
            "required": sorted(properties), "additionalProperties": False}


def _enum(*values):
    return {"type": "string", "enum": list(values)}


def _schema(**properties):
    return {"$schema": SCHEMA["$schema"], **_object(**properties)}


# Exact Spring AI BeanOutputConverter formats. Never forward a caller-owned schema.
_COLLECTORS = ("METRICS", "LOGS", "DATABASE")
_CAUSE = _enum("SERVICE_UNAVAILABLE", "HTTP_ERRORS", "DATABASE_UNAVAILABLE",
               "CONNECTION_PRESSURE", "LOCK_CONTENTION", "SLOW_OPERATIONS")

def _array(items):
    return {"type": "array", "items": items}


_IDS = _array({"type": "string"})
_GAP = _enum("AVAILABILITY", "ERROR_RATE", "LOG_INDICATORS", "DATABASE_HEALTH")
_RECOMMENDATION = _enum("REVIEW_SERVICE_HEALTH", "REVIEW_ERROR_RATE", "REVIEW_DATABASE_CAPACITY",
                        "REVIEW_LOCKS", "ESCALATE_TO_OPERATOR", "INSUFFICIENT_EVIDENCE")
REASONING = (
    _schema(action=_enum(*_COLLECTORS, "FINISH")),
    _schema(collector=_enum(*_COLLECTORS),
            gap=_GAP),
    _schema(assessment=_enum("HYPOTHESES", "INSUFFICIENT_EVIDENCE"),
            hypotheses={"type": "array", "items": _object(cause=_CAUSE, evidenceIds=_IDS)}),
    _schema(evidenceIds=_IDS, recommendation=_RECOMMENDATION),
    _schema(cause=_CAUSE, evidenceIds=_IDS,
            verdict=_enum("CONFIRMED", "REFUTED", "INCONCLUSIVE", "INSUFFICIENT_EVIDENCE")),
    _schema(actions=_array(_enum(*_COLLECTORS, "FINISH")), evidenceIds=_IDS),
    _schema(correlation=_IDS, ranked=_array(_object(
        against=_IDS, cause=_CAUSE, confidence=_enum("LOW", "MEDIUM", "HIGH"), support=_IDS)),
        request=_array(_enum(*_COLLECTORS)), sufficiency=_enum("SUFFICIENT", "NEED_MORE", "INSUFFICIENT"),
        unknown=_array(_GAP)),
    _schema(priorities=_array(_object(action=_RECOMMENDATION, cause=_CAUSE, evidenceIds=_IDS))),
    _schema(evidenceIds=_IDS, issues=_array(_enum("CONTRADICTION", "UNSUPPORTED_CLAIM", "UNSAFE_ADVICE",
                                                "MISSING_VERIFICATION", "INSUFFICIENT_EVIDENCE")),
            verdict=_enum("ACCEPT", "REJECT", "REVISE")),
)


def _canonical(schema):
    # JSON booleans must not compare equal to integer 0 or 1.
    return json.dumps(schema, sort_keys=True, separators=(",", ":"), allow_nan=False)


_APPROVED = {_canonical(schema): schema for schema in (SCHEMA, *REASONING[:7])}


def unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("duplicate field")
    return result


# Rebuild a reviewed template from the bounded context. Nothing from format is copied upstream.
_FAMILIES = dict(zip(("CollectionDecision", "Analysis", "ActionPlan", "Review"), REASONING[5:]))
# Pinned independently of the Java caller. Only these reviewed pairs can authorize a draft.
_REVIEWS = {
    "REVIEW_SERVICE_HEALTH": {
        "SERVICE_UNAVAILABLE": ("RESTORE_AVAILABILITY", "RECHECK_AVAILABILITY"),
        "SLOW_OPERATIONS": ("REDUCE_LATENCY", "RECHECK_DATABASE")},
    "REVIEW_ERROR_RATE": {"HTTP_ERRORS": ("REDUCE_ERRORS", "RECHECK_ERROR_RATE")},
    "REVIEW_DATABASE_CAPACITY": {
        "DATABASE_UNAVAILABLE": ("RESTORE_AVAILABILITY", "RECHECK_DATABASE"),
        "CONNECTION_PRESSURE": ("REDUCE_CONTENTION", "RECHECK_DATABASE")},
    "REVIEW_LOCKS": {"LOCK_CONTENTION": ("REDUCE_CONTENTION", "RECHECK_DATABASE")},
}
_ACTIONS = {**_REVIEWS, "ESCALATE_TO_OPERATOR": {
    cause: ("CLARIFY_CAUSE", check) for rules in _REVIEWS.values() for cause, (_, check) in rules.items()}}


def _eligible(candidate, rows, context):
    cause = candidate["cause"]
    actions = [action for action, rules in _REVIEWS.items() if cause in rules]
    refs = candidate["support"]
    if not refs or any(_relation(cause, rows[i]) != "supporting" for i in refs):
        return actions
    unopposed = not candidate["against"] and not any(
        _relation(cause, row) == "opposing" for row in rows.values())
    corroborated = candidate["confidence"] == "HIGH" and len({rows[i]["source"] for i in refs}) >= 2
    outage = cause == "SERVICE_UNAVAILABLE" and any(
        rows[i]["key"] == "availability_ratio" and rows[i]["value"] == 0 for i in refs)
    unsafe = False
    if "revision" in context:
        revision = context["revision"]
        if set(revision) != {"verdict", "issues", "evidenceIds"} or revision["verdict"] not in ("REJECT", "REVISE"):
            raise ValueError()
        issues = _subset(revision["issues"], _FAMILIES["Review"]["properties"]["issues"]["items"]["enum"])
        cited = _subset(_list(revision["evidenceIds"], 4), rows)
        if not issues or not cited:
            raise ValueError()
        unsafe = revision["verdict"] == "REJECT" and "UNSAFE_ADVICE" in issues and not set(refs).isdisjoint(cited)
    if unsafe or unopposed and (outage or corroborated):
        actions.append("ESCALATE_TO_OPERATOR")
    return actions


def _operational(step, hypothesis, rows, context):
    action, cause = step["action"], step["cause"]
    rule = _ACTIONS.get(action, {}).get(cause)
    if not rule or not hypothesis or action not in _eligible(hypothesis, rows, context):
        return False
    benefit, verification = rule
    if cause == "SLOW_OPERATIONS" and all(rows[i].get("key") == "timeout_indicators" for i in step["evidenceIds"]):
        verification = "RECHECK_LOGS"
    risk = ("DELAYED_RECOVERY" if hypothesis["confidence"] == "HIGH" and not hypothesis["against"]
            else "FALSE_POSITIVE")
    prerequisite = "OWNER_APPROVAL" if action == "ESCALATE_TO_OPERATOR" else "READ_ONLY_ACCESS"
    return step == dict(action=action, cause=cause, evidenceIds=step["evidenceIds"], benefit=benefit,
                        verification=verification, risk=risk, prerequisite=prerequisite)


def _list(value, maximum):
    if not isinstance(value, list) or len(value) > maximum:
        raise ValueError()
    return value


def _subset(value, options):
    values = _list(value, len(options))
    if any(not isinstance(x, str) or x not in options for x in values) or len(set(values)) != len(values):
        raise ValueError()
    return values


def _strings(values, minimum=0, maximum=4):
    item = _enum(*values) if values else {"type": "string"}
    return dict(_array(item), minItems=minimum if values else 0, maxItems=min(maximum, len(values)))


def _relation(cause, row):
    # Recompute from measurements. An absent or unrelated signal has no direction.
    value, key, unit = row.get("value"), row.get("key"), row.get("unit")
    if type(value) not in (int, Decimal, float) or "state" in row:
        return None
    if "sampleSize" in row and (type(row["sampleSize"]) not in (int, Decimal, float) or row["sampleSize"] <= 0):
        return None
    value = Decimal(str(value))
    if not value.is_finite() or value < 0:
        return None
    ratio = unit in ("ratio", "RATIO.FRACTION") and value <= 1
    count = unit in ("count", "GAUGE.COUNT") and value == value.to_integral_value()
    if cause == "SERVICE_UNAVAILABLE":
        if ratio and key == "availability_ratio":
            return "supporting" if value < 1 else "opposing"
        return "supporting" if count and key == "available_targets" and not value else None
    if cause == "CONNECTION_PRESSURE":
        if ratio and key in ("connections.utilization", "mysql.utilization"):
            return "supporting" if value >= Decimal("0.8") else "opposing"
        return None
    if cause == "HTTP_ERRORS" and count and key == "observed_http_5xx_count":
        return "supporting" if value > 0 else None
    keys = {
        "HTTP_ERRORS": ("http_5xx_count", "error_indicators"),
        "DATABASE_UNAVAILABLE": ("timeout_indicators", "connection_indicators"),
        "LOCK_CONTENTION": ("postgresql.locks.waiting_requests", "mysql.innodb_row_lock_current_waits"),
        "SLOW_OPERATIONS": ("transactions.over_30s", "timeout_indicators"),
    }
    if (count and key in keys[cause]) or (cause == "HTTP_ERRORS" and ratio and key == "error_ratio"):
        return "supporting" if value > 0 else "opposing"
    return None


def _grounding(context, rows):
    analysis = context["analysis"]
    ranked = _list(analysis["ranked"], 3)
    causes = _subset([item["cause"] for item in ranked], _CAUSE["enum"])
    sufficient = analysis["sufficiency"] == "SUFFICIENT"
    diagnosis = sufficient and bool(ranked)
    hypotheses = {}
    for cause, candidate in zip(causes, ranked):
        refs = _subset(_list(candidate["support"], 4), rows)
        against = _subset(_list(candidate["against"], 4), rows)
        confidence = candidate["confidence"]
        hypotheses[cause] = candidate
        opposing = sum(_relation(cause, row) == "opposing" for row in rows.values())
        if (not refs or set(refs).intersection(against) or len(against) < min(4, opposing)
                or any(_relation(cause, rows[i]) != "supporting" for i in refs)
                or any(_relation(cause, rows[i]) != "opposing" for i in against)
                or confidence not in ("LOW", "MEDIUM", "HIGH")
                or confidence == "HIGH" and (against or len({rows[i]["source"] for i in refs}) < 2)):
            diagnosis = False
    priorities = _list(context.get("advice", {}).get("priorities", []), 3)
    advice = sufficient and bool(priorities)
    actions = set()
    for step in priorities:
        cause, action = step["cause"], step["action"]
        refs = _subset(_list(step["evidenceIds"], 4), rows)
        candidate = hypotheses.get(cause)
        if (not refs or action in actions or not _operational(step, candidate, rows, context)
                or not set(refs).issubset(candidate["support"])):
            advice = False
        actions.add(action)
    expected = dict(diagnosis=diagnosis, advice=advice)
    flags = context.get("grounding")
    if flags is not None and (flags != expected or any(type(v) is not bool for v in flags.values())):
        raise ValueError()
    return expected


def _profile(context):
    phase = context["phase"]
    schema = deepcopy(_FAMILIES[phase])
    fields = schema["properties"]
    available = _subset(context["availableCollectors"], _COLLECTORS)
    outcomes = _list(context["outcomes"], 3)
    used = _subset([item["collector"].upper() for item in outcomes], _COLLECTORS)
    limits = context["remaining"]
    rounds, calls = limits["rounds"], limits["callsAfterThis"]
    if (type(rounds) is not int or not 0 <= rounds <= 3 or type(calls) is not int or not 0 <= calls < 8
            or set(used).intersection(available) or available and (not rounds or phase == "Analysis" and not calls)):
        raise ValueError()
    ids = []
    for row in _list(context["evidence"], 16):
        key = row["id"]
        if not isinstance(key, str) or len(key) != 36 or str(UUID(key)) != key or key in ids:
            raise ValueError()
        for direction in ("supporting", "opposing"):
            if direction in row and row[direction] != [
                    cause for cause in _CAUSE["enum"] if _relation(cause, row) == direction]:
                raise ValueError()
        ids.append(key)
    ids.sort()
    rows = {row["id"]: row for row in context["evidence"]}
    if phase == "CollectionDecision":
        if "analysis" in context:
            requested = _subset(context["analysis"]["request"], _COLLECTORS)
            if not set(available) <= set(requested):
                raise ValueError()
        finish = _strings(["FINISH"], 1)
        choices = _strings(available, 1)
        fields["actions"] = (finish if not available else {"anyOf": [choices, finish]}
                             if ids or outcomes else choices)
        fields["evidenceIds"] = _strings(ids)
    elif phase == "Analysis":
        result = {"$schema": schema.pop("$schema"), "anyOf": []}
        if ids:
            result["$defs"] = {"id": _enum(*ids)}

        def references(minimum):
            if not ids:
                return _strings([])
            return dict(_array({"$ref": "#/$defs/id"}), minItems=minimum, maxItems=min(4, len(ids)), uniqueItems=True)

        defs = result.setdefault("$defs", {})
        defs["empty"] = _strings([])

        def ref(name):
            return {"$ref": "#/$defs/" + name}

        template = fields["ranked"].pop("items")
        variants = []
        count = 0
        for cause in _CAUSE["enum"]:
            eligible = [row for row in context["evidence"] if _relation(cause, row) == "supporting"]
            if not eligible:
                continue
            count += 1
            support = sorted(row["id"] for row in eligible)
            opposing = [i for i in ids if _relation(cause, rows[i]) == "opposing"]
            sources = {row["source"] for row in eligible}
            allow_high = len(sources) >= 2 and not opposing
            if allow_high:
                defs[cause] = _enum(*support)
            for high in ([False, True] if allow_high else [False]):
                branch = deepcopy(template)
                branch["properties"].update(cause=_enum(cause),
                    confidence=_enum("HIGH") if high else _enum("LOW", "MEDIUM"),
                    support=dict(_strings(support, 2 if high else 1), uniqueItems=True),
                    against=ref("empty") if not opposing else
                        dict(_strings(opposing, min(4, len(opposing))), uniqueItems=True))
                if allow_high:
                    branch["properties"]["support"]["items"] = ref(cause)
                variants.append(branch)
        if variants:
            defs["candidate"] = {"anyOf": variants}
            fields["ranked"]["items"] = {"$ref": "#/$defs/candidate"}
        else:
            fields["ranked"]["items"] = {"type": "string"}
        if len(ids) >= 2:
            defs["correlation"] = {"anyOf": [ref("empty"), references(2)]}
        fields["correlation"] = ref("correlation" if len(ids) >= 2 else "empty")
        for outcome in ("SUFFICIENT", "INSUFFICIENT", "NEED_MORE"):
            sufficient = outcome == "SUFFICIENT"
            request = outcome == "NEED_MORE"
            if (sufficient and not count) or (request and not available):
                continue
            branch = deepcopy(schema)
            props = branch["properties"]
            props["sufficiency"] = _enum(outcome)
            insufficient = outcome == "INSUFFICIENT"
            props["ranked"].update(minItems=1 if sufficient else 0,
                                   maxItems=0 if insufficient else min(3, count), uniqueItems=True)
            if insufficient:
                props["correlation"] = ref("empty")
            collectors = ("METRICS", "METRICS", "LOGS", "DATABASE")
            gaps = [gap for gap, provider in zip(_GAP["enum"], collectors) if not request or provider in available]
            props["unknown"] = dict(_strings(gaps, 0 if sufficient else 1), uniqueItems=True)
            props["request"] = dict(_strings(available, 1), uniqueItems=True) if request else ref("empty")
            # Emit the discriminator first so grammar decoding commits before generating lists.
            branch["properties"] = {"sufficiency": props["sufficiency"], **props}
            result["anyOf"].append(branch)
        return result
    elif phase == "ActionPlan":
        if not _grounding(context, rows)["diagnosis"]:
            raise ValueError()
        priorities = fields["priorities"]
        template = priorities.pop("items")
        variants = []
        distinct = set()
        for candidate in context["analysis"]["ranked"]:
            cause, refs = candidate["cause"], candidate["support"]
            actions = _eligible(candidate, rows, context)
            distinct.update(actions)
            branch = deepcopy(template)
            branch["properties"].update(cause=_enum(cause), action=_enum(*actions),
                                        evidenceIds=_strings(sorted(refs), 1))
            variants.append(branch)
        priorities.update(minItems=1, maxItems=min(3, len(distinct)), items={"anyOf": variants})
    else:
        if not ids:
            raise ValueError()
        draft = schema.pop("$schema")
        fields["evidenceIds"] = _strings(ids, 1)
        accept = deepcopy(schema)
        accept["properties"]["verdict"] = _enum("ACCEPT")
        accept["properties"]["issues"].update(minItems=0, maxItems=0)
        fields["verdict"] = _enum("REJECT", "REVISE")
        fields["issues"].update(minItems=1, maxItems=5)
        if not all(_grounding(context, rows).values()):
            return {"$schema": draft, **schema}
        return {"$schema": draft, "anyOf": [accept, schema]}
    return schema


def _bounded(value, depth=0):
    if depth > 12:
        raise ValueError()
    if isinstance(value, dict):
        for item in value.values():
            _bounded(item, depth+1)
    if isinstance(value, list):
        for item in _list(value, 16):
            _bounded(item, depth+1)


def _approved_schema(candidate, content):
    _bounded(candidate)
    key = _canonical(candidate)
    if len(key) > 8192:
        raise ValueError()
    try:
        context = json.loads(content, object_pairs_hook=unique, parse_float=Decimal)
    except json.JSONDecodeError:
        context = None
    if not isinstance(context, dict) or "phase" not in context:
        return _APPROVED.get(key)
    try:
        expected = _profile(context)
    except (KeyError, TypeError, AttributeError, IndexError):
        raise ValueError() from None
    return expected if key == _canonical(expected) else None


def validate(raw):
    if not 0 < len(raw) <= MAX_REQUEST:
        raise ValueError()
    data = json.loads(raw.decode("utf-8"), object_pairs_hook=unique)
    if not isinstance(data, dict) or data.keys() - {"model", "stream", "format", "messages", "tools", "options"}:
        raise ValueError()
    if (data.get("model") != MODEL or data.get("stream") is not False
            or data.get("tools", []) != []
            or data.get("options") != OPTIONS or isinstance(data["options"]["temperature"], bool)):
        raise ValueError()
    messages = data.get("messages")
    if not isinstance(messages, list) or len(messages) != 2:
        raise ValueError()
    for role, msg in zip(("system", "user"), messages):
        if (not isinstance(msg, dict) or msg.keys() != {"role", "content"} or msg["role"] != role
                or not isinstance(msg["content"], str) or not msg["content"]):
            raise ValueError()
    if sum(len(m["content"].encode("utf-16-le")) for m in messages) > 2 * 8192:
        raise ValueError()
    schema = _approved_schema(data.get("format"), messages[1]["content"])
    if schema is None:
        raise ValueError()
    return {"model": MODEL, "stream": False, "format": schema, "messages": messages, "options": OPTIONS}


async def forward(payload):
    # A fresh session per admission prevents cookie, redirect and connection reuse.
    async with ClientSession(timeout=ClientTimeout(total=None, sock_connect=1),
                             trust_env=False, auto_decompress=False) as client:
        async with client.post(UPSTREAM, json=payload, allow_redirects=False,
                               headers={"Accept-Encoding": "identity"}) as response:
            if (response.status != 200 or response.content_type != "application/json"
                    or "Content-Encoding" in response.headers):
                return web.Response(status=502)
            body = bytearray()
            async for chunk in response.content.iter_chunked(8192):
                if len(body) + len(chunk) > MAX_RESPONSE:
                    return web.Response(status=413)
                body.extend(chunk)
            return web.Response(body=bytes(body), content_type="application/json")


def application():
    app = web.Application(client_max_size=MAX_REQUEST, handler_args={
        "auto_decompress": False, "lingering_time": 0, "keepalive_timeout": 3,
        "max_line_size": 1024, "max_field_size": 2048, "max_headers": 32,
    })
    slot = asyncio.Lock()

    async def chat(request):
        peer = request.transport.get_extra_info("socket")
        _, uid, _ = struct.unpack("3i", peer.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))
        if uid != CORE_UID or request.raw_path != "/api/chat":
            return web.Response(status=403)
        if (request.content_type != "application/json" or "Content-Encoding" in request.headers
                or "Transfer-Encoding" in request.headers or "Upgrade" in request.headers
                or not 0 < (request.content_length or 0) <= MAX_REQUEST):
            return web.Response(status=400)
        if slot.locked():
            return web.Response(status=429)
        async with slot:
            try:
                async with asyncio.timeout(2):
                    raw = await request.read()
                payload = validate(raw)
            except (ValueError, RecursionError, TimeoutError, OSError):
                return web.Response(status=400)
            try:
                # Wall-clock budget includes connect, headers and the entire streamed body.
                async with asyncio.timeout(DEADLINE):
                    return await forward(payload)
            except TimeoutError:
                return web.Response(status=504)
            except (ClientError, OSError):
                return web.Response(status=502)

    app.router.add_post("/api/chat", chat)
    return app


def activated_socket():
    if os.getenv("LISTEN_PID") != str(os.getpid()) or os.getenv("LISTEN_FDS") != "1":
        raise RuntimeError("Expected one systemd socket")
    sock = socket.socket(fileno=3)
    if (sock.family != socket.AF_UNIX or sock.type != socket.SOCK_STREAM
            or sock.getsockname() != SOCKET or not sock.getsockopt(socket.SOL_SOCKET, socket.SO_ACCEPTCONN)):
        raise RuntimeError("Unexpected socket")
    return sock


if __name__ == "__main__":
    # HTTP parser diagnostics can include untrusted request bytes.
    logging.getLogger("aiohttp.server").disabled = True
    web.run_app(application(), sock=activated_socket(), handler_cancellation=True,
                access_log=None, print=None, shutdown_timeout=3)
