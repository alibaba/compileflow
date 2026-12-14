"""Exercise the executable-JAR smoke client's actual deployment wire contract."""

import contextlib
import hashlib
import io
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

from scripts import smoke_test_workbench_server_executable_jar as smoke


class ExecutableJarDeploymentWireTest(unittest.TestCase):
    def run_client(self, route_revision):
        requests = []
        draft_revision = "11111111-1111-4111-8111-111111111111"
        version = "release-1"

        def request(url, payload=None, headers=None):
            requests.append((url, payload, headers))
            if url.endswith("/api/processes"):
                return {"code": smoke.FLOW_CODE, "type": "TBBPM", "revision": draft_revision}
            if url.endswith("/publish"):
                return {"processCode": smoke.FLOW_CODE, "modelType": "TBBPM", "version": version}
            if url.endswith("/api/deployments"):
                return {
                    "processCode": smoke.FLOW_CODE, "version": version, "alias": "dev",
                    "status": "completed", "routeRevision": route_revision,
                }
            if url.endswith("/actuator/health"):
                return {"status": "UP"}
            self.fail(f"Unexpected request: {url}")
            raise AssertionError(f"Unexpected request: {url}")

        executed = {
            "success": True,
            "result": {"message": "NESTED-OK"},
            "routing": {
                "namespace": "default", "requestedAlias": "dev", "effectiveVersion": version,
                "alias": "dev", "routeRevision": route_revision,
            },
        }
        process = Mock()
        process.poll.return_value = 0
        with tempfile.TemporaryDirectory() as directory:
            fixture = Path(directory) / "flow.xml"
            fixture.write_text("<process/>", encoding="utf-8")
            with (
                patch.object(smoke, "FLOW_FIXTURE", fixture),
                patch.object(smoke, "reserve_port", return_value=12345),
                patch.object(smoke.subprocess, "Popen", return_value=process),
                patch.object(smoke, "wait_until_ready"),
                patch.object(smoke, "wait_until_executed", return_value=executed),
                patch.object(smoke, "request_json", side_effect=request),
                patch.dict(smoke.os.environ, {
                    "SPRING_DATASOURCE_URL": "fixture",
                    "SPRING_DATASOURCE_USERNAME": "fixture",
                    "SPRING_DATASOURCE_PASSWORD": "fixture",
                }),
                contextlib.redirect_stdout(io.StringIO()),
                contextlib.redirect_stderr(io.StringIO()),
            ):
                result = smoke.run_smoke_test(Path(directory) / "server.jar", "java", 1)
        return requests, result

    def test_uses_and_preserves_exact_decimal_string_revisions(self):
        for revision in ("1", "9007199254740993", "9223372036854775807"):
            with self.subTest(revision=revision):
                requests, result = self.run_client(revision)
                deployment = next(payload for url, payload, _ in requests if url.endswith("/api/deployments"))
                self.assertEqual("0", deployment["expectedRouteRevision"])
                self.assertEqual(revision, result["routeRevision"])
                self.assertEqual("release-1", result["version"])
                self.assertEqual("NESTED-OK", result["result"])

    def test_report_identifies_the_tested_jar_and_only_records_successful_execution(self):
        _, result = self.run_client("9007199254740993")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            java = root / "bin/java"
            java.parent.mkdir()
            java.touch(mode=0o755)
            (root / "release").write_text('JAVA_VERSION="25.0.1"\n', encoding="utf-8")
            jar = root / "server.jar"
            jar.write_bytes(b"test jar")
            report = root / "evidence/smoke.json"
            argv = ["smoke", "--java", str(java), "--jar", str(jar), "--report", str(report)]
            with (
                patch.dict(smoke.os.environ, {"GITHUB_SHA": "a" * 40}),
                patch.object(smoke.sys, "argv", argv + ["--expected-jdk", "21"]),
                patch.object(smoke, "run_smoke_test") as run,
                contextlib.redirect_stderr(io.StringIO()),
                contextlib.redirect_stdout(io.StringIO()),
            ):
                self.assertEqual(1, smoke.main())
                run.assert_not_called()
                self.assertFalse(report.exists())
                smoke.sys.argv[-1] = "25"
                run.side_effect = RuntimeError("deployment failed")
                self.assertEqual(1, smoke.main())
                self.assertFalse(report.exists())
                run.side_effect = None
                run.return_value = result
                self.assertEqual(0, smoke.main())
            self.assertEqual({
                "commit": "a" * 40,
                "javaVersion": "25.0.1",
                "jar": "server.jar",
                "jarSha256": hashlib.sha256(b"test jar").hexdigest(),
                **result,
            }, json.loads(report.read_text(encoding="utf-8")))

    def test_smoke_without_report_does_not_require_release_metadata(self):
        with (
            patch.object(smoke.sys, "argv", ["smoke"]),
            patch.object(smoke, "resolve_jar", return_value=Path("server.jar")),
            patch.object(smoke, "resolve_java", return_value="java"),
            patch.object(smoke, "java_version") as version,
            patch.object(smoke, "jar_sha256") as digest,
            patch.object(smoke, "run_smoke_test", return_value={"result": "NESTED-OK"}),
            contextlib.redirect_stdout(io.StringIO()),
        ):
            self.assertEqual(0, smoke.main())
            version.assert_not_called()
            digest.assert_not_called()

    def test_process_cleanup_reports_forced_kill_separately(self):
        process = Mock()
        process.poll.return_value = None
        process.wait.side_effect = [subprocess.TimeoutExpired("java", 15), -9]
        self.assertEqual({"action": "kill", "exitCode": -9}, smoke.stop_process(process))
        process.kill.assert_called_once()

    def test_rejects_numeric_noncanonical_and_out_of_range_revisions(self):
        for revision in (
            1, True, None, "", "0", "-1", "01", "+1", " 1 ", "1.0", "1e3", "1_000",
            "\u0661", "9223372036854775808",
        ):
            with self.subTest(revision=revision), self.assertRaisesRegex(
                RuntimeError, "Unexpected deployment response"
            ):
                self.run_client(revision)


if __name__ == "__main__":
    unittest.main()
