"""Tests for the Durable delivery gate."""

from __future__ import annotations

import subprocess
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from scripts.check_durable_delivery import (
    DeliveryError,
    INTEGRATION_EVENTS,
    KERNEL_TABLES,
    check_database_baseline,
    check_admission_behavior_contract,
    check_documented_boundary,
    check_maven_surface,
    check_store_contract,
    extract_outbox_event_types,
    extract_sql_tables,
    require,
    strip_sql_comments,
)


class DurableDeliveryGateTest(unittest.TestCase):
    ARCHITECTURE = """
Starting a Run saves an immutable process definition and records its `processId`.
Aliases belong to the Deploy control plane.
Recovery uses the saved definition and does not consult the Alias or require Deploy.
For an ordinary Start, the engine first checks any retained creation record, before resolving an Alias.
While that record is retained, retrying with the same source selector, effective routing options, and typed input
returns the original Run. The original definition, exact dependencies, and stop policy continue to apply.
Later Alias changes or deletion cannot reroute the Run.
The Kernel does not save generated Java source, classes, bytecode, live objects,
executor state, or in-memory routes. Declared application values are serialized as typed state.
If an application class, component, script executor, or serializer is missing, restore it in the deployment.
Do not rewrite the saved definition to compensate for a missing application implementation.
A Wait token is an opaque credential for completing one persisted Wait; the caller cannot choose a recovery position.
The same canonical result may be submitted again while the owning Run and completed Wait record remain queryable.
A different result conflicts.
Retention cleanup can remove a consumed Wait record even while its Run is active; deleting that record invalidates the token.
The application does not need a token table. Durable does not offer fuzzy search.
A Store Provider must preserve atomicity, lock ordering, compare-and-set behavior, database-time rules,
and token fencing.
A stored definition has a content-addressed `processId`.
Its process code, model type, exact source bytes, and digest are immutable.
Namespace and optional Version record where a Run was started from; they are not part of this stored semantic identity.
Each Run records its exact root `processId`.
Retention must keep every definition referenced by a recoverable or retained Run.
"""

    def test_admission_distinguishes_retained_retry_and_permanent_occurrence_identity(self) -> None:
        check_admission_behavior_contract()

    def test_admission_cannot_lose_occurrence_or_retention_boundaries(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read
        mutations = (
            ("ProcessRunId.java", "must never be", "may be"),
            ("ProcessRunId.java", "including after retention", "before retention"),
            ("ProcessRunId.java", "Retrying admission of that same occurrence", "Other admission"),
            ("DurableProcessEngine.java", "must never be reused for another Run", "may be reused"),
            ("DurableProcessEngine.java", "original creation evidence remains available", "the engine is active"),
            ("docs/en/durable-process.md", "A Run ID always belongs to one execution", "A Run ID may belong to different executions"),
            ("docs/en/durable-process.md", "including after that execution is deleted", "only until that execution is deleted"),
        )
        for suffix, old, new in mutations:
            def changed(path):
                content = original(path)
                if not path.endswith(suffix):
                    return content
                mutated = content.replace(old, new)
                self.assertNotEqual(content, mutated, f"Mutation did not match {path}: {old!r}")
                return mutated

            with self.subTest(document=suffix, requirement=old), patch.object(
                gate, "read", side_effect=changed
            ), self.assertRaises(DeliveryError):
                check_admission_behavior_contract()

    def test_wait_token_accepts_store_owned_element_context(self) -> None:
        from scripts import check_durable_delivery as gate

        gate.check_wait_token_contract()

    def test_wait_target_cannot_omit_the_authoritative_element(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def without_element(path):
            source = original(path)
            if path.endswith("/DurableStore.java"):
                marker = "String elementId, String tokenDigest"
                self.assertIn(marker, source)
                return source.replace(marker, "String tokenDigest", 1)
            return source

        with patch.object(gate, "read", side_effect=without_element), self.assertRaisesRegex(
            DeliveryError, "WaitToken owner discovery contract"
        ):
            gate.check_wait_token_contract()

    def test_current_module_surface_includes_internal_jdbc(self) -> None:
        check_maven_surface()

    def test_module_scans_use_current_sources_without_generated_or_ignored_copies(self) -> None:
        from scripts import check_durable_delivery as gate

        repository = gate.ROOT
        cases = (
            (gate.check_maven_surface, "pom.xml",
             "<project><artifactId>compileflow-deploy-api</artifactId></project>"),
            (gate.check_maven_surface, "module/src/main/java/example/Probe.java",
             "package example; import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;"),
            (gate.check_atomic_store_protocol, "module/src/main/java/example/ProbeRepository.java",
             "package example; class ProbeRepository {}"),
        )
        for prefix in ("target/copy", "local-artifacts/copy", "current"):
            for check, name, source in cases:
                with self.subTest(prefix=prefix, check=check.__name__, name=name), TemporaryDirectory() as directory:
                    root = Path(directory)
                    subprocess.run(["git", "init", "-q", str(root)], check=True)
                    (root / ".gitignore").write_text("local-artifacts/\n", encoding="utf-8")
                    for pom in ("pom.xml", "compileflow-durable/pom.xml"):
                        target = root / pom
                        target.parent.mkdir(parents=True, exist_ok=True)
                        target.write_text((repository / pom).read_text(encoding="utf-8"), encoding="utf-8")
                    candidate = root / "compileflow-durable" / prefix / name
                    candidate.parent.mkdir(parents=True, exist_ok=True)
                    candidate.write_text(source, encoding="utf-8")
                    with (
                        patch.object(gate, "ROOT", root),
                        patch.object(gate, "DURABLE", root / "compileflow-durable"),
                        patch.object(gate, "read", side_effect=lambda path: (repository / path).read_text(encoding="utf-8")),
                    ):
                        if prefix == "current":
                            with self.assertRaises(DeliveryError):
                                check()
                        else:
                            check()

    def test_rejects_missing_internal_jdbc_module(self) -> None:
        from scripts import check_durable_delivery as gate

        original = ET.parse

        def parsed(path):
            tree = original(path)
            if path == gate.DURABLE / "pom.xml":
                modules = tree.getroot().find("m:modules", gate.MAVEN_NAMESPACE)
                for child in list(modules):
                    if child.text.strip() == "storage/compileflow-durable-jdbc":
                        modules.remove(child)
            return tree

        with patch.object(gate.ET, "parse", side_effect=parsed), self.assertRaisesRegex(
            DeliveryError, "Durable module surface drifted"
        ):
            check_maven_surface()

    def test_accepts_nonpersistent_runtime_and_serialized_application_values(self) -> None:
        with patch("scripts.check_durable_delivery.AUTHORITATIVE_DOCUMENTS", ()), patch(
            "scripts.check_durable_delivery.read", return_value=self.ARCHITECTURE
        ):
            check_documented_boundary()

    def test_rejects_unconditional_duplicate_start_rejection(self) -> None:
        stale = self.ARCHITECTURE.replace(
            "For an ordinary Start, the engine first checks any retained creation record, before resolving an Alias.",
            "For an ordinary Start, the engine rejects a currently visible Run ID before resolving an Alias.",
        )
        self.assertNotEqual(self.ARCHITECTURE, stale)
        with patch("scripts.check_durable_delivery.AUTHORITATIVE_DOCUMENTS", ()), patch(
            "scripts.check_durable_delivery.read", return_value=stale
        ), self.assertRaises(DeliveryError):
            check_documented_boundary()

    def test_rejects_weakened_wait_completion_boundaries(self) -> None:
        mutations = (
            ("completing one persisted Wait", "completing any Wait"),
            (
                "while the owning Run and completed Wait record remain queryable",
                "without checking the owning Run or completed Wait record",
            ),
            ("A different result conflicts.", "A different result replaces the saved result."),
            (
                "Retention cleanup can remove a consumed Wait record even while its Run is active",
                "Retention cleanup waits until the Run is terminal",
            ),
            ("deleting that record invalidates the token", "deleting that record leaves the token valid"),
        )
        for old, new in mutations:
            with self.subTest(boundary=old):
                weakened = self.ARCHITECTURE.replace(old, new)
                self.assertNotEqual(self.ARCHITECTURE, weakened)
                with patch("scripts.check_durable_delivery.AUTHORITATIVE_DOCUMENTS", ()), patch(
                    "scripts.check_durable_delivery.read", return_value=weakened
                ), self.assertRaisesRegex(DeliveryError, "boundary statement"):
                    check_documented_boundary()

    def test_documented_boundary_matches_repository(self) -> None:
        check_documented_boundary()

    def test_accepts_complete_inherited_store_contract(self) -> None:
        check_store_contract()

    def test_rejects_disconnected_store_contract_chains(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read
        for filename, parent in (
            ("PostgresDurableStoreContract.java", "DurableJdbcWaitContract"),
            ("PostgresDurableStoreContractTest.java", "PostgresDurableStoreContract"),
            ("LocalPostgresDurableStoreContractTest.java", "PostgresDurableStoreContract"),
            ("MySqlDurableStoreContract.java", "DurableJdbcWaitContract"),
            ("MySqlDurableStoreContractTest.java", "MySqlDurableStoreContract"),
            ("LocalMySqlDurableStoreContractTest.java", "MySqlDurableStoreContract"),
        ):
            def disconnected(path):
                source = original(path)
                if str(path).endswith("/" + filename):
                    changed = source.replace(f"extends {parent}", "extends MissingContract")
                    self.assertNotEqual(source, changed)
                    return changed
                return source

            provider = "PostgreSQL" if "Postgres" in filename else "MySQL"
            with self.subTest(file=filename), patch.object(gate, "read", side_effect=disconnected), \
                    self.assertRaisesRegex(DeliveryError, f"{provider} Store contract inheritance"):
                check_store_contract()

    def test_both_postgres_providers_must_check_termination_constraints(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read
        method = "schemaRejectsPartialOrContradictoryTerminationIntent"

        def unannotated(path):
            source = original(path)
            if str(path).endswith("/PostgresDurableStoreContract.java"):
                source = source.replace(f"@Test\n    void {method}(", f"void {method}(")
            return source

        with patch.object(gate, "read", side_effect=unannotated), self.assertRaisesRegex(
            DeliveryError, "both check termination constraints"
        ):
            check_store_contract()
        for suite, prefix in (("durable-kernel", ""), ("postgres-contract", "Local")):
            case = f"com.alibaba.compileflow.durable.postgres.{prefix}PostgresDurableStoreContractTest#{method}"
            with self.subTest(suite=suite), patch.dict(
                gate.REQUIRED_TEST_CASES, {suite: gate.REQUIRED_TEST_CASES[suite] - {case}}
            ), self.assertRaisesRegex(DeliveryError, "misses required store or crash cases"):
                check_store_contract()

    def test_rejects_missing_or_disabled_mysql_specific_contracts(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read
        methods = (
            "authorityTimesMatchTheDatabaseUtcClockDespiteNonUtcSessions",
            "schemaRejectsResolvedOccurrenceWithoutResolutionKind",
            "schemaRejectsTimerResolutionBeforeDueTime",
            "schemaRejectsPartialOrContradictoryTerminationIntent",
        )
        for method in methods:
            for annotated in (True, False):
                def changed(path):
                    source = original(path)
                    if not str(path).endswith("/MySqlDurableStoreContract.java"):
                        return source
                    before = f"@Test\n    void {method}("
                    after = f"void {method}(" if not annotated else "@Test\n    void removedContract("
                    result = source.replace(before, after)
                    self.assertNotEqual(source, result)
                    return result

                with self.subTest(method=method, annotated=annotated), patch.object(
                    gate, "read", side_effect=changed
                ), self.assertRaisesRegex(DeliveryError, f"MySQL Store contract misses executable {method}"):
                    check_store_contract()

    def test_rejects_mysql_specific_case_missing_from_release_policy(self) -> None:
        from scripts import check_durable_delivery as gate

        for method in (
            "authorityTimesMatchTheDatabaseUtcClockDespiteNonUtcSessions",
            "schemaRejectsResolvedOccurrenceWithoutResolutionKind",
            "schemaRejectsTimerResolutionBeforeDueTime",
            "schemaRejectsPartialOrContradictoryTerminationIntent",
        ):
            case = f"com.alibaba.compileflow.durable.mysql.MySqlDurableStoreContractTest#{method}"
            self.assertIn(case, gate.REQUIRED_TEST_CASES["mysql-contract"])
            with self.subTest(method=method), patch.dict(
                gate.REQUIRED_TEST_CASES,
                {"mysql-contract": gate.REQUIRED_TEST_CASES["mysql-contract"] - {case}},
            ), self.assertRaisesRegex(DeliveryError, "misses required store or crash cases"):
                check_store_contract()

    def test_rejects_weakened_database_release_policy(self) -> None:
        from scripts import check_durable_delivery as gate

        for suite in ("postgres-contract", "mysql-contract"):
            for index, value in ((0, None), (1, 1), (2, 1), (3, False)):
                policy = list(gate.SUITE_POLICIES[suite])
                policy[index] = value
                with self.subTest(suite=suite, field=index), patch.dict(
                    gate.SUITE_POLICIES, {suite: tuple(policy)}
                ), self.assertRaisesRegex(DeliveryError, "release policy is weaker"):
                    check_store_contract()

    def test_rejects_database_evidence_without_the_fixed_policy_entrypoint(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def bypass(path):
            source = original(path)
            if str(path) == ".github/workflows/durable-ci.yml":
                return source.replace("verify_durable_release_evidence.py suite", "verify_durable_test_evidence.py")
            return source

        with patch.object(gate, "read", side_effect=bypass), self.assertRaisesRegex(
            DeliveryError, "must use the fixed release policy"
        ):
            check_store_contract()

    def test_rejects_database_policy_without_a_required_store_case(self) -> None:
        from scripts import check_durable_delivery as gate

        for suite, classname in (
            ("postgres-contract", "com.alibaba.compileflow.durable.postgres.LocalPostgresDurableStoreContractTest"),
            ("mysql-contract", "com.alibaba.compileflow.durable.mysql.MySqlDurableStoreContractTest"),
        ):
            critical = f"{classname}#outboxRetryUsesStableEventIdentityAndTokenFencing"
            with self.subTest(suite=suite), patch.dict(
                gate.REQUIRED_TEST_CASES, {suite: gate.REQUIRED_TEST_CASES[suite] - {critical}}
            ), self.assertRaisesRegex(DeliveryError, "misses required store or crash cases"):
                check_store_contract()

    def test_rejects_missing_inherited_authority_test(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read
        test = "outboxRetryUsesStableEventIdentityAndTokenFencing"

        def missing_test(path):
            source = original(path)
            if str(path).endswith("DurableAuthorityStoreContract.java"):
                source = source.replace(f"void {test}()", "void removedContract()")
            return source

        with patch.object(gate, "read", side_effect=missing_test), self.assertRaisesRegex(
            DeliveryError, f"misses {test}"
        ):
            check_store_contract()

    def test_rejects_disconnected_stop_policy_contract(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read
        for path_name, parent, error in (
            ("DurableStoreContract.java", "DurableStopPolicyStoreContract", "bounded-stop policy"),
            ("DurableStopPolicyStoreContract.java", "DurableEmissionStoreContract", "accepted emission"),
        ):
            def disconnected_contract(path):
                source = original(path)
                if str(path).endswith("/" + path_name):
                    source = source.replace(f"extends {parent}", "")
                return source

            with self.subTest(path=path_name), patch.object(gate, "read", side_effect=disconnected_contract), \
                    self.assertRaisesRegex(DeliveryError, error):
                check_store_contract()

    def test_rejects_missing_inherited_stop_policy_test(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read
        test = "boundedStopCanValidatePausedRunWithoutResumingBusiness"

        def missing_test(path):
            source = original(path)
            if str(path).endswith("/DurableStopPolicyStoreContract.java"):
                source = source.replace(f"void {test}()", "void removedContract()")
            return source

        with patch.object(gate, "read", side_effect=missing_test), self.assertRaisesRegex(
            DeliveryError, f"misses {test}"
        ):
            check_store_contract()

    def test_rejects_disconnected_termination_contract(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def disconnected_contract(path):
            source = original(path)
            if str(path).endswith("DurableAuthorityStoreContract.java"):
                source = source.replace("extends DurableTerminationStoreContract", "")
            return source

        with patch.object(gate, "read", side_effect=disconnected_contract), self.assertRaisesRegex(
            DeliveryError, "inherit its termination"
        ):
            check_store_contract()

    def test_rejects_disconnected_wait_authority_contract(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def disconnected_contract(path):
            source = original(path)
            if str(path).endswith("DurableWaitStoreContract.java"):
                source = source.replace("extends DurableAuthorityStoreContract", "")
            return source

        with patch.object(gate, "read", side_effect=disconnected_contract), self.assertRaisesRegex(
            DeliveryError, "Wait contract must inherit its lease and delivery authority"
        ):
            check_store_contract()

    def test_rejects_disconnected_wait_backend_outcome_contract(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read
        for wrapper in ("LocalPostgresDurableWaitBackendTest", "MySqlDurableWaitBackendTest",
                        "LocalMySqlDurableWaitBackendTest"):
            def disconnected_contract(path):
                source = original(path)
                if str(path).endswith(f"/{wrapper}.java"):
                    source = source.replace("extends DurableWaitBackendContract", "")
                return source

            with self.subTest(wrapper=wrapper), patch.object(gate, "read", side_effect=disconnected_contract), \
                    self.assertRaisesRegex(DeliveryError, "inherit the complete Wait backend outcome contract"):
                check_store_contract()

    def test_rejects_persisting_live_runtime_objects(self) -> None:
        invalid = self.ARCHITECTURE.replace("does not save", "saves")
        self.assertNotEqual(self.ARCHITECTURE, invalid)
        with patch("scripts.check_durable_delivery.AUTHORITATIVE_DOCUMENTS", ()), patch(
            "scripts.check_durable_delivery.read", return_value=invalid
        ), self.assertRaisesRegex(DeliveryError, "boundary statement"):
            check_documented_boundary()

    def test_extracts_exact_kernel_tables(self) -> None:
        source = "\n".join(
            f"CREATE TABLE public.{table} (id uuid);" for table in sorted(KERNEL_TABLES)
        )
        self.assertEqual(KERNEL_TABLES, extract_sql_tables(source))

    def test_ignores_commented_table_names(self) -> None:
        source = "-- CREATE TABLE cf_durable_alias (id uuid);\nCREATE TABLE cf_durable_run (id uuid);"
        self.assertEqual(frozenset({"cf_durable_run"}), extract_sql_tables(source))

    def test_extracts_closed_outbox_events(self) -> None:
        values = ", ".join(f"'{event}'" for event in sorted(INTEGRATION_EVENTS))
        source = (
            "CONSTRAINT ck_cf_durable_outbox_type "
            f"CHECK (event_type IN ({values}))"
        )
        self.assertEqual(INTEGRATION_EVENTS, extract_outbox_event_types(source))

    def test_rejects_missing_outbox_constraint(self) -> None:
        with self.assertRaisesRegex(DeliveryError, "closed Outbox"):
            extract_outbox_event_types("CREATE TABLE cf_durable_outbox (event_type text)")

    def test_outbox_independence_checks_only_its_table_definition(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def read_with_metadata_view(path):
            source = original(path)
            if str(path).endswith("V1__durable_kernel.sql"):
                source += "\nCREATE VIEW schema_journal_metadata AS SELECT 'cf_durable_journal';"
            return source

        with patch.object(gate, "read", side_effect=read_with_metadata_view):
            check_database_baseline()

    def test_rejects_a_journal_reference_inside_outbox(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def read_with_coupled_outbox(path):
            source = original(path)
            return source.replace(
                "CREATE TABLE cf_durable_outbox (",
                "CREATE TABLE cf_durable_outbox (journal_id bigint,",
            )

        with patch.object(gate, "read", side_effect=read_with_coupled_outbox), self.assertRaisesRegex(
            DeliveryError, "Outbox must not be coupled"
        ):
            check_database_baseline()

    def test_strips_only_sql_line_comments(self) -> None:
        self.assertEqual("\nSELECT 'Alias';", strip_sql_comments("-- Alias\nSELECT 'Alias';"))

    def test_schema_cannot_add_another_execution_authority(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def extra_table(path):
            source = original(path)
            if str(path).endswith("V1__durable_kernel.sql"):
                source += "\nCREATE TABLE cf_durable_second_authority (id bigint);"
            return source

        with patch.object(gate, "read", side_effect=extra_table), self.assertRaisesRegex(
            DeliveryError, "schema must contain exactly its authority tables"
        ):
            check_database_baseline()

    def test_continuation_fault_parking_remains_in_the_run_contract(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def missing_diagnostic(path):
            return original(path).replace("CONTINUATION_INVALID", "MISSING_DIAGNOSTIC")

        with patch.object(gate, "read", side_effect=missing_diagnostic), self.assertRaisesRegex(
            DeliveryError, "continuation parking must reuse the existing Run metadata"
        ):
            check_database_baseline()

    def test_attempt_evidence_requires_its_frozen_input_binding(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def missing_binding(path):
            return original(path).replace("input_digest", "unbound_input")

        with patch.object(gate, "read", side_effect=missing_binding), self.assertRaisesRegex(
            DeliveryError, "attempt evidence misses 'input_digest'"
        ):
            check_database_baseline()

    def test_action_metadata_contract_matches_repository(self) -> None:
        from scripts import check_durable_delivery as gate

        gate.check_action_semantics()

    def test_action_metadata_requires_the_supported_authoring_binding(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read
        for replacement in (
            'ID = "customId"',
            'ID = "effectId"; public static final String ATTEMPT = "attempt"',
        ):
            def changed(path):
                source = original(path)
                if not str(path).endswith("/EffectMetadata.java"):
                    return source
                changed_source = source.replace('ID = "effectId"', replacement)
                self.assertNotEqual(source, changed_source)
                return changed_source

            with self.subTest(replacement=replacement), patch.object(
                gate, "read", side_effect=changed
            ), self.assertRaisesRegex(DeliveryError, "only authoring-level Kernel metadata binding"):
                gate.check_action_semantics()

    def test_action_metadata_requires_typed_plan_and_runtime_sources(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read
        for filename, old, replacement, message in (
            ("ActionPlan.java", "record EffectId() implements InputSource",
             "record CustomId() implements InputSource", "typed source"),
            ("DurableActionInvoker.java", "ActionPlan.InputSource.EffectId",
             "ActionPlan.InputSource.Variable", "semantic frontend"),
            ("DurableValueSerializer.java", "ActionPlan.InputSource.EffectId",
             "ActionPlan.InputSource.Variable", "semantic frontend"),
        ):
            def changed(path):
                source = original(path)
                if not str(path).endswith("/" + filename):
                    return source
                changed_source = source.replace(old, replacement)
                self.assertNotEqual(source, changed_source)
                return changed_source

            with self.subTest(filename=filename), patch.object(
                gate, "read", side_effect=changed
            ), self.assertRaisesRegex(DeliveryError, message):
                gate.check_action_semantics()

    def test_require_reports_actionable_failure(self) -> None:
        with self.assertRaisesRegex(DeliveryError, "exact Version"):
            require(False, "exact Version required")

    def test_emission_retention_fence_cannot_disappear(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def missing_fence(path):
            return original(path).replace("emission_ack_seq", "missing_ack")

        with patch.object(gate, "read", side_effect=missing_fence), self.assertRaisesRegex(
            DeliveryError, "accepted emissions miss 'emission_ack_seq'"
        ):
            check_database_baseline()

    def test_baseline_migration_is_required(self) -> None:
        original = Path.glob

        def without_baseline(directory, pattern):
            return (path for path in original(directory, pattern)
                    if path.name != "V1__durable_kernel.sql")

        with patch.object(Path, "glob", without_baseline), self.assertRaisesRegex(
            DeliveryError, "PostgreSQL Durable migration baseline drifted"
        ):
            check_database_baseline()

    def test_execution_requirement_protocol_cannot_disappear(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def missing_protocol(path):
            return original(path).replace("trg_cf_execution_protocol_", "missing_protocol_")

        with patch.object(gate, "read", side_effect=missing_protocol), self.assertRaisesRegex(
            DeliveryError, "execution requirements miss 'trg_cf_execution_protocol_'"
        ):
            check_database_baseline()

    def test_hold_retention_contract_cannot_disappear(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read

        def missing_retention(path):
            return original(path).replace("CF_HOLD_RETENTION_REQUIRED", "MISSING_RETENTION")

        with patch.object(gate, "read", side_effect=missing_retention), self.assertRaisesRegex(
            DeliveryError, "admission holds miss 'cf_hold_retention_required'"
        ):
            check_database_baseline()

    def test_publication_seal_requires_run_lock_and_immutability(self) -> None:
        from scripts import check_durable_delivery as gate

        original = gate.read
        for marker in ("FOR UPDATE", "OLD.emission_sealed_seq IS NOT NULL",
                       "ENABLE ALWAYS TRIGGER trg_cf_durable_emission_insert_guard"):
            with self.subTest(marker=marker):
                def missing_guard(path):
                    return original(path).replace(marker, "MISSING_GUARD")

                with patch.object(gate, "read", side_effect=missing_guard), self.assertRaisesRegex(
                    DeliveryError, "PostgreSQL publication seal misses"
                ):
                    check_database_baseline()


if __name__ == "__main__":
    unittest.main()
