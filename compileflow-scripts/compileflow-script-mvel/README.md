# CompileFlow MVEL Script Executor

Add this optional module to evaluate MVEL 2 expressions in trusted script actions. The engine discovers the
`mvel` executor from the JAR's service declaration. Import the [CompileFlow BOM](../../compileflow-bom/README.md)
and add the dependency to the application that runs the flow.

```xml
<dependency>
    <groupId>com.alibaba.compileflow</groupId>
    <artifactId>compileflow-script-mvel</artifactId>
</dependency>
```

## Use in a flow

This TBBPM action reads the process variable `label` under the local name `text` and writes the
expression result to `totalLength`. With `label = " tea "` and `quantity = 2`, the result is `6`.

```xml
<action type="script" language="mvel">
    <input source="label" target="text" dataType="java.lang.String"/>
    <input source="quantity" target="count" dataType="java.lang.Integer"/>
    <output target="totalLength" dataType="java.lang.Integer"/>
    <code>text.trim().length() * count</code>
</action>
```

In BPMN, set `scriptFormat="mvel"` on the script task, put the expression in `<script>`, and declare
its inputs and output in `<extensionElements>` with `cf:input` and `cf:output`.

## Expression and execution policy

Write one expression using its declared input names, scalar literals, arithmetic, comparisons, boolean
operators, `contains`, or a ternary expression. A single trailing semicolon is optional. Expressions can
navigate properties, index input values, and call methods on mapped values. Use the action's output mapping
to return a result. The parser accepts up to 128 levels of nesting. Imports, constructors, assignments, and
statement blocks are outside this executor's expression syntax.

Use decimal number literals. Integer literals must fit a signed 64-bit value, including
`-9223372036854775808`. Leading-zero forms such as `010`, `08`, and `0e1` are rejected; write `0.0e1`
for zero with an exponent. Decimal and exponent forms follow MVEL's floating-point behavior: `-0.0`
keeps its sign, and overflow such as `1e309` produces positive infinity.

Preflight and runtime preparation check CompileFlow's expression grammar and declared input names. MVEL's own compilation is deferred to evaluation because it can initialize host classes. Passing strict preflight does not guarantee that MVEL compilation or execution will succeed. At execution time, MVEL resolves accessors and methods against the actual input values.

A prepared program is owned by its engine's executor. Concurrent evaluations use separate compiled expressions because MVEL specializes its accessors during execution. Each prepared program retains at most one idle compiled expression for reuse; it does not share an expression between simultaneous evaluations.

Use reviewed expressions from trusted authors. Getters and methods execute with the application's
permissions and receive the actual input objects. The author must keep those objects read-only and account
for any external behavior of the methods invoked. The executor provides no sandbox or hard execution timeout.
Durable replayable actions also require deterministic expressions and input methods.
