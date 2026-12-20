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
        for fields in [dict(model="other:1"), dict(stream=True), dict(tools=[{}]),
                       dict(format={}), dict(options={}), dict(messages=[]),
                       dict(url="http://elsewhere"), dict(keep_alive=-1)]:
            self.assertEqual(await self.post(json.dumps(sample() | fields)), 400)
        for data in ["{", '{"model":"other",' + json.dumps(sample())[1:], "x" * 32769]:
            self.assertEqual(await self.post(data), 400)
        self.assertEqual(await self.post(route="/api/pull"), 404)
        self.assertEqual(await self.post(route="/api/chat?url=test"), 403)
        self.assertEqual(await self.post(**{"Content-Encoding": "gzip"}), 400)
        self.assertFalse(self.requests)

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
