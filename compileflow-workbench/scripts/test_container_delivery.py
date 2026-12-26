"""Regression coverage for container delivery diagnostics and the public API boundary."""

from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from threading import Thread
import unittest
from unittest.mock import Mock, patch


SCRIPT = Path(__file__).with_name("verify-container-delivery.py")
SPEC = importlib.util.spec_from_file_location("container_delivery", SCRIPT)
delivery = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(delivery)


class MavenBootstrapTest(unittest.TestCase):
    def bootstrap(self, message, succeed_after=None):
        script = SCRIPT.parents[1] / "docker" / "bootstrap-maven.sh"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, body in {
                "sleep": 'echo "$1" >> delays',
                "mvnw": """test "$1" = --version || exit 2
echo attempt >> attempts
if [ "$(wc -l < attempts)" -gt "$FAILURES" ]; then exit 0; fi
echo "$ERROR_MESSAGE" >&2
exit 7""",
            }.items():
                path = root / name
                path.write_text("#!/bin/sh\n" + body + "\n")
                path.chmod(0o700)
            env = dict(os.environ, PATH=directory + os.pathsep + os.environ["PATH"],
                       ERROR_MESSAGE=message, FAILURES=str(succeed_after or 10))
            (root / "delays").touch()
            result = subprocess.run(["sh", str(script)], cwd=directory, capture_output=True, env=env, text=True)
            self.assertIn(message, result.stderr)
            return (result.returncode, len((root / "attempts").read_text().splitlines()),
                    (root / "delays").read_text().splitlines())

    def test_rate_limited_wrapper_recovers_or_returns_the_last_error(self):
        error = "Server returned HTTP response code: 429 for URL: https://example.invalid/maven.zip"
        self.assertEqual(self.bootstrap(error, succeed_after=1), (0, 2, ["15"]))
        self.assertEqual(self.bootstrap(error), (7, 4, ["15", "45", "90"]))

    def test_checksum_failure_stops_immediately(self):
        self.assertEqual(self.bootstrap("Maven distribution checksum failed"), (7, 1, []))


class ContainerDeliveryDiagnosticsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="cf-container-diagnostics-")
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.log = self.directory / "command.log"
        self.secret = "disposable-test-credential"

    def child(self, tail):
        return [
            sys.executable, "-u", "-c",
            "import sys,time; "
            f"print('build-output {self.secret}', flush=True); "
            f"print('build-error {self.secret}', file=sys.stderr, flush=True); "
            + tail,
        ]

    def assert_redacted_output(self):
        self.assertTrue(self.log.is_file(), "Interrupted command output must remain available")
        output = self.log.read_text()
        self.assertIn("build-output [REDACTED]", output)
        self.assertIn("build-error [REDACTED]", output)
        self.assertNotIn(self.secret, output)

    def test_timeout_preserves_both_streams_redacts_credentials_and_reraises_timeout(self):
        command = self.child("time.sleep(30)")
        with self.assertRaises(subprocess.TimeoutExpired) as raised:
            delivery.run(command, dict(os.environ), self.directory, self.log,
                         (self.secret,), timeout=1)
        self.assertEqual(command, raised.exception.cmd)
        self.assertEqual(1, raised.exception.timeout)
        self.assert_redacted_output()

    def test_nonzero_exit_preserves_redacted_output_and_original_exit_diagnostic(self):
        with self.assertRaises(delivery.DeliveryError) as raised:
            delivery.run(self.child("sys.exit(7)"), dict(os.environ), self.directory,
                         self.log, (self.secret,))
        self.assertEqual("Command failed (exit 7). See command.log", str(raised.exception))
        self.assert_redacted_output()

    def test_failed_startup_names_stage_and_keeps_redacted_logs_even_when_cleanup_fails(self):
        def docker(command, **_kwargs):
            action = command[command.index("-f") + 2]
            if action == "config":
                model = {"name": command[command.index("--project-name") + 1],
                         "services": {"workbench": {}, "postgres": {}}}
                stdout, stderr = json.dumps(model), ""
            elif action == "up":
                self.assertEqual(["--wait-timeout", "180"], command[-2:])
                stdout, stderr = "", "build failed " + self.secret
            elif action == "logs":
                stdout, stderr = "service output " + self.secret, ""
            else:
                self.assertEqual("down", action)
                stdout, stderr = "", "cleanup failed"
            process = Mock(returncode=1 if action in ("up", "down") else 0)
            process.communicate.return_value = stdout, stderr
            return process

        with patch.object(delivery.subprocess, "Popen", side_effect=docker), \
                patch.object(sys, "stderr", new_callable=io.StringIO) as errors, \
                self.assertRaises(delivery.DeliveryError) as raised:
            delivery.verify_stack(delivery.STACKS[0], self.directory, self.directory, {}, (self.secret,), 180)
        self.assertEqual("docker compose up failed (exit 1). See all-in-one.log", str(raised.exception))
        self.assertIn("docker compose down failed (exit 1). See all-in-one.log", errors.getvalue())
        output = (self.directory / "all-in-one.log").read_text()
        self.assertIn("docker compose up\nbuild failed [REDACTED]", output)
        self.assertIn("docker compose logs\nservice output [REDACTED]", output)
        self.assertNotIn("--project-name", output)
        self.assertNotIn(self.secret, output + errors.getvalue())

    def test_compose_timeout_does_not_expose_command_arguments(self):
        timeout = subprocess.TimeoutExpired(["docker", "compose", self.secret], 60)
        with patch.object(delivery, "run", side_effect=timeout), self.assertRaises(delivery.DeliveryError) as raised:
            delivery.verify_stack(delivery.STACKS[1], self.directory, self.directory, {}, (), 180)
        self.assertEqual("docker compose config timed out after 60s. See split.log", str(raised.exception))

    def test_interruption_report_is_redacted_without_swallowing_system_exit(self):
        failure = SystemExit("Container verification interrupted " + self.secret)
        with patch.object(sys, "argv", [str(SCRIPT), "--output", str(self.directory)]), \
                patch.object(delivery.secrets, "token_hex", return_value=self.secret), \
                patch.object(delivery, "run", return_value="{}"), \
                patch.object(delivery, "verify_stack", side_effect=failure):
            with self.assertRaises(SystemExit) as raised:
                delivery.main()
        self.assertIs(failure, raised.exception)
        report = json.loads((self.directory / "result.json").read_text())
        self.assertEqual("failed", report["status"])
        self.assertIn("error", report, "Signal interruption must retain a failure reason")
        self.assertEqual("Container verification interrupted [REDACTED]", report["error"])
        self.assertNotIn(self.secret, json.dumps(report))


