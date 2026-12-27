"""A successful reactor exit alone is insufficient to certify the recovery cases."""

import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

from scripts import recovery_databases as providers, verify_durable_recovery as recovery


class TemporaryPostgresTest(unittest.TestCase):
    def test_initialization_uses_a_pipe_without_storing_credentials(self):
        for fail_init in (False, True):
            with self.subTest(fail_init=fail_init), TemporaryDirectory() as directory:
                tools = Path(directory)
                for program in ("initdb", "pg_ctl", "createdb"):
                    (tools / program).touch()
                roots = []

                def run(command, **kwargs):
                    if Path(command[0]).name == "initdb":
                        data = Path(command[command.index("-D") + 1])
                        roots.append(data.parent)
                        self.assertEqual([], list(data.parent.iterdir()))
                        self.assertIn("--auth=scram-sha-256", command)
                        self.assertIn("--pwfile=/dev/stdin", command)
                        self.assertEqual("ephemeral-credential\n", kwargs["input"])
                        self.assertTrue(kwargs["text"])
                        self.assertNotIn("ephemeral-credential", " ".join(map(str, command)))
                        self.assertNotIn("PGPASSWORD", kwargs["env"])
                        self.assertEqual("C", kwargs["env"]["LC_ALL"])
                        if fail_init:
                            raise subprocess.CalledProcessError(1, command)
                    return subprocess.CompletedProcess(command, 0)

                with patch.object(recovery, "postgres_bin", return_value=tools), \
                        patch.object(recovery.secrets, "token_urlsafe", return_value="ephemeral-credential"), \
                        patch.object(recovery.subprocess, "run", side_effect=run):
                    if fail_init:
                        with self.assertRaises(subprocess.CalledProcessError), recovery.temporary_postgres():
                            self.fail("failed initialization yielded settings")
                    else:
                        with recovery.temporary_postgres(contracts=True) as settings:
                            self.assertEqual(4, sum(key.endswith("URL") for key in settings))
                            self.assertEqual("ephemeral-credential", settings["SPRING_DATASOURCE_PASSWORD"])
                            self.assertEqual([], list(roots[0].iterdir()))
                self.assertEqual(1, len(roots))
                self.assertFalse(roots[0].exists())


