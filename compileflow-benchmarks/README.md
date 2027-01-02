# CompileFlow Benchmarks

This module uses JMH to measure CompileFlow performance. Keep the scenario, settings, environment, and raw output with each result so another reader can reproduce and interpret it.

The suite measures first and repeated execution, concurrent calls, TBBPM and BPMN, and Durable compiler and execution paths. Durable benchmarks separate work without database I/O from transactions on a real PostgreSQL database. Comparisons use either handwritten Java or another CompileFlow execution path. The small TBBPM/BPMN steady-state benchmarks and the TBBPM first-execution benchmark run both `COMPILED` and `INTERPRETED` with the same inputs.

## Quick start

Run these commands from the repository root with a full JDK:

```bash
# 1. Build the benchmark module and its reactor dependencies.
./mvnw verify -Pbenchmarks -pl compileflow-benchmarks -am

# 2. Run a single benchmark class:
java -jar compileflow-benchmarks/target/compileflow-benchmarks.jar \
    -rf json \
    -rff compileflow-benchmarks/target/jmh-result.json \
    TbbpmExecuteBenchmark
```

A completed measurement prints JMH's result table and writes the raw samples to
`compileflow-benchmarks/target/jmh-result.json`. Keep that file with the command and environment details.

## Benchmark suite

| Benchmark class | Mode | What it measures | Baseline |
| --- | --- | --- | --- |
| `BaselineJavaBenchmark` | Throughput | Handwritten `value + 2` | Direct Java |
| `TbbpmExecuteBenchmark` | Throughput | TBBPM exact-Version calls after loading | Direct Java |
| `BpmnExecuteBenchmark` | Throughput | BPMN exact-Version calls after loading | TBBPM equivalent |
| `CompileFlowFirstExecutionBenchmark` | SingleShotTime | First definition execution in a fresh fork | Independent fork samples |
| `CompileFlowConcurrentExecuteBenchmark` | Throughput | Four-thread exact-Version execution | Single-thread execution |
| `CompileFlowAliasExecuteBenchmark` | Throughput | Four-thread stable and canary Alias routing | Concurrent exact-Version calls |
| `ProcessCallExecuteBenchmark` | Throughput | Process-call chains at depths 0, 1, and 4 | Depth 0 |
| `OperationGateBenchmark` | Throughput | Lifecycle admission counters and locks | `AtomicBoolean` state read |
| `StructuredGatewayCodeGenerationBenchmark` | Average time | Parsing, graph analysis, and source generation | Matching graph shape and size |
| `DurableProcessRuntimeLoadBenchmark` | SingleShotTime | Uncached Durable compiler subpath | Matching node count |
| `DurableMachineAdvanceBenchmark` | Average time | Prepared state-machine execution without Store I/O | Matching scenario |
| `DurableTurnCheckpointBenchmark` | Average time | Real worker checkpoint and optional emission projection, without database I/O | Matching backend, state and frontier count |
| `DurablePostgresBoundaryBenchmark` | Sample time | Run, Wait, Timer, Effect, and Outbox transactions | Each transaction's distribution |

`OperationGateBenchmark` compares exact cache-line-striped counters, `LongAdder` counters whose sum is not an atomic
snapshot, shared atomics, and a fair read lock. Its `AtomicBoolean` baseline only checks whether the gate is closed;
it does not wait for admitted operations to finish. The Durable compiler subpath benchmark uses 50, 200, 1,000, and
5,000 nodes. The state-machine benchmark uses sequence-64, loop-64, Parallel-8, and Inclusive-8 scenarios.
See Methodology below for what each timed region includes.

The engine steady-state benchmarks default to 5 warmup iterations × 2s, 5 measurement iterations × 5s, and 1 fork.
`OperationGateBenchmark` and the workflow sweeps use their own shorter settings. The first-execution benchmark performs
one un-warmed measurement in each of 10 independent forks. Override settings with `-wi`, `-i`, `-f`, `-r`, and `-t`.

### Execution mode comparison

