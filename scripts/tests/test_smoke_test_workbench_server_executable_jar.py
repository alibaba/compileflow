"""Exercise the executable-JAR smoke client's actual deployment wire contract."""

import contextlib
import io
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
                smoke.run_smoke_test(Path(directory) / "server.jar", "java", 1)
        return requests

    def test_uses_and_preserves_exact_decimal_string_revisions(self):
        for revision in ("1", "9007199254740993", "9223372036854775807"):
            with self.subTest(revision=revision):
                requests = self.run_client(revision)
                deployment = next(payload for url, payload, _ in requests if url.endswith("/api/deployments"))
                self.assertEqual("0", deployment["expectedRouteRevision"])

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