class RecoveryEvidenceTest(unittest.TestCase):
    def setUp(self):
        printer = patch("builtins.print")
        self.printer = printer.start()
        self.addCleanup(printer.stop)
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        for (module, suite), methods in recovery.REQUIRED.items():
            name = "com.alibaba.compileflow.examples." + suite
            path = self.root / module / "target/surefire-reports" / f"TEST-{name}.xml"
            path.parent.mkdir(parents=True, exist_ok=True)
            report = ET.Element("testsuite", name=name, tests=str(len(methods)), skipped="0", errors="0", failures="0")
            ET.SubElement(ET.SubElement(report, "properties"), "property",
                          name="compileflow.recovery.proof", value="fresh")
            for method in sorted(methods):
                ET.SubElement(report, "testcase", classname=name, name=method)
            ET.ElementTree(report).write(path)
            if suite.endswith(".PublicationCrashRecoveryTest"):
                self.crash = path

    def test_requires_current_run_in_every_suite(self):
        self.assertEqual({suite: sorted(names) for (_, suite), names in recovery.REQUIRED.items()},
                         recovery.verify_reports(self.root, "fresh"))
        with self.assertRaises(SystemExit):
            recovery.verify_reports(self.root, "stale")
        self.crash.unlink()
        with self.assertRaises(SystemExit):
            recovery.verify_reports(self.root, "fresh")

    def test_skipped_crash_is_not_a_pass(self):
        report = ET.parse(self.crash)
        report.getroot().set("skipped", "1")
        ET.SubElement(report.find("testcase"), "skipped")
        report.write(self.crash)
        with self.assertRaises(SystemExit):
            recovery.verify_reports(self.root, "fresh")

    def test_substituted_crash_is_not_a_pass(self):
        report = ET.parse(self.crash)
        report.find("testcase").set("name", "someOtherTest")
        report.write(self.crash)
        with self.assertRaises(SystemExit):
            recovery.verify_reports(self.root, "fresh")

    def test_rejects_ambient_database_settings(self):
        settings = {"SPRING_DATASOURCE_URL": "disposable"}
        with patch.dict(recovery.os.environ, {"COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_URL": "ambient",
                        "SPRING_DATASOURCE_URL": "ambient", "SPRING_APPLICATION_JSON": "{}"}), \
                patch("sys.argv", ["verify"]), \
                patch.object(recovery, "temporary_postgres") as postgres, \
                patch.object(recovery, "verify_reports", return_value={"suite": ["test"]}), \
                patch.object(recovery.subprocess, "run") as run:
            postgres.return_value.__enter__.return_value = settings
            recovery.main()
            env = run.call_args.kwargs["env"]
            self.assertEqual("disposable", env["SPRING_DATASOURCE_URL"])
            self.assertNotIn("SPRING_APPLICATION_JSON", env)
            self.assertNotIn("COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_URL", env)

    def test_database_mode_releases_both_providers_after_maven_failure(self):
        with patch("sys.argv", ["verify", "--databases"]), \
                patch.object(providers, "database_contracts", return_value=({}, {})), \
                patch.object(providers, "paired_contracts", return_value=()), \
                patch.object(providers, "temporary_mysql") as mysql, \
                patch.object(recovery, "temporary_postgres") as postgres, \
                patch.object(recovery.subprocess, "run", side_effect=subprocess.CalledProcessError(1, "mvn")) as run:
            postgres.return_value.__enter__.return_value = {"POSTGRES_TEST": "private"}
            mysql.return_value.__enter__.return_value = {"MYSQL_TEST": "private"}
            with self.assertRaises(subprocess.CalledProcessError):
                recovery.main()
            postgres.assert_called_once_with(contracts=True)
            mysql.assert_called_once_with()
            postgres.return_value.__exit__.assert_called_once()
            mysql.return_value.__exit__.assert_called_once()
            self.assertEqual("private", run.call_args.kwargs["env"]["POSTGRES_TEST"])
            self.assertEqual("private", run.call_args.kwargs["env"]["MYSQL_TEST"])

    def test_disallows_jvm_datasource_overrides_before_starting_postgres(self):
        for key in ("MAVEN_OPTS", "MAVEN_ARGS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS"):
            with self.subTest(key=key), patch.dict(recovery.os.environ, {key: "-Dspring.datasource.url=ambient"}):
                with self.assertRaisesRegex(SystemExit, key):
                    recovery.verification_environment()

    def test_rejects_missing_publication_recovery_evidence(self):
        path = next(self.root.rglob("TEST-*DurableSampleApplicationTest.xml"))
        original = path.read_bytes()
        for name in ("recoversApprovalInANewDeploymentAndRetriesALostPublishReply",
                     "rejectedDraftCompletesWithoutPublishing",
                     "publicationIdempotencySurvivesAdapterRecreationAndRejectsChangedRequests"):
            with self.subTest(name=name):
                report = ET.fromstring(original)
                report.find(f"testcase[@name='{name}']").set("name", "other")
                ET.ElementTree(report).write(path)
                with self.assertRaisesRegex(SystemExit, name):
                    recovery.verify_reports(self.root, "fresh")

    def test_storage_policy_covers_all_local_and_container_providers(self):
        required, minimums = providers.database_contracts()
        self.assertEqual(31, len(required))
        self.assertTrue(all(required.values()))
        suites = {suite for _, suite in required}
        self.assertIn("deploy.mysql.MySqlDeployRepositoryContractTest", suites)
        self.assertIn("durable.postgres.PostgresDurableStoreContractTest", suites)
        self.assertIn("durable.postgres.LocalPostgresCommitDurabilityTest", suites)
        self.assertIn("durable.mysql.MySqlDurableWaitBackendTest", suites)
        self.assertEqual(57, minimums["durable.mysql.LocalMySqlDurableWaitBackendTest"])
        self.assertEqual(57, minimums["durable.mysql.MySqlDurableWaitBackendTest"])
        self.assertEqual(1294, sum(minimums.values()))
        self.assertEqual(1294, sum(map(len, required.values())))
        methods = {suite: names for (_, suite), names in required.items()}
        self.assertEqual(6, len(list(providers.paired_contracts())))
        for direct, container in providers.paired_contracts():
            self.assertEqual(methods[direct], methods[container])
            self.assertEqual(minimums[direct], minimums[container])
        self.assertIn("schemaRejectsPartialOrContradictoryTerminationIntent",
                      methods["durable.postgres.PostgresDurableStoreContractTest"])
        with patch.object(providers, "required_mysql_methods", return_value=set()), self.assertRaises(SystemExit):
            providers.database_contracts()
        removed = next(case for case in providers.POSTGRES_REQUIRED_TEST_CASES if "TerminationIntent" in case)
        with patch.object(providers, "POSTGRES_REQUIRED_TEST_CASES", providers.POSTGRES_REQUIRED_TEST_CASES - {removed}), \
                self.assertRaisesRegex(SystemExit, "Incomplete required methods"):
            providers.database_contracts()

    def test_equal_provider_counts_cannot_hide_a_different_parameterized_case(self):
        pair = next(providers.paired_contracts())
        module = "storage"
        required = {}
        for suite, extra in zip(pair, ("lease[2]", "other[2]")):
            required[module, suite] = {"lease[1]"}
            name = "com.alibaba.compileflow." + suite
            path = self.root / module / "target/surefire-reports" / f"TEST-{name}.xml"
            path.parent.mkdir(parents=True, exist_ok=True)
            report = ET.Element("testsuite", name=name, tests="2", skipped="0", errors="0", failures="0")
            ET.SubElement(ET.SubElement(report, "properties"), "property",
                          name="compileflow.recovery.proof", value="fresh")
            for method in ("lease[1]", extra):
                ET.SubElement(report, "testcase", classname=name, name=method)
            ET.ElementTree(report).write(path)
        with self.assertRaisesRegex(SystemExit, r"direct only=.*lease\[2\].*container only=.*other\[2\]"):
            recovery.verify_reports(self.root, "fresh", required, pairs=[pair])
        path.write_text(path.read_text().replace("other[2]", "lease[2]"))
        verified = recovery.verify_reports(self.root, "fresh", required, pairs=[pair])
        self.assertEqual(verified[pair[0]], verified[pair[1]])

    def test_json_publishes_only_verified_names_after_successful_cleanup(self):
        report = ET.parse(self.crash)
        ET.SubElement(report.getroot(), "system-out").text = "private test output"
        report.getroot().set("tests", "2")
        ET.SubElement(report.getroot(), "testcase", classname=report.getroot().get("name"),
                      name="additional test with private input")
        report.write(self.crash)
        with patch("sys.argv", ["verify", "--json"]), patch.object(recovery, "uuid4", return_value="fresh"), \
                patch.object(recovery, "ROOT", self.root), patch.object(recovery.subprocess, "run") as run, \
                patch.object(recovery, "temporary_postgres") as postgres:
            postgres.return_value.__enter__.return_value = {"SPRING_DATASOURCE_PASSWORD": "temporary"}
            postgres.return_value.__exit__.side_effect = RuntimeError("cleanup failed")
            with self.assertRaisesRegex(RuntimeError, "cleanup failed"):
                recovery.main()
            self.printer.assert_not_called()
            postgres.return_value.__exit__.side_effect = None
            recovery.main()
            self.assertIs(run.call_args.kwargs["stdout"], sys.stderr)
        self.printer.assert_called_once()
        self.assertEqual({"schemaVersion": 1, "runId": "fresh", "passed": sum(map(len, recovery.REQUIRED.values())),
                          "suites": {suite: sorted(names) for (_, suite), names in recovery.REQUIRED.items()}},
                         json.loads(self.printer.call_args.args[0]))

    def test_contract_requires_current_proof_and_expanded_parameter_cases(self):
        suite = "durable.mysql.LocalMySqlEmissionBudgetTest"
        contracts, minimums = providers.database_contracts()
        key = next(k for k in contracts if k[1] == suite)
        name = "com.alibaba.compileflow." + suite
        path = self.root / key[0] / "target/surefire-reports" / f"TEST-{name}.xml"
        path.parent.mkdir(parents=True)
        methods = contracts[key]
        self.assertEqual(5, len(methods))
        report = ET.Element("testsuite", name=name, tests=str(len(methods)), skipped="0", errors="0", failures="0")
        ET.SubElement(ET.SubElement(report, "properties"), "property",
                      name="compileflow.recovery.proof", value="fresh")
        for method in sorted(methods):
            ET.SubElement(report, "testcase", classname=name, name=method)
        last = report.findall("testcase")[-1]
        report.remove(last)
        report.set("tests", str(len(methods) - 1))
        ET.ElementTree(report).write(path)
        with self.assertRaisesRegex(SystemExit, "expected at least"):
            recovery.verify_reports(self.root, "fresh", {key: methods}, minimums)
        report.append(last)
        report.set("tests", str(len(methods)))
        original = last.get("name")
        last.set("name", "anotherInvocation")
        ET.ElementTree(report).write(path)
        with self.assertRaisesRegex(SystemExit, "missing="):
            recovery.verify_reports(self.root, "fresh", {key: methods}, minimums)
        last.set("name", original)
        ET.ElementTree(report).write(path)
        self.assertEqual(5, len(recovery.verify_reports(self.root, "fresh", {key: methods}, minimums)[suite]))
        with self.assertRaisesRegex(SystemExit, "proof"):
            recovery.verify_reports(self.root, "stale", {key: methods}, minimums)


