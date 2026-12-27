# Check, run, test and compare flows locally

[中文](README.zh-CN.md)

Use a full JDK 17, 21 or 25 and a POSIX shell from the repository root. The launcher builds this checkout's Java engine with the Maven Wrapper. It needs Maven repository access on first use. Local flow execution needs no server, Spring container or database.

Runner classes and jars go under each module’s `target/local-runner/` directory so checking a flow does not overwrite classes used by the application or test suite.

Use trusted XML, classes and extensions only. These commands load code into your JVM. `check` prepares the runtime without invoking business actions. `run` checks first and then executes real actions with your permissions. **`test` runs each case twice**. Use isolated dependencies and test data. Avoid sensitive inputs in command history.

## Try a two-file quote

```bash
./cf demo
./cf demo --input '{"customerTier":"PLATINUM"}'
```

[The quote](quote.bpm) supplies 1,500 cents and a Gold membership to the [order example's pricing flow](../spring-boot-order-fulfillment/src/main/resources/flows/order-pricing.bpm). The first command returns `{"discountCents":150,"payableCents":1350}`. The second changes only the membership to Platinum.

To check the same graph without executing it, or try Platinum pricing, point `CF_CLASSPATH` at the directory containing `flows/`.

```bash
resources=examples/spring-boot-order-fulfillment/src/main/resources
CF_CLASSPATH="$resources" ./cf check TBBPM example.quote examples/flow-runner/quote.bpm
CF_CLASSPATH="$resources" ./cf run TBBPM example.quote examples/flow-runner/quote.bpm \
  --input '{"subtotalCents":1500,"customerTier":"PLATINUM"}'
```

Platinum returns `{"discountCents":300,"payableCents":1200}`. Omit the classpath to see a missing dependency. The root passes `LINT`, then `RUNTIME_CHECK` fails with `CF_RESOURCE_001` at `priceOrder` and exits with status 1.

## Run regression cases on both backends

Use `./cf test TBBPM|BPMN CODE XML_FILE --cases JSON_FILE` for repeatable flows. The
[quote cases](quote.cases.json) cover the default, Platinum, no discount and whole-cent rounding.

```bash
CF_CLASSPATH=examples/spring-boot-order-fulfillment/src/main/resources \
  ./cf test TBBPM example.quote examples/flow-runner/quote.bpm \
  --cases examples/flow-runner/quote.cases.json
```

Expect `{"passed":4,"failed":0}` on stdout. Each case counts once. To try a failure, copy the cases file,
change the first expected discount from 150 to 151 and pass the copy to `--cases`. Case 1 reports
`OUTPUT_MISMATCH` on both backends. The command finishes the other cases, prints `{"passed":3,"failed":1}`
and exits with status 1.

For CI, append `--junit` and redirect standard output to an XML file.

```bash
CF_CLASSPATH=examples/spring-boot-order-fulfillment/src/main/resources \
  ./cf test TBBPM example.quote examples/flow-runner/quote.bpm \
  --cases examples/flow-runner/quote.cases.json --junit > quote-tests.xml
```

Each case appears once. `case-1` is the first entry in the file. Its `system-out` lists both `COMPILED` and `INTERPRETED` outcomes. Mismatches and trigger stops count as `failures`. Preflight, execution and serialization errors count as `errors`. Collect the report on failure and preserve the nonzero exit code. Invalid arguments or cases return 2 without XML, so the redirected file may be empty.

Reports omit case names, values and business exception messages. The `test` command discards action logs written to Java standard streams. Applications still control their own files and external logging.

A minimal cases file looks like this.

```json
[
  {"name":"gold", "input":{}, "expected":{"discountCents":150, "payableCents":1350}}
]
```

- Supply a UTF-8 JSON array of 1 to 256 cases, up to 1 MiB. Each case has exactly three fields. `name` must be a nonblank string, unique after trimming. `input` and `expected` must be objects. Duplicate keys anywhere and trailing documents are rejected.
- The runner reads every case and preflights the graph on both backends before invoking actions. If either check fails, all cases count as failed and no actions run.
- Each case runs first on the compiled engine and then on the interpreted engine, with independent input copies. Both must finish with the complete expected output. Object key order is immaterial, array order matters, and numbers compare by value. Strings, numbers, booleans and nulls are distinct.
- A trigger, execution error, unserializable output or mismatch fails the case. Stderr identifies the case by its 1-based position and reports each backend's status. Runner diagnostics omit case names, values and business exception messages. Application code controls its own logging.

Actions can write to the same external system twice, even after one backend fails. The engines share the JVM and
external dependencies across cases. The runner does not roll back changes or persist trigger continuations.

## Compare two versions

The [candidate pricing flow](compare/candidate/flows/order-pricing.bpm) raises the Gold discount from 10% to 20% at 1,500 cents. The quote XML stays the same. The demo uses six sample orders and shows their names and changed values.

```bash
./cf compare --demo
./cf compare --demo --html > quote.html
./cf compare --demo --require-call-coverage --json > review.json
```

The report identifies the changed definition at `priceOrder`. Gold orders of 1,500 and 1,501 cents now cost 1,200 and 1,201 cents. All six cases pass because the [cases file](compare/quote.json) explicitly expects both changes. To see a regression, copy the file, remove the two `expectedAfter` properties and pass your copy to the command below. The same two orders now fail and the command exits with status 1.

In the public sandbox or a connected Workbench, open **Operate → Processes → Review changes** and select `review.json`. At `priceOrder`, choose “Show matching cases” and then “Changed outputs”. The [quote process](compare/quote.bpm) skips pricing on free orders. Five of six orders visit pricing, and only two change price. Expand the field differences to check the amounts. You can also apply the same filters in `quote.html`.

**Check coverage in CI.** With `--require-call-coverage`, each changed call site must have at least one observed hit on every side where it exists. Added calls need a candidate hit and removed calls need a baseline hit. Try keeping only the last, free order. Its expected output still passes, but the coverage check exits with status 1 and retains the report. Without this option gaps are informational. This check covers changed call sites only. Continue to assert business results separately.

```bash
unset CF_CLASSPATH
sample=examples/flow-runner
./cf compare TBBPM example.quote "$sample/compare/quote.bpm" "$sample/compare/quote.bpm" \
  --cases "$sample/compare/quote.json" \
  --before-resources examples/spring-boot-order-fulfillment/src/main/resources \
  --after-resources "$sample/compare/candidate" --json
```

- Supply the same model type (`TBBPM` or `BPMN`) and code for both files. Put the baseline first. Each optional resource directory supplies dependencies for one side. For common dependencies only, omit both directories and use `CF_CLASSPATH`. The launcher rejects mixing these options. The demo ignores `CF_CLASSPATH`.
- Use the `test` case format above. Only `compare` accepts an additional `expectedAfter` object. It replaces the entire expected output for the candidate. By default both sides must match `expected`.
- Both definitions must pass graph preflight in both modes before any case runs. **Each case runs four times in one JVM**, baseline then candidate, compiled then interpreted. Use trusted, repeatable actions with isolated test data. There is no sandbox or rollback. Keep definitions, classes and dependencies fixed for the entire comparison.
- `CHANGED` and `UNCHANGED` describe observed outputs. Pass or failure is independent and checks each side against its expected output. A trigger, execution failure, invalid output or disagreement between modes makes the comparison `INCOMPLETE` and fails that case. Failed cases return exit status 1 with a report. Invalid arguments or cases return 2. Failed preflight returns 1 without a report.
- Choose text (default), `--json` or a self-contained bilingual `--html` report. Names and values are omitted by default. `--show-values` includes case names and changed top-level output values, including any nested data. JSON stores each such value as JSON text to preserve large integers. A missing field has no key, while an explicit null is the string `"null"`. Review identifiers, field names and application logs before sharing.
- Definition SHA-256 digests describe source bytes at preflight. Calls include statically declared branches, even those never taken by these cases. Application compatibility and release decisions remain with the host. Results cover only the inputs tested.
- In the JSON report (`schemaVersion: 1`), `cases[].beforeCalls` and `afterCalls` are sorted, unique, zero-based indexes into `calls`. They identify observed sites without implying order, multiplicity or causation. An empty array confirms no visits. A null means unverified, including failed execution, incomplete events, disagreement across modes or multiple sites in one caller matching an executed child definition. An output mismatch can still have observed calls. `coverageGaps` counts changed sites lacking evidence. `requireCallCoverage` indicates whether the check was required.
- Workbench reads the file locally without uploading it or invoking actions. The viewer accepts UTF-8 JSON up to 5 MiB, 2,048 call sites, 256 cases and 4,096 changed fields per case. It checks format and counts. Verify the report's origin separately.

## Check business rules independently

A case gives a price for one order. A rule can ask whether the extra discount stays within 150 cents throughout an interval. Let the owner of that requirement maintain the rule separately. Even if someone edits both the flow and `expectedAfter`, the check generates its own inputs and measures actual outputs.

`./cf compare --demo` uses the [promotion rules](compare/acceptance.json) for Gold and Platinum orders from 1,499 through 1,510 cents. Those 24 samples say nothing about a 10,000-cent order. Keep the same flows and six cases and apply the [stricter rules](compare/limits.json).

```bash
./cf compare --demo --contract examples/flow-runner/compare/limits.json --html > limits.html
```

Expect exit status 1. Open the report. All six cases pass, yet 13 independent samples expose eight violations of three rules.

| Observation | What to review |
| --- | --- |
| As the subtotal rises from 1,499 to 1,500, the price drops from 1,350 to 1,200. | Cases #1 and #2 explicitly require this drop. Resolve the conflicting requirements before trying to make the price nondecreasing. |
| At 1,505 the discount rises from 150 to 301, an increase of 151. | The six cases omit this input. All six amounts from 1,505 through 1,510 exceed the limit. |
| At 10,000 the price falls from 9,000 to 8,000. | The extra discount is 1,000. Capping the increase at 150 can fix both budget checks while leaving the threshold conflict visible. |

To check just the discount limit near the threshold, save the following as `budget.json` and pass it to `--contract`. Use the same units as the workflow.

```json
{
  "schemaVersion": 1,
  "model": "TBBPM",
  "code": "example.quote",
  "probes": [{
    "id": "gold-budget",
    "input": {"customerTier": "GOLD"},
    "vary": {"field": "subtotalCents", "from": 1499, "to": 1510, "step": 1},
    "rules": [{"kind": "MAX_INCREASE", "field": "discountCents", "limit": 150}]
  }]
}
```

| Rule | Passing condition for a top-level output field |
| --- | --- |
| `MAX_INCREASE` | Candidate minus baseline ≤ `limit` |
| `MAX_DECREASE` | Baseline minus candidate ≤ `limit` |
| `UNCHANGED` | Equal JSON values across versions. Numbers compare by value. Explicit `null` differs from a missing field. |
| `NON_DECREASING` | Requires `vary`. For every consecutive pair in increasing input order, the candidate output must stay level or rise. |

- Use a UTF-8 JSON file up to 1 MiB. Model and code must match the command. Unknown fields, duplicate keys and trailing documents are rejected. Supply 1 to 32 probes with unique IDs matching `[A-Za-z][A-Za-z0-9_-]{0,63}`. Each probe accepts 1 to 16 rules with unique kind and field pairs.
- `input` is a fixed object. Omit `vary` for a single sample. Otherwise vary one top-level field absent from `input`. Use increasing signed 64-bit integer endpoints and a positive signed 64-bit step that reaches the upper endpoint exactly. Both endpoints count. Supply at most 256 generated samples in total, each up to 16 KiB after expansion.
- Numeric checks require valid numbers on both versions, including both endpoints of each adjacent pair. Only the two change limits take a nonnegative `limit`. Decimal precision is at most 1,000 digits and scale must be between −1,000 and 1,000. Missing fields, invalid types, failed execution and mode disagreement leave checks incomplete. A missing point breaks adjacency.
- Each sample runs four times, once per version and mode. Rules in a probe share the observations. Samples contribute to neither regression counts nor call coverage. Use trusted, repeatable actions and isolated data. There is no sandbox or rollback.

**Pin the rules in CI.** Set `APPROVED_CONTRACT_SHA256` to the 64 lowercase hexadecimal digits approved independently for the original file. Computing it from the candidate file in the same job defeats the check. An invalid contract or digest mismatch returns 2 before any business action runs.

```bash
./cf compare --demo --contract examples/flow-runner/compare/limits.json \
  --contract-sha256 "${APPROVED_CONTRACT_SHA256:?}" --require-call-coverage --json > review.json
```

- Read the overall `verdict`. An expected output mismatch or rule violation gives `FAIL`. Missing evidence or a required coverage gap without a known failure gives `INCOMPLETE`. Both retain a report and return 1. Passing all configured checks gives `PASS` and returns 0. Outside the demo, omitting `--contract` yields `contract: null`, meaning no independent rules were checked.
- Each rule records counts and the first example of both a violation and an incomplete check. If case expectations reproduce the first violation on the same complete inputs and relevant fields, `conflictingCases` lists their one-based numbers. An empty list means no such conflict was confirmed. Limits, input values and output values are hidden by default. `--show-values` reveals the counterexample values. The demo always shows values, so use synthetic data only.
- In Workbench, choose **Operate → Processes → Review changes**, load `review.json` and expand the input file digests. Select the original files to verify `casesSha256` and `contract.sha256` locally over HTTPS or localhost. Even whitespace and line endings affect the digest. Matching the listed digests establishes file correspondence only. Verify report origin and release authority separately.

**Review before deployment.** A pricing change in a child process can leave the quote XML unchanged. The report’s `afterDigest` covers the root source. For a [Deploy publication](../../docs/en/hot-deploy.md#publish-an-immutable-version), use the preview’s `artifactDigest()` to pin the definition and its direct version bindings. A host `ReleasePolicy` can check `ReleaseGraph.digest()` against a separate approval covering the root and every transitive version. Deploy does not import comparison reports or authorize individual executions through this policy.

## Run a Workbench download

Open **Learn → BPMN Amount Routing** in standalone Workbench and download the XML. Adjust the path if your browser saved it elsewhere.

```bash
./cf check BPMN learn.bpmn.routing "$HOME/Downloads/learn.bpmn.routing.bpmn"
./cf run BPMN learn.bpmn.routing "$HOME/Downloads/learn.bpmn.routing.bpmn" --input '{"amount":50}'
```

The default amount of 150 returns `{"route":"manual-review"}`. An amount of 50 returns `{"route":"automatic"}`. The browser simulator can help you inspect a path. This command runs the Java engine with Java and QLExpress support.

For an edited flow in standalone Designer, apply pending XML edits and choose **Local Java** to download a snapshot. Use the commands generated for that download. After changing the process, download it again. If a diagnostic contains `node=ID`, use the node locator to return to the canvas. Verify the filename and directory against your browser's download history.

To turn this example into a regression suite, download the XML from **Local Java** and select **Add case from this input**. Set the amount to 50, verify the full expected output `{"route":"automatic"}` against your business rules and choose **Confirm and add**. Add a second case with default input `{}` and expected output `{"route":"manual-review"}`. Enter `{}` explicitly when no output is expected. Select **Download cases** and copy the test command. Refresh the files and command after edits.

When revising the flow, download a new XML snapshot, choose **Append cases from file** and open the previous `*.cases.json`. Run the new XML against the old expectations first. Review any failures against the intended changes. Update expectations only where the business rule changed, download the new JSON and copy the refreshed command. Duplicate names, duplicate keys or exceeding either limit reject the entire import and preserve existing cases.

Closing the dialog or switching flows clears the list. Use synthetic data because downloads contain plain text. Update both paths if you move the files into your project.

### Review Java results in Designer

To review a saved run, open the same flow and choose **Local Java → Review saved report**. Select **Choose original cases**, open the original `*.cases.json`, then import its XML report. No download or rerun is needed. **Inspect case** shows the saved input and expected output. The report records pass or failure without returning the actual output.

To create a report for a new run, follow these steps.

1. Keep **Local Java** open after downloading the XML and cases. Select **Save and import report** and **Copy report command**. Run this command once in the repository root. It already runs both modes, so skip the ordinary test command.
2. Select **Import test report** and choose the generated `*.cases.json.xml` file. A failing case still produces a report and exit status 1. If the command failed before testing, check the terminal for invalid arguments or a build error. An empty file cannot be imported.
3. Select **Hide passed cases** to inspect each failing case under its original number. If the first amount passed but the default failed, check the flow's default value before editing the second expectation. A trigger means execution stopped before completion. A preflight error means no cases ran.

The command uses `--junit --bind-inputs`. Version 1 adds SHA-256 digests of the model, code and XML together, and the exact cases file separately. Changing a newline, reordering cases or changing an expectation invalidates the match. Import the original report from a trusted run, before CI tools reformat or merge it. The check needs Web Crypto over HTTPS or localhost. The digests reveal when two files match. They cannot authenticate the report or identify external resources, action implementations or child processes loaded at runtime.

## Verify deployment, recovery and storage

```bash
./cf verify
./cf verify --databases
./cf verify --databases --json > verification.json
```

Run as a regular user with Python 3.10+, a full JDK and local PostgreSQL server tools. The default command tests [deployment and rollback](../spring-boot-deployment/README.md), approval and [recovery after a worker crash](../spring-boot-durable-postgresql/README.md#crash-after-publication-commits).

Add `--databases` to run the Durable and Deploy storage contracts on PostgreSQL and MySQL. Start local Docker with a Unix socket. Alternatively, configure Testcontainers for Podman and set `DOCKER_HOST` to the local service's Unix socket. Allow container creation and local port mappings. The first run pulls test images. `--offline` applies only to Maven. Keep application configuration out of JVM and Maven options.

Verification creates temporary databases. The Durable MySQL runtime user can select, insert, update and delete rows. An administrator runs the migrations. Each invocation checks its own test marker, case identities and results. Missing, skipped, failed and stale reports fail verification. The launcher removes the temporary databases on exit.

For automation, use the last command and check its exit status before reading the file. With `--json`, progress goes to stderr. After verification and cleanup succeed, stdout contains one JSON object with `schemaVersion` (1), `runId`, `passed` and `suites`. The count and suite lists include only required cases, including each required parameterized invocation. The six Durable suites that run both through direct JDBC and through Testcontainers must match case for case. The JSON omits connection settings, JVM properties and test logs.

## Use your own definition

Supply the format (`TBBPM` or `BPMN`), exact process code and a UTF-8 XML file. Optional `--input` takes one JSON object for `run`. Omitted parameters keep their defaults. Explicit nulls remain null. Set `CF_CLASSPATH` to a colon-separated list of trusted resource roots or JARs for classpath calls and application classes.

`check` and `run` start a fresh engine with the default compiled backend. The runner has no installed Versions or application beans. For those flows, [enable graph preflight in the application](../../docs/en/advanced-features.md) after loading its dependencies. Checks cover statically declared calls, including conditional branches. Runtime inputs, external systems and changing dependencies still need integration tests.

The runner writes checks to stderr and completed outputs as a JSON object to stdout. `run` redirects action output from Java stdout to stderr.

| Exit | Meaning |
| --- | --- |
| 0 | The check passed, execution reached the end or all test cases passed |
| 1 | Check, execution or a test case failed. Build failures also exit nonzero |
| 2 | Invalid arguments, file or input JSON |
| 3 | `run` reached a trigger entry. No continuation was persisted |

Actions may already have run when execution stops or fails. Verify their effects before retrying.