`TbbpmExecuteBenchmark`, `BpmnExecuteBenchmark`, and `CompileFlowFirstExecutionBenchmark` expose
`runtimeMode=COMPILED,INTERPRETED`. Omit `-p` to run both, or select one with `-p runtimeMode=COMPILED`. The scheduled
workflow records separate raw files for each mode and verifies that both sets are present with the intended parameter.
Other benchmark classes retain their documented runtime configuration.

Compare preparation and repeated execution separately. For a measured workload, a useful cost estimate is
`firstExecutionCost + (invocations - 1) * hotExecutionCost`; use matching units and report uncertainty. A break-even point
exists only when one mode costs more on first execution but less on subsequent calls. These arithmetic
flows include a QL script, so they do not isolate class method dispatch or establish a general application threshold.

Engine execution benchmarks use the normal runtime load timeout. To diagnose timeouts on a busy host, pass
`-jvmArgsAppend '-Dcompileflow.benchmarks.runtimeLoadTimeout=PT2M'` to JMH. This optional ISO-8601 duration changes
only how long the benchmark engine waits for runtime loading. First-execution measurements still include loading,
and failed loads still invalidate the sample. Record the override with the JVM arguments and compare only runs with
matching settings. The scheduled workflow keeps the engine default.

### Allocation per warm execution

Build each revision separately. Run this command once per JAR, keeping each JSON file with the source revision,
JDK version, machine and load information. Keep the worker count, heap and JVM flags identical across runs.

```bash
java -Xmx128m -XX:ActiveProcessorCount=2 -jar compileflow-benchmarks/target/compileflow-benchmarks.jar \
  '(Tbbpm|Bpmn)ExecuteBenchmark.execute$' \
  -wi 3 -w 1s -i 4 -r 1s -t 1 -f 2 -prof gc -foe true \
  -rf json -rff compileflow-benchmarks/target/warm-execute.json \
  -jvmArgs '-Xms192m -Xmx192m -XX:ActiveProcessorCount=2'
```

Both benchmarks load an exact version and check the result in setup. Each measured call allocates an input map,
executes the process, and returns its output. Match results by benchmark and `runtimeMode`. Expect four combinations,
each with two forks and four samples per fork. Compare `gc.alloc.rate.norm` in B/op and retain the raw samples.
`gc.alloc.rate` measures bytes per unit of time and can increase as throughput rises. The single-thread throughput
score does not measure request latency or concurrent capacity. Measure those separately with representative traffic.

The [performance workflow](../.github/workflows/performance.yml) archives a separate profiled run per mode in
`jmh-allocation-COMPILED.json` and `jmh-allocation-INTERPRETED.json`. The verifier's `--require-allocation` option
requires a nonnegative B/op sample for every measured iteration and checks the reported average against the samples.
Throughput measurements run separately with the profiler disabled.

### Durable PostgreSQL boundaries

The Durable benchmark requires a disposable PostgreSQL database. It cleans the database's `public` schema and therefore
requires an explicit destructive-test opt-in:

```bash
export COMPILEFLOW_DURABLE_BENCHMARK_JDBC_URL=jdbc:postgresql://127.0.0.1:5432/compileflow_benchmark
export COMPILEFLOW_DURABLE_BENCHMARK_USERNAME=compileflow_benchmark
export COMPILEFLOW_DURABLE_BENCHMARK_PASSWORD='replace-me'
export COMPILEFLOW_DURABLE_BENCHMARK_ALLOW_CLEAN=true

java -jar compileflow-benchmarks/target/compileflow-benchmarks.jar \
  -rf json \
  -rff compileflow-benchmarks/target/jmh-durable-postgres.json \
  -t 1 -wi 2 -i 3 -w 1s -r 2s -f 1 \
  -p snapshotBytes=16384 \
  DurablePostgresBoundaryBenchmark
```

Use a dedicated database and database account. Never point this benchmark at a shared or production database: it clears the `public` schema.

The benchmark applies the complete Durable migrations and measures real Run, Effect, and Outbox transactions, including lease checks against database time. Payloads are synthetic Store envelopes, so the measurements exclude runtime snapshot serialization.