class TemporaryMySqlTest(unittest.TestCase):
    def test_docker_context_cannot_redirect_work_to_remote_server(self):
        with patch.dict(providers.os.environ, {}, clear=True), patch.object(providers.shutil, "which", return_value=True), \
                patch.object(subprocess, "check_output", return_value="ssh://remote\n"), self.assertRaises(SystemExit):
            providers.container_cli()

    def test_interrupt_before_receiving_id_cleans_up_only_this_run(self):
        with patch.object(providers, "container_cli", return_value=["docker", "--host", "unix:///test"]), \
                patch.object(subprocess, "run", side_effect=[KeyboardInterrupt(), None]) as run, \
                patch.object(subprocess, "check_output", return_value="ours\n") as inspect:
            with self.assertRaises(KeyboardInterrupt), providers.temporary_mysql():
                self.fail("interrupted startup yielded settings")
            create = run.call_args_list[0].args[0]
            label = create[create.index("--label") + 1]
            self.assertIn("label=" + label, inspect.call_args.args[0])
            self.assertEqual(["rm", "-f", "-v", "ours"], run.call_args.args[0][-4:])

    def test_separate_runtime_and_migration_credentials_and_loopback_databases(self):
        cli = ["docker", "--host", "unix:///test"]
        with patch.object(providers, "container_cli", return_value=cli), \
                patch.object(subprocess, "run", return_value=subprocess.CompletedProcess([], 0, "ours")) as run, \
                patch.object(subprocess, "check_output", side_effect=["127.0.0.1:41234", "ours"]):
            with providers.temporary_mysql() as settings:
                self.assertEqual(cli[-1], settings["DOCKER_HOST"])
                self.assertIn("127.0.0.1:41234/durable_contract?", settings["COMPILEFLOW_DURABLE_MYSQL_URL"])
                self.assertIn("127.0.0.1:41234/deploy_contract?", settings["COMPILEFLOW_DEPLOY_MYSQL_URL"])
                self.assertNotEqual(settings["COMPILEFLOW_DURABLE_MYSQL_USER"],
                                    settings["COMPILEFLOW_DURABLE_MYSQL_MIGRATION_USER"])
                self.assertIn("GRANT SELECT, INSERT, UPDATE, DELETE ON durable_contract.*", run.call_args.kwargs["input"])
                for key, secret in settings.items():
                    if key.endswith("PASSWORD"):
                        self.assertNotIn(secret, str([call.args for call in run.call_args_list]))
            self.assertEqual(["rm", "-f", "-v", "ours"], run.call_args.args[0][-4:])

    def test_unexpected_port_mapping_aborts_and_releases_container(self):
        with patch.object(providers, "container_cli", return_value=["docker", "--host", "unix:///test"]), \
                patch.object(subprocess, "run", return_value=subprocess.CompletedProcess([], 0, "ours")) as run, \
                patch.object(subprocess, "check_output", side_effect=["0.0.0.0:3306", "ours"]):
            with self.assertRaisesRegex(SystemExit, "loopback"), providers.temporary_mysql():
                self.fail("unexpected port mapping")
            self.assertEqual(["rm", "-f", "-v", "ours"], run.call_args.args[0][-4:])


if __name__ == "__main__":
    unittest.main()
