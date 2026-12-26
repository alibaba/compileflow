# Contributing to CompileFlow

Thank you for contributing to CompileFlow. This guide applies across the repository. Workbench changes also follow the
[Workbench contribution guide](compileflow-workbench/CONTRIBUTING.md).

By participating, you agree to the [Code of Conduct](CODE_OF_CONDUCT.md). Report suspected vulnerabilities privately as
described in [SECURITY.md](SECURITY.md).

## Before You Start

- Search the documentation and existing issues before opening a new issue.
- Use the bug report form for reproducible defects and the feature request form for capability proposals.
- Open a pull request directly for a small, self-contained fix.
- Discuss changes to public APIs, persisted data, protocols, security boundaries, or module boundaries before writing a
  large implementation.
- Use the Durable Kernel Change form for changes to Durable APIs, SPIs, state-machine semantics, persisted schema, or
  security boundaries.

See [SUPPORT.md](SUPPORT.md) for support channels and response expectations.

## Development Environment

Java artifacts target Java 17. Use a supported JDK (17, 21, or 25) and the checked-in Maven Wrapper.
First check which JDK Maven will use:

```bash
git clone https://github.com/alibaba/compileflow.git
cd compileflow
./mvnw -version
```

Confirm that the reported Java version is 17, 21, or 25. If necessary, configure `JAVA_HOME` and `PATH` with your JDK manager and check again. Then compile the core engine and its dependencies:

```bash
./mvnw compile -pl compileflow-core -am
```

Workbench development requires the Node.js and pnpm versions pinned in `compileflow-workbench/`. Use pnpm for all
workspace commands.

## Publishing development snapshots

Maintainers can run **Publish Maven Snapshot** from the Actions tab on `master`. The
workflow accepts only aligned SNAPSHOT versions, builds and tests the BOM-managed SDK
modules and their parents, publishes using the Central Portal Maven plugin, verifies the
public POMs and JARs (including sources, Javadoc and the Durable testkit fixtures) against the just-published local
artifacts, and runs independent consumers with an empty Maven repository. The Workbench
distribution, examples, benchmarks and integration-test artifacts are not published. Select
`dry_run` when dispatching the workflow to exercise the Central plugin and verify its exact staged inventory without uploading or
requiring publishing credentials.

