#!/usr/bin/env python3
"""Tests for nginx_replace_proxy_pass."""
import unittest

from nginx_replace_proxy_pass import (
    ReplaceError,
    find_locations,
    plan_changes,
)

CONF = """
server {
    listen 80;
    server_name vpcfcrm.folidaymall.com fcrm.fosunholiday.com;

    # comment about /fyh_survey/
    location /fyh_survey/ {
        proxy_set_header Host $host;
        proxy_pass http://10.179.4.251:8091/;  # old backend
    }

    location /fcrm {
        proxy_pass http://10.179.5.149:9091/;
    }

    location = /health {
        return 200 ok;
    }

    location / {
        proxy_pass http://folidaymeb/;
    }
}

upstream folidaymeb {
    server 10.179.5.149:8080;
}
"""


def matched_spans(lines, path):
    return [b for b in find_locations(lines) if b[2] == path]


class FindLocationsTest(unittest.TestCase):
    def test_matches_exact_path(self):
        spans = matched_spans(CONF.splitlines(), "/fyh_survey/")
        self.assertEqual(len(spans), 1)
        start, end, path, mod = spans[0]
        self.assertEqual(path, "/fyh_survey/")
        self.assertEqual(mod, "")
        self.assertIn("proxy_pass http://10.179.4.251:8091/", "\n".join(CONF.splitlines()[start:end]))

    def test_handles_oneline_block_and_modifier(self):
        lines = CONF.splitlines() + ["    location = /ping { return 200; }", "}"]
        exact = [s for s in find_locations(lines) if s[3] == "=" and s[2] == "/ping"]
        self.assertTrue(exact)


class PlanChangesTest(unittest.TestCase):
    def test_direct_replace_keeps_uri_and_port(self):
        lines = CONF.splitlines()
        changes = plan_changes(lines, matched_spans(lines, "/fyh_survey/"), "10.179.5.147", "8091", None, None)
        self.assertEqual(len(changes), 1)
        _i, old, new = changes[0]
        self.assertIn("http://10.179.4.251:8091/", old)
        self.assertIn("http://10.179.5.147:8091/", new)
        self.assertIn("http://10.179.5.147:8091/;", new)  # trailing URI and semicolon preserved
        self.assertNotIn("$host", new)  # other directives untouched

    def test_keeps_old_port_when_new_port_omitted(self):
        lines = CONF.splitlines()
        changes = plan_changes(lines, matched_spans(lines, "/fyh_survey/"), "10.179.5.147", None, None, None)
        self.assertIn("http://10.179.5.147:8091/", changes[0][2])

    def test_expect_mismatch_aborts(self):
        lines = CONF.splitlines()
        with self.assertRaisesRegex(ReplaceError, "expect-host"):
            plan_changes(lines, matched_spans(lines, "/fyh_survey/"), "10.179.5.147", "8091", "10.0.0.1", None)

    def test_upstream_name_is_rejected(self):
        lines = CONF.splitlines()
        with self.assertRaisesRegex(ReplaceError, "upstream"):
            plan_changes(lines, matched_spans(lines, "/"), "10.179.5.147", "8080", None, None)

    def test_variable_host_is_rejected(self):
        conf = "server {\n    location /x/ {\n        set $b 1.2.3.4;\n        proxy_pass http://$b:80/;\n    }\n}"
        lines = conf.splitlines()
        with self.assertRaisesRegex(ReplaceError, "变量"):
            plan_changes(lines, matched_spans(lines, "/x/"), "5.6.7.8", "80", None, None)

    def test_no_proxy_pass_in_block(self):
        lines = CONF.splitlines()
        self.assertEqual(plan_changes(lines, matched_spans(lines, "/health"), "10.179.5.147", "80", None, None), [])


if __name__ == "__main__":
    unittest.main()
