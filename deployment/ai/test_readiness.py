import unittest
from unittest.mock import patch
import readiness
import proxy


class ReadinessTest(unittest.TestCase):
    def setUp(self):
        self.ss = self.enterContext(patch.object(readiness.subprocess, "check_output",
                                    return_value="LISTEN 0 4096 127.0.0.1:11434 *:*"))
        self.local = self.enterContext(patch.object(readiness, "local"))
        self.installed = dict(name=proxy.MODEL, digest=readiness.DIGEST)
        self.loaded = dict(self.installed, context_length=4096, expires_at="2099-01-01T00:00:00Z")

    def test_read_only_by_default(self):
        self.assertEqual(proxy.MODEL, "qwen2.5:7b")
        self.assertEqual(readiness.CONTEXT, proxy.OPTIONS["num_ctx"])
        self.local.side_effect = [{"models": [self.installed]}, {"models": [self.loaded]}]
        readiness.check(False)
        self.assertEqual([c.args for c in self.local.call_args_list], [("/api/tags",), ("/api/ps",)])

    def test_preload_only_after_pin_and_loopback_checks(self):
        self.local.side_effect = [{"models": [self.installed]},
                                  dict(model=proxy.MODEL, done=True, done_reason="load"),
                                  {"models": [self.loaded]}]
        readiness.check(True)
        self.assertEqual(self.local.call_args_list[1].args, ("/api/generate", {
            "model": "qwen2.5:7b", "stream": False, "keep_alive": "30m", "options": {"num_ctx": 4096}}))

    def test_invalid_listener_or_wrong_digest_never_warms(self):
        self.ss.return_value += "\nLISTEN 0 4096 [::]:11434 *:*"
        with self.assertRaises(ValueError):
            readiness.check(True)
        self.local.assert_not_called()
        self.ss.return_value = "LISTEN 0 4096 127.0.0.1:11434 *:*"
        self.local.return_value = {"models": [dict(self.installed, digest="different")]}
        with self.assertRaises(ValueError):
            readiness.check(True)
        self.local.assert_called_once_with("/api/tags")

    def test_cold_expired_mismatched_or_failed_load(self):
        for models in ([], [dict(self.loaded, context_length=8192)], [dict(self.loaded, digest="other")],
                       [dict(self.loaded, expires_at="2000-01-01T00:00:00Z")]):
            self.local.side_effect = [{"models": [self.installed]}, {"models": models}]
            with self.assertRaises(ValueError):
                readiness.check(False)
        self.local.side_effect = [{"models": [self.installed]}, dict(model=proxy.MODEL, done=False)]
        with self.assertRaises(ValueError):
            readiness.check(True)