Each Start and Wait completion uses a unique identity. Preparing claims, Waits, and Effects, and completing a claim afterward, are outside the corresponding timed operation. When a runnable Run is claimed again, its resolved occurrences are consumed by the next Turn commit.
The measured Run, Effect, and Outbox acquisition operations report the latency of a successful claim, including retries when concurrent workers temporarily leave no unlocked work. Retries stop after at most 256 attempts or five seconds between attempts; a persistent empty claim or interruption fails the benchmark. No additional work is created inside a measured claim.
`snapshotBytes` defaults to a 16 KiB, 64 KiB, 256 KiB, and 1 MiB matrix. Pin one value
when comparing transaction types, then use the matrix to inspect payload-size sensitivity. The scheduled workflow also
runs Start, Run claim, and Effect reconciliation at 1/4/16/32 threads; this is a contention trend, not a capacity claim.

## Methodology

### Engine execution

The arithmetic flow has three nodes (`start → scriptTask → end`) and computes `value + 2`. TBBPM uses `flows/hello.bpm`; BPMN uses the equivalent `flows/hello.bpmn` with QL scriptFormat. The baseline calls a handwritten method that performs the same arithmetic.

Steady-state benchmarks load one immutable version during setup and execute that exact reference. Each operation creates a fresh request-variable map, matching the baseline and avoiding shared mutable input across threads. These forks warm up the JIT before measurement.

The first-execution benchmark creates the engine before timing and executes one definition without a warmup call. Timing includes resource loading, parsing, validation, runtime preparation, and execution. Compiled mode generates, compiles, and loads a process class; interpreted mode still prepares expressions and registered scripts as required.

The Process call benchmark loads a leaf before its exact-version parents. It compares a no-call control with one- and four-call chains. Every Process is otherwise a minimal start-to-end flow, so the result measures call-graph resolution and nested invocation rather than business actions.

### Durable compiler subpath and Machine execution

`DurableProcessRuntimeLoadBenchmark` constructs the compiler and immutable definition before timing. Each fork measures one uncached path through TBBPM XML parsing, semantic normalization, Machine lowering, Java generation, javac, class loading, and program construction. The parser's XML Schema validation is included. The benchmark calls the semantic frontend directly, bypassing the production semantic compiler's TBBPM model and format-specific semantic validation. The production runtime manager's dependency preparation is also outside the measured path. Store I/O, Run admission, and database transactions are also excluded. Report this result as a compiler subpath cost and publish the `nodes` parameter with every result.

The Machine benchmark prepares and compiles a fixed scenario during trial setup. Each measured operation starts with fresh execution state and executes the compiled Program to completion, with a fresh budget for each Turn. Timing includes replayable Action calls and the coordinator Turns needed by structured gateways.

It excludes preparation, javac, class loading, Store I/O, Run admission, and PostgreSQL. Publish the `scenario` parameter and compare identical scenarios.

### Durable worker checkpoints

`DurableTurnCheckpointBenchmark` complements the Machine-only and real-PostgreSQL benchmarks. It calls the actual
`DurableTurnWorker.runOnce()` on a retained whole-Run continuation and advances exactly one original frontier.
Trial setup loads the model through the production runtime manager, executes the real fork when requested, and verifies
that the checkpoint preserves all input state and frontier identities. A failed or empty claim is rejected as a sample.

Parameters are `runtimeMode=COMPILED,INTERPRETED`, `frontiers=1,32`, `stateChars=1024,65536`, and
`emissions=false,true`. The state is a shared ASCII string retained across the fork; it does not simulate independent
large mutable values in every branch. The value codec's existing shared-baseline encoding remains active. The parameter
is logical state characters, not encoded envelope size. The validation test prints the actual input/output continuation
bytes for every combination.