Enable snapshot publishing for the project's Central Portal namespace. Configure
`CENTRAL_TOKEN_USERNAME` and `CENTRAL_TOKEN_PASSWORD` as repository Actions secrets
using an authorized publishing token. Credentials are required only for upload; consumers
do not need credentials. After a successful manual run, set the repository variable
`CENTRAL_SNAPSHOT_PUBLISH` to `true` to enable publishing on relevant master changes.
Leave it unset to avoid unattended failures before credentials are configured, and check
[Central Portal usage](https://central.sonatype.com/publishing/usage) before enabling automatic
publishing. Manual publication is sufficient for infrequently updated development snapshots.
Do not run a separate local deployment concurrently with the workflow. A failed upload may
leave a partial snapshot; correct the failure and publish the entire reactor again.

The GitHub Release workflow remains separate. SNAPSHOT publication does not tag a release
or publish an immutable Maven Central version.

## Repository Boundaries

- `compileflow-api` contains the supported process API and SPI and depends on `compileflow-common`.
  Common provides the public `common.extension` framework and shared technical facilities without depending on an engine.
  Other public implementation classes are not automatically supported application APIs.
- Keep deployment control-plane state separate from node-local runtime state.
- Keep browser credentials out of `VITE_*` variables and browser storage.
- Parse external configuration at module boundaries and pass immutable values into runtime code.
- Keep Durable kernel behavior independent of database and platform adapters.
- Update the relevant specification, architecture page, or Supported Surfaces entry when a public contract changes.

See the [module map](docs/en/architecture/module-map.md) and
[Supported Surfaces](docs/en/architecture/supported-surfaces.md) for the complete boundaries.

## Package and Naming Changes

Choose package boundaries by responsibility, dependencies, and lifecycle. A child package should own a distinct
contract or cohesive implementation; an extra level used only to group a few fragments is not a boundary by itself.
Keep implementation types package-private when all callers are in the same package, and expose the actual entry point.

Keep low-level rules below their consumers. Java naming belongs to the shared Java support layer; process naming adds
process-specific constraints. Definition loading accepts definitions and optional version bindings, without depending
on runtime orchestration.

Keep focused tests with the module and package that own the behavior. Cross-module scenarios belong in integration
tests. A move or rename must update imports, source paths, CI filters, release-evidence selectors, and both language
versions of the affected documentation together.

## Code and Documentation

Keep each change focused and include tests for changed behavior.

For Java changes:

- write English Javadoc for supported public APIs and SPIs;
- add comments only when they explain a non-obvious constraint;
- do not add an unresolved `TODO` or `FIXME` without a linked issue;
- use the repository Checkstyle and Spotless rules;
- keep compiler warnings at zero rather than suppressing broad categories;
- make concurrency tests deterministic with latches, barriers, or controlled executors instead of timing assumptions.

Apply or verify Java formatting with a supported JDK. The commands below use the Spotless version
managed by the root POM, just like CI. Spotless uses Prince of Space 2.3.1 with 4-space indentation,
a 120-column target, and WIDE wrapping.

```bash
./mvnw -Pexamples,benchmarks -pl '!compileflow-bom' com.diffplug.spotless:spotless-maven-plugin:apply
./mvnw -Pexamples,benchmarks -pl '!compileflow-bom' com.diffplug.spotless:spotless-maven-plugin:check
```

Formatting must preserve string values, expression grouping, and comments. When changing the formatter or its
configuration, compare the formatted result with the source and verify that these properties are preserved.

For documentation changes:

- update corresponding English and Chinese documentation together;
- verify commands, configuration names, defaults, versions, API signatures, and links against the implementation;
- distinguish supported behavior from unsupported behavior;
- keep examples aligned with supported APIs;
- explain what the reader should do and what will happen before introducing implementation terms;
- use a concrete example when a rule is hard to understand on its own, and remove repeated explanations;
- write natural Chinese and English for their readers; name the subject, action, condition, and outcome instead of translating abstract phrases word for word;
- use relative repository links;
- use the [English](docs/en/glossary.md) and [Chinese](docs/zh/glossary.md) glossaries consistently; translate prose
  naturally while preserving API names, configuration keys, and protocol fields;
- check claims such as "never stored," "always succeeds," and "only once" against failure, retry, and recovery paths;
- describe current contracts in specifications or Supported Surfaces.

Keep credentials, editor state, generated build output, and local planning notes out of the repository. Use synthetic or redacted business inputs and logs in issues, tests, and pull requests. Follow the private reporting process in `SECURITY.md` for security vulnerabilities.

## Verification

Run the narrowest test that proves the change, then expand to the affected modules. Choose the checks for the work you changed:

| Change | Start with |
| --- | --- |
| Java behavior | The affected test class, then module checks below |
| Persistence or recovery | [Persistence tests](docs/en/testing.md#persistence-tests) and the relevant real database suites |
| Documentation | The repository checks below; verify commands and technical claims against their implementation |
| Workbench | The pnpm checks below and browser tests for affected workflows |
| Dependency management or BOM | The independent consumer verification described below |

For a targeted Maven run, inspect the target module's test report to confirm that the selected tests actually ran.

Use JDK 21 or 25 for Checkstyle and `release-artifacts` builds: Checkstyle 14 requires Java 21 or newer.
Compilation and runtime tests support JDK 17, 21, and 25. Check the JDK Maven will use with `./mvnw -version`.

```bash
# One Java test class
./mvnw test -pl compileflow-core -am \
  -Dtest=ProcessEventPublisherTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

Build current reactor artifacts before running SpotBugs if local Maven artifacts may be stale:

```bash
./mvnw install -pl compileflow-core,compileflow-tbbpm,compileflow-bpmn \
  -am -DskipTests
```

Run the module checks:

```bash
./mvnw checkstyle:check -pl compileflow-core -am
./mvnw spotbugs:check -pl compileflow-core -am
```

Run repository checks with Python 3.12:

```bash
python3.12 -m venv target/docs-venv
target/docs-venv/bin/python -m pip --isolated install \
  --index-url https://pypi.org/simple --only-binary=:all: --require-hashes \
  -r scripts/requirements-docs.txt
. target/docs-venv/bin/activate
python3 scripts/check_architecture_boundaries.py
python3 scripts/check_bilingual_parity.py
python3 scripts/check_repository_hygiene.py
python3 scripts/check_spec_impl_parity.py
```

For dependency or BOM changes, verify applications that do not inherit this repository's build configuration. The following command installs the current BOM and relevant artifacts, then resolves dependencies for Engine, Durable, Deploy, combined-provider, and Spring Boot applications. It checks that Jackson and Tomcat patch versions match the root build and saves the results in `target/bom-consumers/`:

```bash
python3 scripts/verify_bom_consumers.py
```

Use `--skip-install` only immediately after installing the same checkout's required reactor artifacts, as in the release
build. `--local-repository PATH`, `--settings PATH`, and `--offline` support isolated local verification.

Run Workbench checks from `compileflow-workbench/`, using JDK 21 or 25 for the complete delivery gate. Install the pinned dependencies first:

```bash
pnpm install --frozen-lockfile
pnpm type-check
pnpm lint
pnpm test:web
pnpm --filter @compileflow/workbench-dev-gateway test
pnpm verify:delivery
```

Use the CI workflows and [testing guide](docs/en/testing.md) to identify the checks required for a change or release.
Confirm which suites ran and whether any required tests were skipped. Record the tested commit or source snapshot, commands, and results. A local or partial test run is evidence only for its actual scope; release qualification requires the checks for the tagged release. Claims about coverage, performance, security, or reliability must be supported by the relevant results.

Ordinary Maven, Workbench, and GitHub Actions dependency upgrades are reviewed in monthly batches; major upgrades
remain separate from minor and patch upgrades. Security updates are handled independently. Update container versions
and digests together with `release-baselines.json` and every affected manifest or workflow, then run
`python3 scripts/check_release_baselines.py --online`. The scheduled release-baseline freshness check also monitors
the supported upstream channels. Review container security advisories promptly; Docker and Compose version PRs
are disabled because image baselines must be changed together. Dependabot security updates do not cover container images.

## Pull Requests

Use a clear, imperative title. Conventional Commit prefixes such as `fix(core):`, `feat(api):`, and `docs:` are
recommended but optional.

Describe:

- the problem and the chosen behavior;
- the validation commands and results;
- effects on public APIs, configuration, persistence, security, or operations;
- any changed contracts and their user impact.

Do not include credentials, generated build output, editor state, or unrelated formatting changes.

## Developer Certificate of Origin

Every non-merge contribution commit must include a `Signed-off-by` trailer matching its author.
The check also accepts Dependabot’s alternate sign-off (`dependabot[bot] <support@github.com>`)
for its canonical GitHub author email; unsigned bot commits are not exempt. The check verifies trailers,
not author authentication. For human contributions, the trailer certifies the
[Developer Certificate of Origin 1.1](https://developercertificate.org/): you created the contribution or have the right
to submit it under this project's license.

Create the trailer with `git commit --signoff` or `git commit -s`. Add it to an existing commit with
`git commit --amend --signoff`. Contributions are licensed under the repository's
[Apache License 2.0](LICENSE).
