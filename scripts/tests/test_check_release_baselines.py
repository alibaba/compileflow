import copy
import hashlib
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from scripts import check_release_baselines as baselines


DIGESTS = {"16": "a" * 64, "17": "b" * 64, "18": "c" * 64}
VERSIONS = {"16": "16.15", "17": "17.11", "18": "18.6"}
MYSQL_DIGEST = "f" * 64
MYSQL_VERSION = "8.4.7"
NGINX_DIGEST = "9" * 64


def image_index() -> dict:
    return {
        "schemaVersion": 2,
        "mediaType": "application/vnd.oci.image.index.v1+json",
        "manifests": [
            {"mediaType": "application/vnd.oci.image.manifest.v1+json", "digest": f"sha256:{number:064x}",
             "platform": {"os": "linux", "architecture": architecture, **variant}}
            for number, (architecture, variant) in enumerate((
                ("amd64", {}), ("arm64", {"variant": "v8"}), ("arm", {"variant": "v7"}),
                ("ppc64le", {}), ("s390x", {}),
            ), start=1)
        ],
    }


class CheckReleaseBaselinesTest(unittest.TestCase):

    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.previous_root = baselines.ROOT
        self.previous_baselines = baselines.BASELINES
        baselines.ROOT = self.root
        baselines.BASELINES = self.root / "release-baselines.json"
        registry_patch = patch.object(baselines, "docker_index", return_value=image_index())
        self.registry = registry_patch.start()
        self.addCleanup(registry_patch.stop)

    def tearDown(self) -> None:
        baselines.ROOT = self.previous_root
        baselines.BASELINES = self.previous_baselines
        self.temporary.cleanup()

    def write(self, relative: str, content: str) -> None:
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def fixture(self) -> dict[str, object]:
        self.write("pom.xml", "<maven.compiler.release>17</maven.compiler.release>\n")
        images = {
            major: f"postgres:{version}-alpine3.24@sha256:{DIGESTS[major]}"
            for major, version in VERSIONS.items()
        }
        matrix = "\n".join(
            f"          - postgres: '{VERSIONS[major]}'\n            postgres_image: {image}"
            for major, image in images.items()
        )
        for relative in baselines.POSTGRES_MATRIX_FILES:
            self.write(relative, "jobs:\n  postgres-contract:\n    strategy:\n      matrix:\n"
                       "        include:\n" + matrix + "\n    services:\n      postgres:\n"
                       "        image: ${{ matrix.postgres_image }}\n")
        for relative in baselines.POSTGRES_18_FILES:
            if relative.endswith(".java"):
                self.write(relative, images["18"])
            elif relative.startswith(".github/"):
                self.write(relative, "jobs:\n  postgres-test:\n    services:\n      postgres:\n"
                           f"        image: {images['18']}\n")
            else:
                self.write(relative, f"services:\n  postgres:\n    image: {images['18']}\n")
        for relative in baselines.POSTGRES_17_FILES:
            self.write(relative, images["17"])
        mysql_image = f"mysql:{MYSQL_VERSION}@sha256:{MYSQL_DIGEST}"
        for relative in baselines.MYSQL_FILES:
            path = self.root / relative
            existing = path.read_text(encoding="utf-8") if path.exists() else ""
            if relative == ".github/workflows/workbench-server-ci.yml":
                self.write(relative, existing + "  mysql-contract:\n    services:\n      mysql:\n"
                           f"        image: {mysql_image}\n")
            elif relative.endswith(".yml"):
                self.write(relative, existing + "  mysql-contract:\n    steps:\n"
                           f"      - run: echo declared-image={mysql_image}\n")
            else:
                self.write(relative, existing + "\n" + mysql_image)
        runtime = "17.0.20.1+1"
        tag = runtime.replace("+", "_") + "-jdk-noble"
        java_release = f"eclipse-temurin:{tag}@sha256:{'d' * 64}"
        java_image = f"eclipse-temurin:17-jdk-noble@sha256:{'d' * 64}"
        for relative in baselines.JAVA_DOCKERFILES:
            self.write(relative, f"FROM {java_image}\n")
        node_version = "26.13.0"
        node_image = f"node:{node_version}-alpine3.24@sha256:{'e' * 64}"
        self.write("compileflow-workbench/.node-version", node_version + "\n")
        self.write("compileflow-workbench/pnpm-workspace.yaml", f"nodeVersion: {node_version}\n")
        for relative in baselines.NODE_DOCKERFILES:
            path = self.root / relative
            existing = path.read_text(encoding="utf-8") if path.exists() else ""
            self.write(relative, existing + f"FROM {node_image}\n")
        nginx_image = f"nginx:1.30.6-alpine3.24@sha256:{NGINX_DIGEST}"
        for relative in baselines.NGINX_DOCKERFILES:
            path = self.root / relative
            existing = path.read_text(encoding="utf-8") if path.exists() else ""
            self.write(relative, existing + f"FROM {nginx_image}\n")
        document: dict[str, object] = {
            "schemaVersion": 1,
            "refreshedAt": "2026-08-14",
            "postgres": {"recommendedMajor": "18", "images": images},
            "mysql": {"version": MYSQL_VERSION, "image": mysql_image},
            "workbenchJava": {
                "upstreamChannel": "17-jdk-noble",
                "image": java_image,
                "releaseImages": [java_release],
            },
            "workbenchNode": {"version": node_version, "image": node_image},
            "workbenchNginx": {"upstreamChannel": "stable-alpine3.24", "image": nginx_image},
        }
        self.write("release-baselines.json", json.dumps(document))
        return document

    def test_offline_contract_accepts_an_immutable_channel_image(self) -> None:
        document = self.fixture()

        notes = baselines.validate_offline(document)

        self.assertIn("container=17.0.20.1+1, upstream=17-jdk-noble", "; ".join(notes))
        self.assertIn("Workbench Node=26.13.0", "; ".join(notes))
        self.assertIn("Workbench Nginx=1.30.6, upstream=stable-alpine3.24", "; ".join(notes))

    def test_database_service_pin_cannot_be_satisfied_by_inert_text(self) -> None:
        for relative, kind in (
            (".github/workflows/workbench-ci.yml", "postgres"),
            ("compileflow-workbench/docker-compose.yml", "postgres"),
            (".github/workflows/workbench-server-ci.yml", "mysql"),
        ):
            for decoy in ("comment", "environment"):
                with self.subTest(relative=relative, decoy=decoy):
                    document = self.fixture()
                    image = document["postgres"]["images"]["18"] if kind == "postgres" else document["mysql"]["image"]
                    source = (self.root / relative).read_text(encoding="utf-8")
                    changed = source.replace(f"image: {image}", f"image: {kind}:wrong-unpinned")
                    changed += f"# old image: {image}\n" if decoy == "comment" else f"env:\n  OLD_IMAGE: {image}\n"
                    self.write(relative, changed)
                    with self.assertRaisesRegex(baselines.BaselineError, "image exactly|baseline exactly"):
                        baselines.validate_offline(document)

    def test_database_service_images_accept_literal_yaml_scalar_forms(self) -> None:
        relative = ".github/workflows/workbench-ci.yml"
        for form in ("plain", "single", "double", "comment", "folded", "literal", "next_line"):
            with self.subTest(form=form):
                document = self.fixture()
                image = document["postgres"]["images"]["18"]
                value = {
                    "plain": image,
                    "single": "'" + image + "'",
                    "double": '"' + image + '"',
                    "comment": image + " # pinned service",
                    "folded": ">-\n          " + image,
                    "literal": "|-\n          " + image,
                    "next_line": "\n          " + image,
                }[form]
                source = (self.root / relative).read_text(encoding="utf-8")
                self.write(relative, source.replace("image: " + image, "image: " + value))
                baselines.validate_offline(document)

    def test_database_service_image_cannot_be_borrowed_from_a_run_block_or_dynamic_value(self) -> None:
        relative = ".github/workflows/workbench-ci.yml"
        for active in ("postgres:wrong-unpinned", "${{ env.PINNED_IMAGE }}"):
            with self.subTest(active=active):
                document = self.fixture()
                image = document["postgres"]["images"]["18"]
                self.write(relative, "jobs:\n  postgres-test:\n    services:\n      postgres:\n"
                           f"        image: {active}\n    steps:\n      - run: |\n"
                           f"          services:\n            postgres:\n              image: {image}\n")
                with self.assertRaisesRegex(baselines.BaselineError, "image exactly"):
                    baselines.validate_offline(document)

    def test_workflow_name_block_cannot_supply_an_active_database_service(self) -> None:
        document = self.fixture()
        image = document["postgres"]["images"]["18"]
        self.write(".github/workflows/workbench-ci.yml", "name: |\n    services:\n      postgres:\n"
                   f"        image: {image}\njobs:\n  check:\n    runs-on: ubuntu-latest\n")
        with self.assertRaisesRegex(baselines.BaselineError, "image exactly"):
            baselines.validate_offline(document)

    def test_java_baseline_requires_one_canonical_shape(self) -> None:
        document = self.fixture()
        java = document["workbenchJava"]
        release = java["releaseImages"][0]
        del java["releaseImages"]
        with self.assertRaisesRegex(baselines.BaselineError, "exactly upstreamChannel, image, and releaseImages"):
            baselines.validate_offline(document)

        for invalid in ([], [release, release], release, [True]):
            with self.subTest(releases=invalid):
                java["releaseImages"] = invalid
                with self.assertRaisesRegex(baselines.BaselineError, "distinct exact image references"):
                    baselines.validate_offline(document)

        java["releaseImages"] = [release]
        java["image"] = release
        with self.assertRaisesRegex(baselines.BaselineError, "official upstream channel digest"):
            baselines.validate_offline(document)

    def test_baseline_text_in_comments_cannot_mask_a_changed_from_image(self) -> None:
        for key, relatives in (
            ("workbenchJava", baselines.JAVA_DOCKERFILES),
            ("workbenchNode", baselines.NODE_DOCKERFILES),
            ("workbenchNginx", baselines.NGINX_DOCKERFILES),
        ):
            for relative in relatives:
                with self.subTest(baseline=key, consumer=relative):
                    document = self.fixture()
                    image = document[key]["image"]
                    drifted = image.rsplit("@sha256:", 1)[0] + "@sha256:" + "0" * 64
                    content = (self.root / relative).read_text(encoding="utf-8")
                    self.write(relative, content.replace(f"FROM {image}", f"FROM {drifted}") + f"# FROM {image}\n")
                    with self.assertRaisesRegex(baselines.BaselineError, "baseline exactly"):
                        baselines.validate_offline(document)

    def test_a_correct_stage_cannot_mask_another_stage_with_a_drifted_image(self) -> None:
        for key, relatives in (
            ("workbenchJava", baselines.JAVA_DOCKERFILES),
            ("workbenchNode", baselines.NODE_DOCKERFILES),
            ("workbenchNginx", baselines.NGINX_DOCKERFILES),
        ):
            for relative in relatives:
                with self.subTest(baseline=key, consumer=relative):
                    document = self.fixture()
                    image = document[key]["image"]
                    drifted = image.rsplit("@sha256:", 1)[0] + "@sha256:" + "0" * 64
                    content = (self.root / relative).read_text(encoding="utf-8")
                    self.write(relative, content + f"FROM {drifted} AS runtime\n")
                    with self.assertRaisesRegex(baselines.BaselineError, "baseline exactly"):
                        baselines.validate_offline(document)

    def test_an_unregistered_image_cannot_replace_a_later_stage(self) -> None:
        document = self.fixture()
        relative = baselines.NGINX_DOCKERFILES[1]
        content = (self.root / relative).read_text(encoding="utf-8")
        self.write(relative, content + f"FROM busybox:1.37.0@sha256:{'0' * 64}\n")
        with self.assertRaisesRegex(baselines.BaselineError, "baseline exactly"):
            baselines.validate_offline(document)

    def test_from_parsing_accepts_platform_continuations_comments_and_prior_stages(self) -> None:
        document = self.fixture()
        node = document["workbenchNode"]["image"]
        nginx = document["workbenchNginx"]["image"]
        self.write(
            baselines.NODE_DOCKERFILES[0],
            "\n".join([
                "# FROM not-a-base-image",
                "FrOm --platform=$BUILDPLATFORM " + "\\",
                "# A comment within the continued instruction is ignored by Docker.",
                f"  {node} AS build",
                "RUN echo " + "\\",
                "  FROM not-an-instruction",
                f"FROM {nginx} AS runtime",
                "FROM runtime AS final",
                "",
            ]),
        )
        baselines.validate_offline(document)

    def test_text_outside_from_instructions_does_not_supply_a_baseline(self) -> None:
        document = self.fixture()
        image = document["workbenchNginx"]["image"]
        self.write(baselines.NGINX_DOCKERFILES[1], f"# FROM {image}\nRUN echo {image}\n")
        with self.assertRaisesRegex(baselines.BaselineError, "no matching FROM stage"):
            baselines.validate_offline(document)

    def test_malformed_or_unfinished_from_instructions_fail_closed(self) -> None:
        for instruction in ("FROM", "FROM --platform=linux/amd64", "FROM nginx AS", "FROM " + "\\"):
            with self.subTest(instruction=instruction):
                document = self.fixture()
                self.write(baselines.NGINX_DOCKERFILES[1], instruction + "\n")
                with self.assertRaisesRegex(baselines.BaselineError, "FROM instruction"):
                    baselines.validate_offline(document)

    def test_duplicate_manifest_keys_fail_closed(self) -> None:
        self.write("release-baselines.json", '{"schemaVersion": 1, "schemaVersion": 1}')

        with self.assertRaisesRegex(baselines.BaselineError, "duplicate JSON key"):
            baselines.load_baselines()

    def test_database_test_support_images_must_consume_the_baseline(self) -> None:
        for relative in (*baselines.POSTGRES_17_FILES, *baselines.MYSQL_FILES):
            with self.subTest(relative=relative):
                document = self.fixture()
                self.write(relative, "image: inconsistent")
                with self.assertRaisesRegex(baselines.BaselineError, "does not consume"):
                    baselines.validate_offline(document)

    def test_postgres_matrix_requires_exact_version_image_pairs(self) -> None:
        document = self.fixture()
        for relative in baselines.POSTGRES_MATRIX_FILES:
            with self.subTest(relative=relative):
                self.fixture()
                content = (self.root / relative).read_text(encoding="utf-8")
                first = document["postgres"]["images"]["16"]
                second = document["postgres"]["images"]["17"]
                self.write(relative, content.replace(first, "placeholder").replace(second, first)
                           .replace("placeholder", second))
                with self.assertRaisesRegex(baselines.BaselineError, "matrix baselines exactly"):
                    baselines.validate_offline(document)

    def test_postgres_contract_service_must_use_its_matrix_image(self) -> None:
        document = self.fixture()
        for relative in baselines.POSTGRES_MATRIX_FILES:
            with self.subTest(relative=relative):
                self.fixture()
                content = (self.root / relative).read_text(encoding="utf-8")
                self.write(relative, content.replace("${{ matrix.postgres_image }}",
                           document["postgres"]["images"]["18"]))
                with self.assertRaisesRegex(baselines.BaselineError, "service must use its matrix image"):
                    baselines.validate_offline(document)

    def test_postgres_matrix_duplicate_version_cannot_be_masked_by_a_comment(self) -> None:
        document = self.fixture()
        relative = baselines.POSTGRES_MATRIX_FILES[0]
        content = (self.root / relative).read_text(encoding="utf-8")
        content = content.replace(f"postgres: '{VERSIONS['17']}'", f"postgres: '{VERSIONS['16']}'")
        self.write(relative, content + f"# postgres: '{VERSIONS['17']}'\n")
        with self.assertRaisesRegex(baselines.BaselineError, "duplicate PostgreSQL matrix version"):
            baselines.validate_offline(document)

    def test_postgres_store_contract_cannot_use_a_different_image(self) -> None:
        document = self.fixture()
        relative = (
            "compileflow-durable/storage/compileflow-durable-postgresql/src/test/java/"
            "com/alibaba/compileflow/durable/postgres/PostgresDurableStoreContractTest.java"
        )
        self.write(relative, "postgres:17.11-alpine3.24@sha256:" + "0" * 64)

        with self.assertRaisesRegex(baselines.BaselineError, "PostgreSQL 17 baseline exactly"):
            baselines.validate_offline(document)

    def test_workbench_major_must_match_the_compiler_release_baseline(self) -> None:
        document = self.fixture()
        self.write("pom.xml", "<maven.compiler.release>21</maven.compiler.release>\n")

        with self.assertRaisesRegex(baselines.BaselineError, "Maven compiler release"):
            baselines.validate_offline(document)

    def test_workbench_image_major_must_match_the_upstream_channel(self) -> None:
        document = self.fixture()
        document["workbenchJava"]["upstreamChannel"] = "21-jdk-noble"

        with self.assertRaisesRegex(baselines.BaselineError, "upstream channel"):
            baselines.validate_offline(document)

    def test_unsupported_schema_is_rejected(self) -> None:
        for version in (0, 2, 7, 1.0, True, "1", None):
            with self.subTest(version=version):
                self.write("release-baselines.json", json.dumps({"schemaVersion": version}))

                with self.assertRaisesRegex(baselines.BaselineError, "schemaVersion must be integer 1"):
                    baselines.load_baselines()

    def test_node_consumers_must_match_the_single_baseline(self) -> None:
        document = self.fixture()
        self.write("compileflow-workbench/.node-version", "26.12.0\n")

        with self.assertRaisesRegex(baselines.BaselineError, "does not consume the Node baseline"):
            baselines.validate_offline(document)

    def test_online_contract_rejects_a_stale_or_missing_mysql_channel(self) -> None:
        document = self.fixture()
        upstream_versions = [
            {"major": major, "latestMinor": version.split(".", 1)[1]}
            for major, version in VERSIONS.items()
        ]

        def upstream(url: str) -> object:
            if url == "https://www.postgresql.org/versions.json":
                return upstream_versions
            return [{"version": "v26.13.0", "lts": "Krypton"}]

        for channel, reason in (
            ({"digest": f"sha256:{'a' * 64}"}, "MySQL image is not current"),
            (None, "MySQL upstream channel is unavailable"),
            ({}, "MySQL image is not current"),
        ):
            with self.subTest(channel=channel):
                def docker_result(repository: str, tag: str) -> dict[str, str] | None:
                    if repository == "postgres":
                        major = tag.split(".", 1)[0]
                        return {"name": tag, "digest": f"sha256:{DIGESTS[major]}"}
                    if repository == "mysql":
                        if tag == "8.4":
                            return channel
                        return {"name": tag, "digest": f"sha256:{MYSQL_DIGEST}"}
                    if repository == "nginx":
                        return {"name": tag, "digest": f"sha256:{NGINX_DIGEST}"}
                    if repository == "node":
                        return {"name": tag, "digest": f"sha256:{'e' * 64}"}
                    return {"name": tag, "digest": f"sha256:{'d' * 64}"}

                with (
                    patch.object(baselines, "request_json", side_effect=upstream),
                    patch.object(baselines, "docker_tag", side_effect=docker_result),
                ):
                    with self.assertRaisesRegex(baselines.BaselineError, reason):
                        baselines.validate_online(document)

    def test_online_contract_rejects_a_stale_temurin_channel(self) -> None:
        document = self.fixture()
        channel = document["workbenchJava"]["upstreamChannel"]
        upstream_versions = [
            {"major": major, "latestMinor": version.split(".", 1)[1]}
            for major, version in VERSIONS.items()
        ]

        def docker_result(repository: str, tag: str) -> dict[str, str]:
            if repository == "postgres":
                major = tag.split(".", 1)[0]
                return {"name": tag, "digest": f"sha256:{DIGESTS[major]}"}
            if repository == "mysql":
                return {"name": tag, "digest": f"sha256:{MYSQL_DIGEST}"}
            if repository == "nginx":
                return {"name": tag, "digest": f"sha256:{NGINX_DIGEST}"}
            if repository == "node":
                return {"name": tag, "digest": f"sha256:{'e' * 64}"}
            if tag == channel:
                return {"name": tag, "digest": f"sha256:{'e' * 64}"}
            return {"name": tag, "digest": f"sha256:{'d' * 64}"}

        def upstream(url: str) -> object:
            if url == "https://www.postgresql.org/versions.json":
                return upstream_versions
            return [{"version": "v26.13.0", "lts": "Krypton"}]

        with (
            patch.object(baselines, "request_json", side_effect=upstream),
            patch.object(baselines, "docker_tag", side_effect=docker_result),
        ):
            with self.assertRaisesRegex(baselines.BaselineError, "channel digest changed"):
                baselines.validate_online(document)
        self.registry.assert_not_called()

    def test_online_contract_accepts_the_current_official_temurin_channel(self) -> None:
        document = self.fixture()
        upstream_versions = [
            {"major": major, "latestMinor": version.split(".", 1)[1]}
            for major, version in VERSIONS.items()
        ]

        def docker_result(repository: str, tag: str) -> dict[str, str]:
            if repository == "postgres":
                major = tag.split(".", 1)[0]
                return {"name": tag, "digest": f"sha256:{DIGESTS[major]}"}
            if repository == "mysql":
                return {"name": tag, "digest": f"sha256:{MYSQL_DIGEST}"}
            if repository == "nginx":
                return {"name": tag, "digest": f"sha256:{NGINX_DIGEST}"}
            if repository == "node":
                return {"name": tag, "digest": f"sha256:{'e' * 64}"}
            return {"name": tag, "digest": f"sha256:{'d' * 64}"}

        def upstream(url: str) -> object:
            if url == "https://www.postgresql.org/versions.json":
                return upstream_versions
            return [{"version": "v26.13.0", "lts": "Krypton"}]

        with (
            patch.object(baselines, "request_json", side_effect=upstream) as request,
            patch.object(baselines, "docker_tag", side_effect=docker_result) as docker,
        ):
            notes = baselines.validate_online(document)

        docker.assert_any_call("mysql", MYSQL_VERSION)
        docker.assert_any_call("mysql", "8.4")
        docker.assert_any_call("nginx", "1.30.6-alpine3.24")
        docker.assert_any_call("nginx", "stable-alpine3.24")
        self.assertIn("Nginx release channels are current", "; ".join(notes))
        self.registry.assert_called_once_with("eclipse-temurin", "sha256:" + "d" * 64)
        self.assertEqual(2, request.call_count)
        self.assertEqual(
            [
                "https://www.postgresql.org/versions.json",
                "https://nodejs.org/dist/index.json",
            ],
            [call.args[0] for call in request.call_args_list],
        )

    def test_online_contract_rejects_a_changed_pinned_temurin_manifest(self) -> None:
        document = self.fixture()
        pinned_tag = document["workbenchJava"]["releaseImages"][0].split(":", 1)[1].split("@", 1)[0]
        upstream_versions = [
            {"major": major, "latestMinor": version.split(".", 1)[1]}
            for major, version in VERSIONS.items()
        ]

        def docker_result(repository: str, tag: str) -> dict[str, str]:
            if repository == "postgres":
                major = tag.split(".", 1)[0]
                return {"name": tag, "digest": f"sha256:{DIGESTS[major]}"}
            if repository == "mysql":
                return {"name": tag, "digest": f"sha256:{MYSQL_DIGEST}"}
            if repository == "nginx":
                return {"name": tag, "digest": f"sha256:{NGINX_DIGEST}"}
            if repository == "node":
                return {"name": tag, "digest": f"sha256:{'e' * 64}"}
            if tag == pinned_tag:
                return {"name": tag, "digest": f"sha256:{'e' * 64}"}
            return {"name": tag, "digest": f"sha256:{'d' * 64}"}

        def upstream(url: str) -> object:
            if url == "https://www.postgresql.org/versions.json":
                return upstream_versions
            return [{"version": "v26.13.0", "lts": "Krypton"}]

        with (
            patch.object(baselines, "request_json", side_effect=upstream),
            patch.object(baselines, "docker_tag", side_effect=docker_result),
        ):
            with self.assertRaisesRegex(baselines.BaselineError, "exact Temurin release image changed"):
                baselines.validate_online(document)
        self.registry.assert_called_once_with("eclipse-temurin", "sha256:" + "d" * 64)

    def test_online_contract_rejects_a_stale_node_release(self) -> None:
        document = self.fixture()
        major, minor, patch_version = document["workbenchNode"]["version"].split(".")
        newer_node = f"{major}.{minor}.{int(patch_version) + 1}"
        upstream_versions = [
            {"major": major, "latestMinor": version.split(".", 1)[1]}
            for major, version in VERSIONS.items()
        ]

        def upstream(url: str) -> object:
            if url == "https://www.postgresql.org/versions.json":
                return upstream_versions
            return [{"version": f"v{newer_node}", "lts": "Krypton"}]

        def docker_result(repository: str, tag: str) -> dict[str, str]:
            if repository == "postgres":
                major = tag.split(".", 1)[0]
                return {"name": tag, "digest": f"sha256:{DIGESTS[major]}"}
            if repository == "mysql":
                return {"name": tag, "digest": f"sha256:{MYSQL_DIGEST}"}
            if repository == "nginx":
                return {"name": tag, "digest": f"sha256:{NGINX_DIGEST}"}
            if repository == "node":
                return {"name": tag, "digest": f"sha256:{'e' * 64}"}
            return {"name": tag, "digest": f"sha256:{'d' * 64}"}

        with (
            patch.object(baselines, "request_json", side_effect=upstream),
            patch.object(baselines, "docker_tag", side_effect=docker_result),
        ):
            with self.assertRaisesRegex(baselines.BaselineError, f"Node 26 LTS {newer_node}"):
                baselines.validate_online(document)

    def test_online_contract_rejects_a_changed_pinned_node_manifest(self) -> None:
        document = self.fixture()
        upstream_versions = [
            {"major": major, "latestMinor": version.split(".", 1)[1]}
            for major, version in VERSIONS.items()
        ]

        def upstream(url: str) -> object:
            if url == "https://www.postgresql.org/versions.json":
                return upstream_versions
            return [{"version": "v26.13.0", "lts": "Krypton"}]

        def docker_result(repository: str, tag: str) -> dict[str, str]:
            if repository == "postgres":
                major = tag.split(".", 1)[0]
                return {"name": tag, "digest": f"sha256:{DIGESTS[major]}"}
            if repository == "mysql":
                return {"name": tag, "digest": f"sha256:{MYSQL_DIGEST}"}
            if repository == "nginx":
                return {"name": tag, "digest": f"sha256:{NGINX_DIGEST}"}
            if repository == "node":
                return {"name": tag, "digest": f"sha256:{'f' * 64}"}
            return {"name": tag, "digest": f"sha256:{'d' * 64}"}

        with (
            patch.object(baselines, "request_json", side_effect=upstream),
            patch.object(baselines, "docker_tag", side_effect=docker_result),
        ):
            with self.assertRaisesRegex(baselines.BaselineError, "Node image manifest changed"):
                baselines.validate_online(document)

    def test_nginx_consumers_must_match_the_single_baseline(self) -> None:
        for relative in baselines.NGINX_DOCKERFILES:
            with self.subTest(relative=relative):
                document = self.fixture()
                content = (self.root / relative).read_text(encoding="utf-8")
                self.write(relative, content.replace(document["workbenchNginx"]["image"], "nginx:stable"))
                with self.assertRaisesRegex(baselines.BaselineError, "Nginx baseline exactly"):
                    baselines.validate_offline(document)

    def test_nginx_must_use_the_matching_stable_alpine_channel(self) -> None:
        for channel, message in (
            ("mainline-alpine3.24", "official stable Alpine channel"),
            ("stable-alpine3.23", "match its Alpine channel"),
        ):
            with self.subTest(channel=channel):
                document = self.fixture()
                document["workbenchNginx"]["upstreamChannel"] = channel
                with self.assertRaisesRegex(baselines.BaselineError, message):
                    baselines.validate_offline(document)

    def test_online_contract_rejects_stale_or_missing_nginx_evidence(self) -> None:
        document = self.fixture()
        upstream_versions = [
            {"major": major, "latestMinor": version.split(".", 1)[1]}
            for major, version in VERSIONS.items()
        ]

        def upstream(url: str) -> object:
            if url == "https://www.postgresql.org/versions.json":
                return upstream_versions
            return [{"version": "v26.13.0", "lts": "LTS"}]

        def index_result(repository: str, digest: str) -> dict:
            index = image_index()
            if repository == "nginx" and digest == "sha256:" + "0" * 64:
                index["manifests"][0]["digest"] = "sha256:" + "f" * 64
            return index

        self.registry.side_effect = index_result
        for target, result, message in (
            ("1.30.6-alpine3.24", None, "Nginx image manifest changed"),
            ("1.30.6-alpine3.24", {"digest": f"sha256:{'0' * 64}"}, "Nginx image manifest changed"),
            ("stable-alpine3.24", None, "Nginx upstream channel is unavailable"),
            ("stable-alpine3.24", {"digest": f"sha256:{'0' * 64}"}, "Nginx image is not current"),
        ):
            with self.subTest(target=target, result=result):
                def docker_result(repository: str, tag: str) -> dict[str, str] | None:
                    if repository == "nginx":
                        return result if tag == target else {"name": tag, "digest": f"sha256:{NGINX_DIGEST}"}
                    if repository == "postgres":
                        digest = DIGESTS[tag.split(".", 1)[0]]
                    else:
                        digest = {"mysql": MYSQL_DIGEST, "node": "e" * 64, "eclipse-temurin": "d" * 64}[repository]
                    return {"name": tag, "digest": f"sha256:{digest}"}

                with (
                    patch.object(baselines, "request_json", side_effect=upstream),
                    patch.object(baselines, "docker_tag", side_effect=docker_result),
                ):
                    with self.assertRaisesRegex(baselines.BaselineError, message):
                        baselines.validate_online(document)