The timed region includes resetting a capturing Store adapter, claim and lease adapter calls, cached runtime resolution,
whole-Run decoding, one replayable Action, checkpoint encoding, and a capturing commit. With emissions enabled it also
includes the worker's original/next-state projection and a minimal callback that checks identity/shape and returns one
constant one-byte fact. Both arms use the same operation and Store adapter. The adapter accepts the original lease and
captures the commit; it performs no SQL, network I/O, durable write, WAL flush or publication delivery. Compilation,
Run admission, result validation, and lease-thread shutdown are outside the timed region.

Start with a bounded smoke rather than running every parameter combination:

```bash
java -jar compileflow-benchmarks/target/compileflow-benchmarks.jar \
  DurableTurnCheckpointBenchmark.checkpointTurn \
  -p runtimeMode=COMPILED,INTERPRETED -p frontiers=32 -p stateChars=65536 -p emissions=false,true \
  -t 1 -f 2 -wi 1 -w 500ms -i 3 -r 500ms -jvmArgs '-Xms256m -Xmx512m' -prof gc -foe true \
  -rf json -rff compileflow-benchmarks/target/jmh-durable-checkpoint-smoke.json
```

This short smoke checks that measurement works; it is not a stable capacity or tail-latency baseline. Report time in
microseconds per one-step Turn, allocation in bytes per operation (`gc.alloc.rate.norm`), actual continuation bytes,
warmup and measurement settings, and variation across forks. To measure emission overhead, compare runs with the same
parameters and continuation sizes. Use the PostgreSQL benchmark for database transaction costs.

### Result validation and output

Arithmetic benchmarks verify `42` during setup, or during the measured call for first execution. Call-chain benchmarks require successful execution; Machine benchmarks require successful completion. PostgreSQL benchmarks treat a rejected fenced write as a failure, both during measured operations and during claim completion. A failed operation must not become a performance sample.

Results are written as JSON under `compileflow-benchmarks/target/`. Durable sample-time results include percentile distributions for boundary transactions. Publish the snapshot size, thread count, database version, and topology with the raw result.

To inspect contention in Alias execution, run `CompileFlowAliasExecuteBenchmark` with `-t 1`, `-t 4`, `-t 16`, `-t 32`, and `-t 64`. Add `-prof gc` to investigate the canary routing-key digest or other allocation costs.

## Scope and limitations

- "First execution" is not JVM or application startup. JVM launch and engine construction are outside the timed
  operation.
- The concurrent benchmark is a closed-loop, saturated four-thread throughput test. It is not an open-loop production
  latency or tail-latency test.
- JMH allocation profilers are useful for diagnosis, but allocation rate is not retained heap. Publish retained-memory
  claims only from a separately described lifecycle test with an explicit reachability and GC protocol.

## Reporting results

When you publish benchmark results, include:

1. The exact JMH command line
2. The JDK distribution and version (`java -version`)
3. The OS, CPU model, and RAM
4. The CompileFlow commit hash
5. The raw JSON output (`-rf json -rff ...`)

For an uncommitted working tree, the base commit is insufficient to identify the measured implementation. Archive the
tested sources, including untracked files, and record their content hashes together with the benchmark JAR hash. Label
the result as a working-tree measurement. Keep compilation, tests, and other benchmark runs out of the measurement
window; record any remaining shared-host load as a limitation.

Keep first-execution and steady-state results separate. The first-execution benchmarks require zero warmup and one
measurement per independent fork; increasing iterations in the same fork changes what is being measured. Validate raw
results with `scripts/verify_jmh_results.py`, including expected methods, measurement mode, forks, iterations, thread
counts, and parameters, before using them as a comparison baseline. A baseline records observations, not a release performance threshold.

Do not publish a single-number speedup claim without the above context and the corresponding raw results.

Automated measurements on shared CI runners are regression signals, not publication-quality benchmarks. Compare runs
only when the runner class, JDK, JVM flags, database image, parameters, and JMH settings match. Use repeated runs and
score uncertainty rather than a single measurement. Capacity claims require controlled, dedicated hardware.

Benchmarks are not part of the default reactor. The `-Pbenchmarks` profile in the root `pom.xml` adds this module.