class ContainerDeliveryApiTest(unittest.TestCase):
    @contextmanager
    def serve(self, body, status=200, content_type="application/json"):
        requests = []

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                requests.append({
                    "path": self.path,
                    "headers": {key.lower(): value for key, value in self.headers.items()},
                })
                self.send_response(status)
                self.send_header("Content-Type", content_type)
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *_args):
                pass

        with HTTPServer(("127.0.0.1", 0), Handler) as server:
            thread = Thread(target=server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
            thread.start()
            try:
                yield f"http://127.0.0.1:{server.server_port}", requests
            finally:
                server.shutdown()
                thread.join(timeout=5)

    def test_public_api_reads_empty_database_without_host_credentials_or_proxy(self):
        payload = {"data": [], "total": 0, "page": 1, "pageSize": 1}
        with self.serve(json.dumps(payload).encode()) as (base_url, requests), \
                patch.dict(os.environ, {
                    "http_proxy": "http://127.0.0.1:1",
                    "COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_API_KEY": "host-secret",
                }):
            result = delivery.verify_process_api(base_url)
        self.assertEqual({
            "path": "/api/processes?page=1&pageSize=1", "status": 200,
            "page": 1, "pageSize": 1, "total": 0, "rowCount": 0,
        }, result)
        self.assertEqual(1, len(requests))
        self.assertEqual(result["path"], requests[0]["path"])
        for header in ("authorization", "cookie", "x-api-key"):
            self.assertNotIn(header, requests[0]["headers"])

    def test_public_api_accepts_a_summary_without_logging_business_fields(self):
        row = {
            "code": "smoke-process", "name": "private-name", "type": "TBBPM",
            "revision": "11111111-1111-4111-8111-111111111111", "tags": ["internal"],
            "createdAt": "2026-08-01T00:00:00Z", "updatedAt": "2026-08-01T00:00:00Z",
            "createdBy": "private-principal",
        }
        payload = {"data": [row], "total": 1, "page": 1, "pageSize": 1}
        with self.serve(json.dumps(payload).encode()) as (base_url, _requests):
            result = delivery.verify_process_api(base_url)
        self.assertEqual(1, result["rowCount"])
        self.assertEqual(1, result["total"])
        self.assertNotIn("private", json.dumps(result))

    def test_public_api_rejects_auth_failures_fallback_and_invalid_contracts(self):
        valid = {"data": [], "total": 0, "page": 1, "pageSize": 1}
        cases = [
            ("auth", 401, "application/json", b'{"detail":"private-error"}'),
            ("status", 201, "application/json", json.dumps(valid).encode()),
            ("spa", 200, "text/html", b"<!doctype html><title>private-error</title>"),
            ("invalid-json", 200, "application/json", b"private-error"),
            ("wrong-api", 200, "application/json", b'{"status":"UP"}'),
            ("boolean-total", 200, "application/json", json.dumps({**valid, "total": True}).encode()),
            ("fraction-total", 200, "application/json", json.dumps({**valid, "total": 0.5}).encode()),
            ("wrong-page", 200, "application/json", json.dumps({**valid, "page": 2}).encode()),
            ("missing-size", 200, "application/json", b'{"data":[],"total":0,"page":1}'),
            ("invalid-row", 200, "application/json",
             json.dumps({**valid, "data": [{"code": "private-error"}], "total": 1}).encode()),
        ]
        for name, status, content_type, body in cases:
            with self.subTest(name=name), self.serve(body, status, content_type) as (base_url, _requests):
                with self.assertRaises(delivery.DeliveryError) as raised:
                    delivery.verify_process_api(base_url)
                self.assertNotIn("private-error", str(raised.exception))

    def test_each_topology_checks_public_api_and_cleans_up_on_rejection(self):
        for stack in delivery.STACKS:
            calls = []

            def command(arguments, *_args, **_kwargs):
                calls.append(arguments)
                if "config" in arguments:
                    project = arguments[arguments.index("--project-name") + 1]
                    return json.dumps({
                        "name": project,
                        "services": {name: {} for name in (*stack[3], "postgres")},
                    })
                if "port" in arguments:
                    return "127.0.0.1:45678"
                if arguments[-2:] == ["id", "-u"]:
                    return "10001"
                if arguments[-1] == "--list-modules":
                    return "jdk.compiler@17"
                return ""

            with self.subTest(stack=stack[0]), tempfile.TemporaryDirectory() as temporary, \
                    patch.object(delivery, "run", side_effect=command), \
                    patch.object(delivery, "smoke", return_value=["/entry.js"]), \
                    patch.object(delivery, "verify_process_api", create=True,
                                 side_effect=delivery.DeliveryError("API rejected")) as probe:
                directory = Path(temporary)
                with self.assertRaisesRegex(delivery.DeliveryError, "API rejected"):
                    delivery.verify_stack(stack, directory, directory, {}, (), 1)
                probe.assert_called_once_with("http://127.0.0.1:45678")
                self.assertIn("logs", calls[-2])
                self.assertIn("down", calls[-1])
                self.assertIn("--volumes", calls[-1])


if __name__ == "__main__":
    unittest.main()
