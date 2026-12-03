# Standalone Java example

[中文](README.zh-CN.md)

This example calls CompileFlow from a plain Java application. It calculates the price of three 500-cent items with a 10% discount: `3 × 500 × 0.9 = 1,350` cents. The Maven application uses the CompileFlow BOM and the TBBPM/BPMN modules, without a CompileFlow parent, Spring container, or database.

Use a full JDK 17, 21, or 25 with `jdk.compiler`. The example targets Java 17. Check that `java -version` and
`./mvnw -version` use the same supported JDK (see [Quick Start](../../docs/en/quick-start.md#prerequisites)).
The source-checkout command below uses Python 3.12; the copied standalone application uses your own Maven installation.

## Verify from a source checkout

This command builds the SDK and runs the packaged quote example and resource lifecycle probe. Run it from the repository root (use a separate checkout if another build is running, because the script runs Maven `clean`):

```bash
python3.12 scripts/verify_bom_consumers.py --case standalone --output /tmp/cf-standalone-evidence
```

The script installs the current BOM and Java SDK modules, copies the example outside the checkout, then packages and launches it. A successful run prints this summary in the terminal:

```text
Verified packaged standalone Java consumer: four format/runtime cases
Verified 1 consumer dependency graphs; evidence: /tmp/cf-standalone-evidence
```

The application output is saved to `/tmp/cf-standalone-evidence/standalone/java.log`. It includes:

```text
CF_STANDALONE_CASE COMPILED TBBPM totalCents=1350 actions=8
...
CF_STANDALONE_SUCCESS cases=4 invalidPreflights=2 closedRejections=2 actions=32
```

Each of the four format/runtime cases first verifies `totalCents=1350`, then checks five additional valid quotes and two
quotes whose final amounts exceed `Integer.MAX_VALUE`. The checks cover wide intermediate subtotals and percentage
multiplication, a full discount, and truncation to whole cents. The cases pair TBBPM and BPMN with `COMPILED` and
`INTERPRETED`, for 32 business calls in total. After the checks, the application closes its engines and exits.
The example checks that neither preflight of valid or invalid definitions nor warmup of the valid definitions invokes the pricing action.
Each execution must call the business component and notify the listener exactly once. Execution must be rejected
after the engine closes.

## Use the SDK in a standalone application

After the verification command has installed the SDK, copy this directory outside the repository. Keep the POM and `src/`; omit `target/` and verification output. To use an available release instead of the installed snapshot, pass `-Dcompileflow.version=...` to Maven.

From the copied application's directory, package and launch it with Maven and a full JDK:

```bash
mvn -B package org.apache.maven.plugins:maven-dependency-plugin:3.11.0:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=runtime-classpath.txt
java -cp "target/standalone.jar:$(cat runtime-classpath.txt)" \
  com.alibaba.compileflow.examples.standalone.StandaloneConsumer
```

This launch command uses the Unix classpath separator. The verification script selects the separator for the current platform.

## Call existing application objects

The same application JAR contains `BorrowedComponentsConsumer`, which shows how to call objects already created by
your application. After packaging the copied application as above, run:

```bash
java -cp "target/standalone.jar:$(cat runtime-classpath.txt)" \
  com.alibaba.compileflow.examples.standalone.BorrowedComponentsConsumer
```

`components` is an application-provided `ProcessComponentResolver`: it finds existing business objects by name and type.
For each runtime mode, the program creates two engines through `ProcessEngineFactory.create(config, components)`.
Each engine maps the same business name to a different existing object, which has no no-argument constructor.
The program checks that each `bean` action resolves its `bean` name to its engine's object and that the second engine still works
after the first closes. The application retains responsibility for closing the resolvers and business objects.

Without a resolver, an engine created by `create(config)` returns a failed result with `CF_CONFIG_003` for this action.
The program checks both `COMPILED` and `INTERPRETED` modes and prints `CF_BORROWED_COMPONENT_SUCCESS` after all checks pass.

The program uses public APIs and requires no Spring container. Its business objects are not extensions and are absent
from the Common extension service file. The quote verification command does not run this program or the member quote example below. Run them separately with the commands in this guide.

## Complete member quote protocol example

Both definitions of `example.memberQuote` run independently with the ordinary `ProcessEngine` API. Supply the quantity (`units`) and the unit price (`unitPriceCents`). All amounts are in cents. [Complete TBBPM](src/main/resources/flows/member-quote.bpm) · [Complete BPMN](src/main/resources/flows/member-quote.bpmn)

1. The `class` action constructs `PricingService` and calls `quote(units, unitPriceCents, 0)` by matching each input target to the Java parameter name.
2. An exclusive gateway checks membership and subtotal. Members with a subtotal of at least 1000 cents receive a 10% discount from the host-provided `memberPricing` bean. The default branch keeps the original subtotal.
3. The branches join and a Java script adds shipping, returning `totalCents`. Omitting `member` and `shippingCents` uses the defaults `false` and `0`.

Run the following command from the example directory using the JAR and classpath built above.

```bash
java -cp "target/standalone.jar:$(cat runtime-classpath.txt)" \
  com.alibaba.compileflow.examples.standalone.MemberQuoteExample
```

The [entry point](src/main/java/com/alibaba/compileflow/examples/standalone/MemberQuoteExample.java) registers the bean and checks four quotes per format in both compiled and interpreted modes. Three units at 500 cents with 100 cents shipping cost 1600 cents at the standard rate and 1450 cents for a member. Member subtotals of 999 and 1000 cents with shipping omitted return 999 and 900 cents respectively.

## How the example uses the engine

The flow declares a `class` action for the public `PricingService.quote` instance method. `PricingService` exposes a public no-argument constructor, and the adapter calls `new PricingService().quote(...)`. `QuoteListener` implements `ProcessEventListener` and declares `@ExtensionRealization`. The application JAR's standard service declaration lists the listener, which the framework discovers and creates. Its `support` method selects quote execution events; the example checks that every execution reaches the listener exactly once.

The listener is listed in `src/main/resources/META-INF/services/com.alibaba.compileflow.common.extension.Extension`.
Ordinary Maven resource packaging includes this file; no extension-specific build plugin or processor is required.

The example creates one engine per execution mode and uses it for both formats, then closes the engine. A long-running application should likewise reuse its engine across requests.

## What the verification records

This section is for contributors checking the packaged SDK's independence from the repository build.

The public example runs with its application JAR and the SDK JARs resolved by Maven. Its classpath contains no test classes or module build directories from the checkout. The script verifies the standard extension service declaration and checks that the application JAR contains no resource probes.

The resource probe lives under `src/test` and is packaged separately as `standalone-tests.jar`. The script launches it in a second JVM with the same SDK JARs. Its declared listener is constructed by the framework and must close exactly once. The probe also verifies that the original engine threads terminate, generated runtime loaders are reclaimed, and application-owned business components, class loaders, and executors remain usable after the engine closes.

Dependencies stay in a Maven repository outside the source tree. Both launches check the classes packaged in each JAR and the actual JVM `CodeSource`. Implicit classpaths in JAR manifests are rejected.

The output directory's `standalone/` subdirectory records the temporary workspace path, copied-source hashes, dependency tree, JDK version, JAR sizes and hashes, and both JVMs' commands and `CodeSource` values. `java.log` contains the public example output; `probe-java.log` contains the resource probe output.

The full consumer check also runs this example when `--case` is omitted. Use `--skip-install` only immediately after installing the Java SDK artifacts from the same checkout. Use `--settings`, `--local-repository`, or `--offline` to select Maven settings, a dependency repository, or offline execution.