class DockerPlatformIndexTest(unittest.TestCase):

    def test_channel_with_architecture_specific_releases_requires_exact_coverage(self) -> None:
        channel, first, second = ("sha256:" + c * 64 for c in "abc")
        java = {"image": "eclipse-temurin:17-jdk-noble@" + channel, "releaseImages": [
            "eclipse-temurin:17.0.21.1_2-jdk-noble@" + first,
            "eclipse-temurin:17.0.21_9-jdk-noble@" + second,
        ]}
        pinned = image_index()
        left = {**pinned, "manifests": pinned["manifests"][:1]}
        right = {**pinned, "manifests": pinned["manifests"][1:]}
        indexes = {channel: pinned, first: left, second: right}
        tags = {ref.split(":")[1].split("@")[0]: ref.split("@")[1] for ref in java["releaseImages"]}
        with (
            patch.object(baselines, "docker_index", side_effect=lambda repo, digest: indexes[digest]),
            patch.object(baselines, "docker_tag", side_effect=lambda repo, tag: {"digest": tags[tag]}),
        ):
            baselines.validate_java_releases(java, channel)
            with self.assertRaisesRegex(baselines.BaselineError, "channel digest changed"):
                baselines.validate_java_releases(java, first)
            right["manifests"] = right["manifests"][:-1]
            with self.assertRaisesRegex(baselines.BaselineError, "no matching versioned"):
                baselines.validate_java_releases(java, channel)

    def test_registry_uses_an_immutable_reference_and_checks_the_raw_digest(self) -> None:
        body = json.dumps(image_index()).encode()
        digest = "sha256:" + hashlib.sha256(body).hexdigest()
        with (
            patch.object(baselines, "request_json", return_value={"token": "anonymous-fixture-token"}),
            patch.object(baselines.urllib.request, "urlopen", return_value=io.BytesIO(body)) as request,
        ):
            self.assertEqual(image_index(), baselines.docker_index("eclipse-temurin", digest))
        self.assertEqual(
            "https://registry-1.docker.io/v2/library/eclipse-temurin/manifests/" + digest,
            request.call_args.args[0].full_url,
        )
        for content in (body + b" ", b"{}"):
            with (
                self.subTest(content=content[:10]),
                patch.object(baselines, "request_json", return_value={"token": "fixture"}),
                patch.object(baselines.urllib.request, "urlopen", return_value=io.BytesIO(content)),
            ):
                with self.assertRaisesRegex(baselines.BaselineError, "pinned digest"):
                    baselines.docker_index("eclipse-temurin", digest)

    def test_registry_rejects_missing_digest_and_duplicate_json_fields(self) -> None:
        for digest in (None, "", "sha256:wrong"):
            with self.subTest(digest=digest), self.assertRaises(baselines.BaselineError):
                baselines.docker_index("eclipse-temurin", digest)
        body = b'{"schemaVersion":2,"schemaVersion":2}'
        with (
            patch.object(baselines, "request_json", return_value={"token": "fixture"}),
            patch.object(baselines.urllib.request, "urlopen", return_value=io.BytesIO(body)),
            self.assertRaisesRegex(baselines.BaselineError, "duplicate JSON key"),
        ):
            baselines.docker_index("eclipse-temurin", "sha256:" + hashlib.sha256(body).hexdigest())

    def test_channel_can_contain_an_additional_lagging_architecture(self) -> None:
        pinned = image_index()
        channel = copy.deepcopy(pinned)
        channel["manifests"].append({
            "mediaType": "application/vnd.oci.image.manifest.v1+json", "digest": "sha256:" + "9" * 64,
            "platform": {"os": "linux", "architecture": "riscv64"},
        })
        with patch.object(baselines, "docker_index", side_effect=[pinned, channel]) as request:
            baselines.validate_image_channel("eclipse-temurin", "sha256:" + "a" * 64, "sha256:" + "b" * 64)
        self.assertEqual(["sha256:" + "a" * 64, "sha256:" + "b" * 64],
                         [call.args[1] for call in request.call_args_list])

    def test_every_shipped_platform_must_be_present_with_its_exact_manifest(self) -> None:
        for position in range(len(image_index()["manifests"])):
            for change in ("missing", "digest", "os.version", "os.features", "features", "variant"):
                with self.subTest(position=position, change=change):
                    pinned, channel = image_index(), image_index()
                    target = channel["manifests"][position]
                    if change == "missing":
                        channel["manifests"].pop(position)
                    elif change == "digest":
                        target["digest"] = "sha256:" + "f" * 64
                    else:
                        target["platform"][change] = ["changed"] if change.endswith("features") else "changed"
                    with (
                        patch.object(baselines, "docker_index", side_effect=[pinned, channel]),
                        self.assertRaises(baselines.BaselineError),
                    ):
                        baselines.validate_image_channel("eclipse-temurin", "sha256:" + "a" * 64, "sha256:" + "b" * 64)

    def test_a_channel_variant_cannot_take_precedence_over_a_shipped_platform(self) -> None:
        for architecture, variant in (("amd64", "v2"), ("arm64", "v9"), ("arm", "v6"), ("ppc64le", "power9")):
            with self.subTest(architecture=architecture, variant=variant):
                pinned, channel = image_index(), image_index()
                channel["manifests"].insert(0, {
                    "mediaType": "application/vnd.oci.image.manifest.v1+json", "digest": "sha256:" + "f" * 64,
                    "platform": {"os": "linux", "architecture": architecture, "variant": variant},
                })
                with (
                    patch.object(baselines, "docker_index", side_effect=[pinned, channel]),
                    self.assertRaisesRegex(baselines.BaselineError, "competing platform"),
                ):
                    baselines.validate_image_channel("eclipse-temurin", "sha256:" + "a" * 64, "sha256:" + "b" * 64)

    def test_equal_indexes_still_require_the_supported_platforms(self) -> None:
        for manifests in ([], image_index()["manifests"][:1], image_index()["manifests"][1:]):
            with (
                self.subTest(manifests=len(manifests)),
                patch.object(baselines, "docker_index", return_value={**image_index(), "manifests": manifests}),
                self.assertRaisesRegex(baselines.BaselineError, "both linux/amd64 and linux/arm64"),
            ):
                baselines.validate_image_channel("eclipse-temurin", "sha256:" + "a" * 64, "sha256:" + "a" * 64)

    def test_duplicate_and_overlapping_platform_selectors_fail_closed(self) -> None:
        for position, change in ((0, None), (0, "os.version"), (0, "variant"), (1, "variant"), (2, "variant")):
            with self.subTest(position=position, change=change):
                index = image_index()
                duplicate = copy.deepcopy(index["manifests"][position])
                if change == "variant":
                    if position == 0:
                        duplicate["platform"]["variant"] = "v1"
                    else:
                        duplicate["platform"].pop("variant")
                elif change:
                    duplicate["platform"][change] = "different"
                index["manifests"].append(duplicate)
                with self.assertRaisesRegex(baselines.BaselineError, "duplicate or ambiguous"):
                    baselines.runnable_platforms(index)

    def test_a_channel_alias_cannot_shadow_a_current_canonical_platform(self) -> None:
        aliases = [
            {"architecture": value} for value in ("x86_64", "x86-64", "aarch64", "armhf", "armel", "i386", "AMD64")
        ] + [
            {"architecture": "arm64", "variant": value} for value in ("8", "8.0", "v8.0", "9", "9.0", "v9.0", "V8")
        ] + [
            {"architecture": "arm", "variant": value} for value in ("5", "6", "7", "8")
        ] + [{"os": "Linux", "architecture": "amd64"}]
        for alias in aliases:
            with self.subTest(alias=alias):
                pinned, channel = image_index(), image_index()
                channel["manifests"].insert(0, {
                    "mediaType": "application/vnd.oci.image.manifest.v1+json", "digest": "sha256:" + "f" * 64,
                    "platform": {"os": "linux", **alias},
                })
                with (
                    patch.object(baselines, "docker_index", side_effect=[pinned, channel]),
                    self.assertRaisesRegex(baselines.BaselineError, "non-canonical"),
                ):
                    baselines.validate_image_channel("eclipse-temurin", "sha256:" + "a" * 64, "sha256:" + "b" * 64)

    def test_only_explicit_attestations_for_existing_platform_manifests_are_excluded(self) -> None:
        index = image_index()
        attestation = {
            "mediaType": "application/vnd.oci.image.manifest.v1+json", "digest": "sha256:" + "f" * 64,
            "platform": {"os": "unknown", "architecture": "unknown"},
            "annotations": {"vnd.docker.reference.type": "attestation-manifest",
                            "vnd.docker.reference.digest": index["manifests"][0]["digest"]},
        }
        index["manifests"].append(attestation)
        self.assertEqual(5, len(baselines.runnable_platforms(index)))
        for change in ("unmarked", "missing_reference", "foreign_reference", "runnable_platform"):
            with self.subTest(change=change):
                invalid = copy.deepcopy(index)
                target = invalid["manifests"][-1]
                if change == "unmarked":
                    target.pop("annotations")
                elif change == "missing_reference":
                    target["annotations"].pop("vnd.docker.reference.digest")
                elif change == "foreign_reference":
                    target["annotations"]["vnd.docker.reference.digest"] = "sha256:" + "9" * 64
                else:
                    target["platform"] = {"os": "linux", "architecture": "amd64"}
                with self.assertRaises(baselines.BaselineError):
                    baselines.runnable_platforms(invalid)


if __name__ == "__main__":
    unittest.main()
