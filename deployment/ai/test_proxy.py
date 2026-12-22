"""Use private Unix sockets on both sides. No host service or TCP listener required."""
import asyncio
import json
import os
import tempfile
import unittest
from unittest.mock import patch

from aiohttp import ClientSession, UnixConnector, web

import proxy


def sample():
    return dict(model=proxy.MODEL, stream=False, format=proxy.SCHEMA, options=proxy.OPTIONS,
                messages=[dict(role="system", content="Classify"), dict(role="user", content="sample")])


class ProxyTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.enterContext(patch.object(proxy, "CORE_UID", os.getuid()))
        self.requests = []
        self.started = asyncio.Event()
        self.disconnected = asyncio.Event()
        self.mode = "ok"
        upstream = web.Application()
        upstream.router.add_post("/api/chat", self.ollama)
        for name, app in [("up", upstream), ("proxy", proxy.application())]:
            runner = web.AppRunner(app, handler_cancellation=True, access_log=None)
            await runner.setup()
            self.addAsyncCleanup(runner.cleanup)
            site = web.UnixSite(runner, folder.name + "/" + name)
            await site.start()
            if name == "up":
                self.upstream = site
        self.client = ClientSession(connector=UnixConnector(path=folder.name + "/proxy"))
        self.addAsyncCleanup(self.client.close)
        self.enterContext(patch.object(proxy, "ClientSession", lambda **kw:
            ClientSession(connector=UnixConnector(path=folder.name + "/up"), **kw)))

    async def ollama(self, request):
        self.requests.append((request.host, await request.json()))
        self.started.set()
        if self.mode == "redirect":
            return web.Response(status=307, headers={"Location": "/api/chat"})
        if self.mode == "large":
            return web.Response(body=b"x" * 65537, content_type="application/json")
        if self.mode == "slow":
            response = web.StreamResponse(headers={"Content-Type": "application/json"})
            await response.prepare(request)
            try:
                while True:
                    await response.write(b"x")
                    await asyncio.sleep(.01)
            finally:
                self.disconnected.set()
        return web.json_response({"done": True})

    async def post(self, data=None, route="/api/chat", **kwargs):
        if data is None:
            data = json.dumps(sample())
        async with self.client.post("http://localhost" + route, data=data,
                                    headers={"Content-Type": "application/json", **kwargs}) as r:
            await r.read()
            return r.status

    async def test_fixed_upstream(self):
        self.assertEqual(await self.post(), 200)
        self.assertEqual(self.requests, [("127.0.0.1:11434", sample())])

    async def test_upstream_outage_and_recovery(self):
        await self.upstream.stop()
        self.assertEqual(await self.post(), 502)
        self.assertFalse(self.requests)
        await self.upstream.start()
        self.assertEqual(await self.post(), 200)
        self.assertEqual(len(self.requests), 1)

    async def test_identity(self):
        with patch.object(proxy, "CORE_UID", os.getuid() + 1):
            self.assertEqual(await self.post(), 403)
        self.assertFalse(self.requests)

    async def test_policy(self):
        for fields in [dict(model="qwen2.5:0.5b"), dict(model="qwen2.5:3b"), dict(model="other:1"), dict(stream=True), dict(tools=[{}]),
                       dict(format={}), dict(options={}), dict(messages=[]),
                       dict(url="http://elsewhere"), dict(keep_alive=-1)]:
            self.assertEqual(await self.post(json.dumps(sample() | fields)), 400)
        for data in ["{", '{"model":"other",' + json.dumps(sample())[1:], "x" * 32769]:
            self.assertEqual(await self.post(data), 400)
        self.assertEqual(await self.post(route="/api/pull"), 404)
        self.assertEqual(await self.post(route="/api/chat?url=test"), 403)
        self.assertEqual(await self.post(**{"Content-Encoding": "gzip"}), 400)
        self.assertFalse(self.requests)

    async def test_only_reviewed_reasoning_schemas(self):
        self.assertEqual(len(proxy.REASONING), 9)
        for schema in proxy.REASONING[:7]:
            payload = sample() | {"format": schema}
            self.assertEqual(await self.post(json.dumps(payload)), 200)
            self.assertEqual(self.requests[-1][1], payload)
            for mutation in ({"additionalProperties": True}, {"additionalProperties": 0},
                             {"required": []}, {"$ref": "file:///tmp"}, {"properties": {}}):
                self.assertEqual(await self.post(json.dumps(payload | {"format": schema | mutation})), 400)
            self.assertEqual(await self.post(json.dumps(payload | {"tools": [{"name": "shell"}]})), 400)
        decision = json.loads(json.dumps(proxy.REASONING[0]))
        decision["properties"]["action"]["enum"].append("SQL")
        self.assertEqual(await self.post(json.dumps(sample() | {"format": decision})), 400)
        stage = json.loads(json.dumps(proxy.REASONING[5]))
        stage["properties"]["actions"]["items"]["enum"].append("SHELL")
        self.assertEqual(await self.post(json.dumps(sample() | {"format": stage})), 400)
        nested = json.loads(json.dumps(proxy.REASONING[2]))
        nested["properties"]["hypotheses"]["items"]["additionalProperties"] = True
        self.assertEqual(await self.post(json.dumps(sample() | {"format": nested})), 400)
        for index, field in ((6, "ranked"), (7, "priorities")):
            altered = json.loads(json.dumps(proxy.REASONING[index]))
            altered["properties"][field]["items"]["properties"]["command"] = {"type": "string"}
            self.assertEqual(await self.post(json.dumps(sample() | {"format": altered})), 400)
        altered = json.loads(json.dumps(proxy.REASONING[8]))
        altered["properties"]["verdict"]["enum"].append("REMEDIATION_SUCCEEDED")
        self.assertEqual(await self.post(json.dumps(sample() | {"format": altered})), 400)
        for schema in proxy.REASONING[7:]:
            self.assertEqual(await self.post(json.dumps(sample() | {"format": schema})), 400)
        self.assertEqual(len(self.requests), 7)

    def test_specialized_profiles_match_context_exactly(self):
        uid = "11111111-2222-3333-4444-555555555555"
        other = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        context = dict(phase="CollectionDecision", availableCollectors=["LOGS"], outcomes=[],
                       evidence=[], remaining=dict(rounds=3, callsAfterThis=7))

        def wire(fmt, scope=None):
            payload = sample()
            payload["format"] = fmt
            payload["messages"][1]["content"] = json.dumps(context if scope is None else scope)
            return json.dumps(payload).encode()

        initial = proxy._profile(context)
        self.assertEqual(proxy.validate(wire(initial))["format"], initial)
        for schema in (proxy.REASONING[5], initial | {"$ref": "https://invalid"},
                       initial | {"additionalProperties": 0}, initial | {"required": []}):
            with self.assertRaises(ValueError):
                proxy.validate(wire(schema))
        for mutation in ({"minItems": 0}, {"maxItems": 3}, {"uniqueItems": True},
                         {"items": {"type": "string", "enum": ["LOGS", "METRICS"]}},
                         {"items": {"$ref": "file:///etc/passwd"}}):
            bad = proxy._profile(context)
            bad["properties"]["actions"].update(mutation)
            with self.assertRaises(ValueError):
                proxy.validate(wire(bad))
        with self.assertRaises(ValueError):
            proxy.validate(wire(initial, context | {"outcomes": [{"collector": "logs"}]}))
        with self.assertRaises(ValueError):
            proxy.validate(wire(initial, context | {"remaining": {"rounds": 0, "callsAfterThis": 4}}))
        context.update(evidence=[dict(id=uid, source=other, key="error_ratio", value=0.3, unit="ratio")], outcomes=[{"collector": "metrics"}])
        for phase in ("CollectionDecision", "Analysis", "ActionPlan", "Review"):
            context["phase"] = phase
            if phase == "ActionPlan":
                context["analysis"] = dict(sufficiency="SUFFICIENT", ranked=[dict(
                    cause="HTTP_ERRORS", support=[uid], against=[], confidence="LOW")])
            if phase == "Review":
                context["advice"] = dict(priorities=[dict(cause="HTTP_ERRORS",
                    action="REVIEW_ERROR_RATE", evidenceIds=[uid],
                    benefit="REDUCE_ERRORS", risk="FALSE_POSITIVE", prerequisite="READ_ONLY_ACCESS",
                    verification="RECHECK_ERROR_RATE")])
            profile = proxy._profile(context)
            self.assertEqual(profile, proxy.validate(wire(profile))["format"])
            bad = json.loads(json.dumps(profile).replace(uid, other))
            with self.assertRaises(ValueError):
                proxy.validate(wire(bad))
            if phase == "ActionPlan":
                profile["properties"]["priorities"]["items"]["anyOf"][0]["properties"]["cause"]["enum"].append("LOCK_CONTENTION")
                with self.assertRaises(ValueError):
                    proxy.validate(wire(profile))
            if phase == "Review":
                profile["anyOf"][0]["properties"]["issues"]["maxItems"] = 5
                with self.assertRaises(ValueError):
                    proxy.validate(wire(profile))

    def test_analysis_branch_policy(self):
        context = dict(phase="Analysis", availableCollectors=["LOGS"], outcomes=[dict(collector="metrics")],
                       evidence=[dict(id=f"{i:08d}-aaaa-bbbb-cccc-ffffffffffff", source="one",
                                      key="error_ratio", value=0.2, unit="ratio") for i in range(16)],
                       remaining=dict(rounds=2, callsAfterThis=4))

        def validate(schema):
            payload = sample() | {"format": schema}
            payload["messages"][1]["content"] = json.dumps(context)
            return proxy.validate(json.dumps(payload).encode())["format"]

        profile = proxy._profile(context)
        self.assertEqual(profile, validate(profile))
        self.assertEqual(16, len(profile["$defs"]["id"]["enum"]))
        for branch, field, mutation in (
                (0, "ranked", {"minItems": 0}),
                (0, "request", {"maxItems": 1}),
                (1, "unknown", {"minItems": 0}),
                (1, "sufficiency", {"enum": ["INSUFFICIENT", "SUFFICIENT"]}),
                (2, "request", {"minItems": 0}),
                (2, "request", {"items": proxy._enum("DATABASE")}),
                (2, "unknown", {"minItems": 0})):
            bad = proxy._profile(context)
            bad["anyOf"][branch]["properties"][field].update(mutation)
            with self.assertRaises(ValueError):
                validate(bad)
        for ref in ("#/$defs/unapproved", "https://invalid.example/schema"):
            bad = proxy._profile(context)
            props = bad["$defs"]["candidate"]["anyOf"][0]["properties"]
            props["support"]["items"]["$ref"] = ref
            with self.assertRaises(ValueError):
                validate(bad)
        with self.assertRaises(ValueError):
            validate(profile | {"anyOf": profile["anyOf"] + [proxy.REASONING[6]]})
        context.update(availableCollectors=[], remaining=dict(rounds=0, callsAfterThis=0))
        with self.assertRaises(ValueError):
            validate(profile)
        self.assertEqual(2, len(validate(proxy._profile(context))["anyOf"]))

    def test_mixed_support_and_cross_cause_mutations(self):
        rows = [dict(id=f"{i:08d}-aaaa-bbbb-cccc-ffffffffffff", source="same",
                     key=key, value=1, unit="ratio" if key in ("error_ratio", "mysql.utilization") else "count") for i, key in enumerate(
                         ("error_ratio", "error_indicators", "timeout_indicators", "mysql.utilization"))]
        context = dict(phase="Analysis", availableCollectors=[], outcomes=[], evidence=rows,
                       remaining=dict(rounds=1, callsAfterThis=3))

        def validate(schema):
            payload = sample() | {"format": schema}
            payload["messages"][1]["content"] = json.dumps(context)
            return proxy.validate(json.dumps(payload).encode())["format"]

        profile = proxy._profile(context)
        variants = validate(profile)["$defs"]["candidate"]["anyOf"]
        self.assertEqual(4, len(variants))
        self.assertNotIn("HIGH", str(variants))
        variants[0]["properties"]["confidence"]["enum"].append("HIGH")
        with self.assertRaises(ValueError):
            validate(profile | {"$defs": profile["$defs"] | {"candidate": {"anyOf": variants}}})
        rows[1]["source"] = "second"
        profile = proxy._profile(context)
        self.assertIn("HIGH", str(validate(profile)))
        profile["$defs"]["HTTP_ERRORS"]["enum"].append(rows[2]["id"])
        with self.assertRaises(ValueError):
            validate(profile)
        context.update(phase="ActionPlan", analysis=dict(sufficiency="SUFFICIENT", ranked=[
            dict(cause="HTTP_ERRORS", support=[rows[0]["id"]], against=[], confidence="MEDIUM"),
            dict(cause="CONNECTION_PRESSURE", support=[rows[3]["id"]], against=[], confidence="LOW")]))
        profile = proxy._profile(context)
        self.assertEqual(profile, validate(profile))
        suggestions = profile["properties"]["priorities"]["items"]["anyOf"]
        suggestions[0]["properties"]["evidenceIds"] = suggestions[1]["properties"]["evidenceIds"]
        with self.assertRaises(ValueError):
            validate(profile)

    def test_review_recomputes_both_grounding_checks(self):
        uid = "00000000-aaaa-bbbb-cccc-ffffffffffff"
        other = "00000001-aaaa-bbbb-cccc-ffffffffffff"
        candidate = dict(cause="HTTP_ERRORS", support=[uid], against=[], confidence="MEDIUM")
        step = dict(cause="HTTP_ERRORS", action="REVIEW_ERROR_RATE", evidenceIds=[uid],
                    benefit="REDUCE_ERRORS", risk="FALSE_POSITIVE", prerequisite="READ_ONLY_ACCESS",
                    verification="RECHECK_ERROR_RATE")
        row = dict(id=uid, source=other, key="error_ratio", value=0.25, unit="ratio")
        context = dict(phase="Review", availableCollectors=[], outcomes=[],
                       remaining=dict(rounds=1, callsAfterThis=3), evidence=[row],
                       analysis=dict(sufficiency="SUFFICIENT", ranked=[candidate]),
                       advice=dict(priorities=[step]), grounding=dict(diagnosis=True, advice=True))
        accept = proxy._profile(context)

        def validate(schema):
            payload = sample() | {"format": schema}
            payload["messages"][1]["content"] = json.dumps(context)
            return proxy.validate(json.dumps(payload).encode())["format"]

        self.assertEqual(accept, validate(accept))
        for obj, key, value in ((candidate, "against", [uid]), (candidate, "confidence", "HIGH"),
                                (row, "value", 0), (row, "unit", "COUNTER.COUNT"),
                                (step, "action", "REVIEW_LOCKS"), (step, "evidenceIds", [other]),
                                (step, "benefit", "CLARIFY_CAUSE"), (step, "risk", "SERVICE_DISRUPTION"),
                                (step, "prerequisite", "VERIFIED_BACKUP"), (step, "verification", "RECHECK_DATABASE"),
                                (step, "command", "forged")):
            with self.subTest(key=key), patch.dict(obj, {key: value}), self.assertRaises(ValueError):
                validate(accept)
        row["value"] = 0
        context.pop("grounding")
        blocked = proxy._profile(context)
        self.assertNotIn("ACCEPT", str(validate(blocked)))
        with self.assertRaises(ValueError):
            validate(accept)
        row["supporting"] = ["HTTP_ERRORS"]
        with self.assertRaises(ValueError):
            validate(blocked)

    def test_opposition_is_cause_specific_and_cannot_be_widened(self):
        rows = [dict(id=f"{i:08d}-aaaa-bbbb-cccc-ffffffffffff", source="same", key=key,
                     value=value, unit="ratio") for i, (key, value) in enumerate(
                         (("error_ratio", 0.2), ("error_ratio", 0), ("availability_ratio", 1)))]
        context = dict(phase="Analysis", availableCollectors=[], outcomes=[], evidence=rows,
                       remaining=dict(rounds=1, callsAfterThis=3))
        profile = proxy._profile(context)
        against = profile["$defs"]["candidate"]["anyOf"][0]["properties"]["against"]
        self.assertEqual([rows[1]["id"]], against["items"]["enum"])
        for row in (rows[0], rows[2]):
            against["items"]["enum"] = [row["id"]]
            payload = sample() | {"format": profile}
            payload["messages"][1]["content"] = json.dumps(context)
            with self.assertRaises(ValueError):
                proxy.validate(json.dumps(payload).encode())

    def test_decision_policy_rejects_widened_actions_and_suppressed_opposition(self):
        first, second = ("00000000-aaaa-bbbb-cccc-ffffffffffff", "00000001-aaaa-bbbb-cccc-ffffffffffff")
        error = dict(id=first, source=first, key="error_ratio", unit="ratio", value=0.2)
        clean = dict(id=second, source=second, key="error_indicators", unit="count", value=0)
        h = dict(cause="HTTP_ERRORS", support=[first], against=[], confidence="MEDIUM")
        context = dict(phase="ActionPlan", availableCollectors=[], outcomes=[],
                       remaining=dict(rounds=1, callsAfterThis=3), evidence=[error],
                       analysis=dict(sufficiency="SUFFICIENT", ranked=[h]))

        def validate(schema):
            payload = sample() | {"format": schema}
            payload["messages"][1]["content"] = json.dumps(context)
            return proxy.validate(json.dumps(payload).encode())["format"]

        ordinary = proxy._profile(context)
        choices = ordinary["properties"]["priorities"]["items"]["anyOf"][0]["properties"]["action"]["enum"]
        self.assertEqual(["REVIEW_ERROR_RATE"], choices)
        choices.append("ESCALATE_TO_OPERATOR")
        context["allowEscalation"] = True
        with self.assertRaises(ValueError):
            validate(ordinary)
        context["evidence"].append(clean)
        with self.assertRaises(ValueError):
            proxy._profile(context)
        h["against"] = [second]
        self.assertNotIn("ESCALATE_TO_OPERATOR", str(validate(proxy._profile(context))))
        context["phase"] = "Analysis"
        for key, mutation in (("against", {"minItems": 0}), ("support", {"uniqueItems": False})):
            schema = proxy._profile(context)
            schema["$defs"]["candidate"]["anyOf"][0]["properties"][key].update(mutation)
            with self.assertRaises(ValueError):
                validate(schema)

    def test_observed_partial_http_counts_support_errors_without_opposing_zero(self):
        observed = dict(id="00000000-aaaa-bbbb-cccc-ffffffffffff", source="metrics",
                        key="observed_http_5xx_count", unit="count", value=14, sampleSize=37)
        zero = dict(id="00000001-aaaa-bbbb-cccc-ffffffffffff", source="metrics",
                    key="observed_http_5xx_count", unit="count", value=0, sampleSize=37)
        complete = dict(id="00000002-aaaa-bbbb-cccc-ffffffffffff", source="metrics",
                        key="http_5xx_count", unit="count", value=0, sampleSize=10)
        context = dict(phase="Analysis", availableCollectors=[], outcomes=[], evidence=[observed],
                       remaining=dict(rounds=1, callsAfterThis=3))
        profile = proxy._profile(context)
        support = profile["$defs"]["candidate"]["anyOf"][0]["properties"]["support"]["items"]["enum"]
        self.assertEqual([observed["id"]], support)
        self.assertEqual("supporting", proxy._relation("HTTP_ERRORS", observed))
        self.assertIsNone(proxy._relation("HTTP_ERRORS", zero))
        self.assertEqual("opposing", proxy._relation("HTTP_ERRORS", complete))
        observed["supporting"] = ["HTTP_ERRORS"]
        payload = sample() | {"format": profile, "messages": [
            dict(role="system", content="Classify"),
            dict(role="user", content=json.dumps(context))]}
        self.assertEqual(profile, proxy.validate(json.dumps(payload).encode())["format"])
        zero["supporting"] = ["HTTP_ERRORS"]
        context["evidence"] = [zero]
        with self.assertRaises(ValueError):
            proxy._profile(context)

    def test_profile_bounds_and_uuid_policy(self):
        uid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        context = dict(phase="Analysis", availableCollectors=[], outcomes=[], evidence=[dict(id=uid)],
                       remaining=dict(rounds=2, callsAfterThis=4))
        profile = proxy._profile(context)

        def reject(schema, **changes):
            payload = sample() | {"format": schema}
            payload["messages"][1]["content"] = json.dumps(context | changes)
            with self.assertRaises(ValueError):
                proxy.validate(json.dumps(payload).encode())

        for value in [uid.upper(), uid.replace("-", ""), "incident", "https://invalid", 1, None]:
            reject(profile, evidence=[dict(id=value)])
        reject(profile, phase="Custom")
        reject(profile, availableCollectors=["SHELL"])
        reject(profile, evidence=[dict(id=uid)]*2)
        reject(profile, evidence=[dict(id=f"{i:08d}-aaaa-bbbb-cccc-ffffffffffff") for i in range(17)])
        reject(profile | {"description": "x"*8200})
        reject(profile | {"enum": list(range(17))})
        nested = {}
        for _ in range(14):
            nested = {"items": nested}
        reject(nested)

    async def test_redirect_and_limit(self):
        self.mode = "redirect"
        self.assertEqual(await self.post(), 502)
        self.mode = "large"
        self.assertEqual(await self.post(), 413)
        self.assertEqual(len(self.requests), 2)

    async def test_deadline_includes_drip_feed(self):
        self.mode = "slow"
        with patch.object(proxy, "DEADLINE", .15):
            self.assertEqual(await asyncio.wait_for(self.post(), 1), 504)
        await asyncio.wait_for(self.disconnected.wait(), 1)
        self.mode = "ok"
        self.assertEqual(await self.post(), 200)

    async def test_cancel_busy_and_recover(self):
        self.mode = "slow"
        first = asyncio.create_task(self.post())
        await asyncio.wait_for(self.started.wait(), 1)
        self.assertEqual(await self.post(), 429)
        first.cancel()
        with self.assertRaises(asyncio.CancelledError):
            await first
        await asyncio.wait_for(self.disconnected.wait(), 1)
        self.mode = "ok"
        self.assertEqual(await self.post(), 200)
        self.assertEqual(len(self.requests), 2)

    def test_requires_socket_activation(self):
        with patch.dict(os.environ, {}, clear=True), self.assertRaises(RuntimeError):
            proxy.activated_socket()
