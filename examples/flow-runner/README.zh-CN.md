# 在本地检查、运行、测试和对比流程

[English](README.md)

准备完整的 JDK 17、21 或 25，在仓库根目录使用 POSIX Shell 执行命令。启动脚本通过 Maven Wrapper 构建当前源码，首次运行需要访问 Maven 仓库。运行本地流程无需启动服务器、Spring 容器或数据库。

命令行使用各模块的 `target/local-runner/` 目录，检查流程时不会覆盖应用或测试正在使用的类文件。

请只使用可信的 XML、类和扩展。这些命令都会向 JVM 加载代码。`check` 准备运行时，不调用业务动作。`run` 先检查，再以当前用户的权限执行真实动作。**`test` 会把每条用例执行两次**，请使用隔离的依赖和测试数据。请避免将敏感数据写进命令历史。

在独立版设计器中先应用 XML 修改，点“本地 Java”下载当前快照，使用这次下载生成的检查和运行命令。流程有改动就重新下载。终端出现 `node=ID` 时，可在同一面板定位到画布节点。浏览器更改下载目录或文件名时，需要相应调整命令里的路径。

## 运行一个包含子流程的报价

```bash
./cf demo
./cf demo --input '{"customerTier":"PLATINUM"}'
```

[报价主流程](quote.bpm)把 1500 分和金卡会员等级传给[订单示例的定价流程](../spring-boot-order-fulfillment/src/main/resources/flows/order-pricing.bpm)。第一条命令返回 `{"discountCents":150,"payableCents":1350}`。第二条命令只把会员等级改为白金卡。

要单独检查这条调用链，或把金卡换成白金卡，请把 `CF_CLASSPATH` 指向包含 `flows/` 的目录。

```bash
resources=examples/spring-boot-order-fulfillment/src/main/resources
CF_CLASSPATH="$resources" ./cf check TBBPM example.quote examples/flow-runner/quote.bpm
CF_CLASSPATH="$resources" ./cf run TBBPM example.quote examples/flow-runner/quote.bpm \
  --input '{"subtotalCents":1500,"customerTier":"PLATINUM"}'
```

白金卡的结果为 `{"discountCents":300,"payableCents":1200}`。去掉上述类路径设置，就能复现漏打包子流程的情况。主流程通过 `LINT`，随后 `RUNTIME_CHECK` 在 `priceOrder` 节点报错 `CF_RESOURCE_001`，退出码为 1。

## 用编译和解释两种模式跑回归测试

对于可以重复执行的流程，使用 `./cf test TBBPM|BPMN CODE XML_FILE --cases JSON_FILE`。[报价用例](quote.cases.json)覆盖默认金卡、白金卡、无折扣和折扣向下取整到分四种情况。

```bash
CF_CLASSPATH=examples/spring-boot-order-fulfillment/src/main/resources \
  ./cf test TBBPM example.quote examples/flow-runner/quote.bpm \
  --cases examples/flow-runner/quote.cases.json
```

标准输出应为 `{"passed":4,"failed":0}`，每条用例只计一次。要验证失败路径，可以复制用例文件，把第一条的预期折扣从 150 改为 151，再将副本传给 `--cases`。第 1 条用例在两种模式下都会报告 `OUTPUT_MISMATCH`。命令会跑完其余用例，输出 `{"passed":3,"failed":1}`，退出码为 1。

在 CI 中，把 `--junit` 放在测试命令末尾，将标准输出保存为 XML。

```bash
CF_CLASSPATH=examples/spring-boot-order-fulfillment/src/main/resources \
  ./cf test TBBPM example.quote examples/flow-runner/quote.bpm \
  --cases examples/flow-runner/quote.cases.json --junit > quote-tests.xml
```

每条用例对应一项测试，`case-1` 对应文件中的第一条。`system-out` 分别列出 `COMPILED` 和 `INTERPRETED` 的结果。输出不符或停在触发入口计入 `failures`，预检、执行或序列化异常计入 `errors`。失败时仍要收集报告，并保留命令的非零退出码。参数或用例文件无效时返回 2，不生成 XML，重定向文件可能为空。

报告省略用例名称、业务数据和异常原文。`test` 会丢弃业务动作通过 Java 标准流打印的日志。应用自行配置的文件日志和外部日志仍需单独管理。

最小的用例文件如下。

```json
[
  {"name":"gold", "input":{}, "expected":{"discountCents":150, "payableCents":1350}}
]
```

- 文件必须是 UTF-8 编码的 JSON 数组，包含 1 至 256 条用例，最大 1 MiB。每条用例必须且只能有三个字段。`name` 必须是非空白字符串，去除首尾空白后不能重名。`input` 和 `expected` 必须是对象。任何层级出现重复键、数组后还有其他 JSON 文档，都会导致校验失败。
- 命令先读完并校验全部用例，再分别预检两种模式下的流程调用图。任一模式未通过预检，全部用例计为失败，业务动作不会执行。
- 每条用例先编译执行，再解释执行，两次各用一份独立的输入。两次都必须执行到结束节点，且完整输出与预期一致。对象字段顺序不限，数组元素顺序必须一致。数字按数值比较，字符串、数字、布尔值和 null 不能混用。
- 到达触发入口、执行异常、输出无法序列化或结果不符都会使该用例失败。标准错误流按从 1 开始的用例序号报告两种模式的结果。命令的诊断信息会省略用例名称、数据值和业务异常消息。业务代码自行控制日志内容。

即使第一种模式执行失败，业务动作仍可能向同一外部系统写入两次。所有用例共享 JVM 和外部依赖。命令不会回滚业务变更，也不会持久化触发入口的后续执行状态。

## 对比两个版本

[候选定价流程](compare/candidate/flows/order-pricing.bpm)把满 1500 分的金卡订单折扣从 10% 提高到 20%。报价主流程的 XML 没变。演示使用六笔示例订单，并显示用例名和发生变化的值。

```bash
./cf compare --demo
./cf compare --demo --html > quote.html
./cf compare --demo --require-call-coverage --json > review.json
```

报告指出 `priceOrder` 调用的流程定义发生了变化。金额为 1500 分、1501 分的两笔金卡订单，实付分别变为 1200 分、1201 分。[用例文件](compare/quote.json)明确写了这两项新预期，所以六例全部通过。想看意外改价的效果，可以复制用例文件，删除两个 `expectedAfter` 属性，再把下面的 `--cases` 改为副本路径。同样两笔订单会检查失败，命令返回退出码 1。

在官网运维沙盒或连接版 Workbench 打开**运维 → 流程管理 → 变更审查**，选择 `review.json`。在 `priceOrder` 上点“查看相关用例”，再筛选“输出变化”。[报价流程](compare/quote.bpm)会让零元订单绕过定价。因此六例中有五例进入定价，只有两例改价。打开字段差异可核对具体金额。也可在 `quote.html` 中做同样的筛选。

**在 CI 中检查覆盖。** 加上 `--require-call-coverage` 会要求每个变化的调用点在存在该调用的每一侧都至少有一例实测命中。新增只看候选版，移除只看基线版。若只保留最后一笔零元订单，用例仍会通过，但覆盖检查会返回退出码 1 并保留报告。省略这个选项时只报告缺口。此条件不检查所有分支，也不能代替对业务结果的断言。

```bash
unset CF_CLASSPATH
sample=examples/flow-runner
./cf compare TBBPM example.quote "$sample/compare/quote.bpm" "$sample/compare/quote.bpm" \
  --cases "$sample/compare/quote.json" \
  --before-resources examples/spring-boot-order-fulfillment/src/main/resources \
  --after-resources "$sample/compare/candidate" --json
```

- 两份文件使用相同的模型类型（`TBBPM` 或 `BPMN`）和流程编码。先传基线文件，再传候选文件。两个资源目录可分别指定各自的依赖。只需共用依赖时，省略目录参数并设置 `CF_CLASSPATH`。启动脚本拒绝混用这两种方式。演示会忽略 `CF_CLASSPATH`。
- 复用上面 `test` 的用例格式。只有 `compare` 支持额外的 `expectedAfter` 对象，用来整体替换候选版的预期输出。默认两版都要符合 `expected`。
- 两版都必须通过编译和解释模式的调用图预检，才会开始跑用例。**每条用例在同一 JVM 中执行四次**，先基线再候选，每版先编译模式再解释模式。请使用可重复执行的可信动作和隔离的测试数据。命令不提供沙箱或回滚。对比期间请保持流程、类和依赖文件不变。
- `CHANGED` 和 `UNCHANGED` 说明实际输出是否变化。检查能否通过，取决于两版是否各自符合预期。遇到触发入口、执行失败、输出无法序列化或两种模式结果不一致，标记为 `INCOMPLETE` 并判该例失败。用例失败仍会生成报告，退出码为 1。参数或用例无效返回 2。预检失败返回 1，不生成报告。
- 可选默认文本、`--json` 或可离线打开的双语 `--html` 报告。默认省略用例名和输出值。`--show-values` 会写入用例名、发生变化的顶层输出字段值及其嵌套内容。为保留大整数精度，JSON 把每个值编码成 JSON 文本。字段缺失时没有对应键，显式空值则为字符串 `"null"`。分享前请检查标识符、字段名和应用日志。
- SHA-256 摘要反映预检时的定义文件字节。调用图包含静态声明的分支，包括用例没有走过的分支。对比结论只覆盖本次实际检查的输入。宿主应用负责判断兼容性和是否发布。
- JSON 报告使用 `schemaVersion: 1`。`cases[].beforeCalls` 和 `afterCalls` 是顶层 `calls` 的从 0 开始的索引，升序去重。它们只说明调用过哪些节点，不说明顺序、次数或因果。`[]` 表示确知未调用，`null` 表示未验证。执行失败、事件记录不完整、两种模式无法一致确认，或同一父流程的多个节点都能对应到已运行的同一个子定义时，该侧标为未验证。预期不符但执行成功仍可记录命中。`coverageGaps` 按缺少证据的变化调用点计数，`requireCallCoverage` 表示是否强制检查。
- Workbench 仅读取本地报告，不会上传文件或执行动作。界面接受 UTF-8 JSON，最多 5 MiB、2,048 个调用点、256 条用例，每例最多 4,096 个变化字段。导入会核对格式和计数，报告来源仍需使用者确认。

## 独立验收业务规则

用例回答“这笔订单应该付多少钱”。规则可以追问“整段区间内，每笔订单比原来多享受的优惠都不超过 150 分吗”。把规则交给负责业务结果的人维护。即使流程和 `expectedAfter` 同时改动，规则仍然使用自己生成的输入，检查真实输出。

`./cf compare --demo` 默认用[活动规则](compare/acceptance.json)检查 1499 至 1510 分的金卡和白金卡订单，共 24 个样本。它没有检查百元订单。保持流程与六笔回归订单不变，试试下面这份[严格规则](compare/limits.json)。

```bash
./cf compare --demo --contract examples/flow-runner/compare/limits.json --html > limits.html
```

命令返回 1。打开报告，六例全部通过，13 个独立样本中查出三条规则共 8 次违规。

| 发生了什么 | 如何处理 |
| --- | --- |
| 1499 分涨至 1500 分，实付从 1350 分降至 1200 分 | 用例 #1 和 #2 的预期本身就要求降价。若“实付不得下降”也必须成立，先解决需求冲突。 |
| 1505 分的优惠从 150 分增至 301 分，新增 151 分 | 六例没有覆盖这个输入。1505 至 1510 分连续六次超限。 |
| 10000 分的实付从 9000 分降至 8000 分 | 新增优惠 1000 分。把新增优惠封顶在 150 分可以解决两项超限，门槛处的冲突仍会保留。 |

单独验收门槛附近的优惠上限，可以把下面的规则保存为 `budget.json`，作为 `--contract` 参数传入。金额单位与流程一致。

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

| 规则 | 同一顶层输出字段的通过条件 |
| --- | --- |
| `MAX_INCREASE` | 候选值减基线值 ≤ `limit` |
| `MAX_DECREASE` | 基线值减候选值 ≤ `limit` |
| `UNCHANGED` | 两版 JSON 值相等。数值按大小比较，显式 `null` 与缺失分开处理。 |
| `NON_DECREASING` | 必须有 `vary`。按输入递增顺序比较候选版每对相邻输出，后一个值不能更小。 |

- 规则文件是最多 1 MiB 的 UTF-8 JSON。模型和流程编码须与命令一致。未知字段、重复键和多余文档都会被拒绝。允许 1 至 32 组样本，`id` 唯一且符合 `[A-Za-z][A-Za-z0-9_-]{0,63}`。每组 1 至 16 条规则，种类和字段的组合不能重复。
- `input` 是固定输入对象。省略 `vary` 时只检查这一个输入。`vary` 指定一个未在 `input` 中出现的顶层字段，起止值和步长都是有符号 64 位整数。起点小于终点，正步长必须恰好到达终点，两端都检查。总计最多 256 个独立样本，展开后每个最多 16 KiB。
- 数值规则要求两版都提供有效数值，包括相邻检查的两个端点。只有增减上限需要非负数 `limit`。十进制数最多 1000 位有效数字，标度在 −1000 至 1000 之间。缺字段、类型错误、执行失败或两种运行模式不一致都算证据不足。不会跨过缺失点比较。
- 每个样本在两版的编译和解释模式下各执行一次，共四次，同组规则共享结果。它们不计入回归用例或调用覆盖率。只使用可重复执行的可信动作和隔离数据。命令没有沙箱和回滚能力。

**在 CI 固定验收标准。** 从独立审批记录读取原始规则文件的 SHA-256，预先设置 `APPROVED_CONTRACT_SHA256` 为 64 位小写十六进制值。不要在同一任务里用待验文件现算审批值。摘要不匹配或规则格式错误时返回 2，不执行业务动作。

```bash
./cf compare --demo --contract examples/flow-runner/compare/limits.json \
  --contract-sha256 "${APPROVED_CONTRACT_SHA256:?}" --require-call-coverage --json > review.json
```

- 以总判定 `verdict` 为准。用例输出不符或规则违规为 `FAIL`。没有已知违规但证据不足，或强制检查的调用覆盖有缺口，为 `INCOMPLETE`。两者均保留报告并返回 1。所有已配置检查通过为 `PASS`，返回 0。普通对比省略 `--contract` 时 `contract` 为 `null`，表示未检查业务规则。
- 每条规则记录违规和证据不足的次数、首个反例和首次缺失。若首个反例的完整输入和相关字段值与用例预期相符，`conflictingCases` 给出从 1 开始的用例编号。空数组表示未确认这种冲突。默认隐藏金额、限额和样本输入值。`--show-values` 会显示反例所用的值。演示始终显示值，请仅使用示例数据。
- 在 Workbench 打开**运维 → 流程管理 → 变更审查**，导入 `review.json`，展开“输入文件摘要”并选择两份原始文件。浏览器通过 HTTPS 或 localhost 在本地核对 `casesSha256` 和 `contract.sha256`。换行或空格改动也会改变摘要。摘要一致仅说明所选文件与报告记录相符。报告来源与发布权限仍需独立确认。

**发布前核对制品。** 只改定价子流程，报价主流程的 XML 可以保持不变。报告的 `afterDigest` 只覆盖主流程源文件。[通过 Deploy 发布](../../docs/zh/hot-deploy.md#发布不可变版本)时，用预览返回的 `artifactDigest()` 锁定定义和直接调用的版本。宿主可在 `ReleasePolicy` 中核对 `ReleaseGraph.digest()` 与独立审批记录，覆盖根版本和所有层级的子版本。Deploy 不自动导入对比报告，单次执行的授权仍由宿主负责。

## 运行 Workbench 下载的流程

在独立版 Workbench 的学习中心打开 BPMN 金额路由示例，下载 XML。请根据浏览器实际保存位置调整路径。

```bash
./cf check BPMN learn.bpmn.routing "$HOME/Downloads/learn.bpmn.routing.bpmn"
./cf run BPMN learn.bpmn.routing "$HOME/Downloads/learn.bpmn.routing.bpmn" --input '{"amount":50}'
```

默认金额 150 返回 `{"route":"manual-review"}`，改为 50 后返回 `{"route":"automatic"}`。浏览器模拟适合观察流程路径。上述命令调用 Java 引擎，支持 Java 和 QLExpress 脚本。

也可以在独立版设计器的“本地 Java”面板下载 XML，选择“用本次输入添加用例”。例如把金额设为 50，按业务规则核对完整预期输出 `{"route":"automatic"}`，点“确认预期并添加”。再用默认输入 `{}` 添加一条，预期为 `{"route":"manual-review"}`。没有输出时也要明确填写 `{}`。选择“下载用例 JSON”再复制测试命令。更改流程或预期后，使用新下载的文件和命令。

下次修改流程时，下载新的 XML，选择“导入并追加”，打开之前保存的 `*.cases.json`。先用新 XML 和旧预期跑一次，确认失败的用例是否符合这次改动的目的。只在业务规则确实改变后更新相应预期，重新下载 JSON 并复制新命令。重名、重复键或超过总数量、总大小上限时，整批导入失败，已有用例保留。

关闭窗口或切换流程会清空用例。下载文件是明文，建议只用合成数据。将两份文件放入项目后，请更新命令中的路径。

### 在设计器中核对 Java 测试结果

复查以前的测试时，打开当时的流程，点**本地 Java → 核对已有报告**。点“选择原用例文件”打开测试时的 `*.cases.json`，再导入对应的 XML 报告，无需重新下载或运行。点“核对输入与预期”可以查看保存的输入和预期输出。报告记录通过或失败，不包含实际输出值。

首次生成报告时，按以下步骤操作。

1. 下载流程和用例后，保持“本地 Java”窗口打开。勾选“保存并回读报告”，点“复制报告命令”，在仓库根目录执行一次。它已经运行两种模式，无需再执行普通测试命令。
2. 点“导入测试报告”，选择刚生成的 `*.cases.json.xml`。用例未通过时仍会生成报告，退出码为 1。若参数有误或构建失败，先查终端提示。空文件无法导入。
3. 勾选“只看未通过”，按原序号查看编译和解释模式各自的结果。例如指定金额通过、默认值失败时，先核对流程的默认值，再决定是否修改第二条预期。“等待触发”表示流程尚未结束，预检失败则表示用例未执行。

报告命令使用 `--junit --bind-inputs`。第 1 版分别计算流程格式、编码和 XML 组合内容的 SHA-256 摘要，以及用例文件原始字节的 SHA-256 摘要。更换换行符、调整用例顺序或改动预期都会导致不匹配。请通过 HTTPS 或 localhost 打开设计器，使用浏览器的 Web Crypto 核对摘要。只导入来自可信运行、未经 CI 合并或重新排版的原始报告。摘要能反映两份文件是否相同，不能证明报告来源，也不涵盖外部资源、业务动作实现或运行时加载的子流程。

## 验证部署、恢复和数据库

```bash
./cf verify
./cf verify --databases
./cf verify --databases --json > verification.json
```

以普通用户运行。需要 Python 3.10+、完整 JDK 和本机 PostgreSQL 服务端工具。默认演练[发布与回滚](../spring-boot-deployment/README.md)、人工审批和[工作进程崩溃后的恢复](../spring-boot-durable-postgresql/README.md#crash-after-publication-commits)。

加 `--databases` 会另外运行 Durable 和 Deploy 的 PostgreSQL 与 MySQL 存储测试。启动本机 Docker，使用本地 Unix 套接字。也可以使用配置好 Testcontainers 的 Podman 服务，将 `DOCKER_HOST` 指向其本地 Unix 套接字。需要允许创建容器和映射本机端口。首次运行会拉取测试镜像，`--offline` 只约束 Maven。不要通过 JVM 或 Maven 选项传入应用配置。

脚本创建临时 PostgreSQL 和 MySQL 数据库，Durable 的 MySQL 运行账号只具有查询和增删改权限，建表迁移另用管理账号。每次运行都核对本轮的测试标记、用例身份和结果。缺报、跳过、失败和复用过期报告都会报错。退出时清理临时数据库。

自动化任务可以使用最后一条命令，先检查退出码，再读取文件。加 `--json` 后，进度写入标准错误流。验证和清理均成功后，标准输出只写一个 JSON 对象，包含 `schemaVersion`（1）、`runId`、`passed` 和 `suites`。统计和列表仅包含必需的用例，按参数化实例逐项列出。Durable 有六组测试同时使用 JDBC 直连和 Testcontainers，两边的用例名必须逐项一致。JSON 不包含连接配置、JVM 属性或测试日志。

## 检查自己的流程

依次传入格式（`TBBPM` 或 `BPMN`）、准确的流程编码和 UTF-8 XML 文件路径。`run` 可通过 `--input` 传入一个 JSON 对象。省略的参数沿用默认值，显式传入的 null 会保留。额外的可信资源目录和 JAR 可通过 `CF_CLASSPATH` 指定，多项用冒号分隔。

`check` 和 `run` 启动时会创建使用默认编译模式的新引擎。命令没有预装的 Version 或应用 Bean。依赖这些对象的流程应在应用加载依赖后[开启完整调用图预检](../../docs/zh/advanced-features.md#在启动时检查完整调用图)。检查覆盖静态声明的调用，包括条件分支。运行时输入、外部系统和检查后发生变化的依赖仍需用集成测试验证。

检查信息写入标准错误流，流程执行到结束节点后，返回的 JSON 对象写入标准输出。`run` 会把业务动作的 Java 标准输出转到标准错误流。

| 退出码 | 含义 |
| --- | --- |
| 0 | 检查通过、流程执行到结束节点或全部测试用例通过 |
| 1 | 检查、执行或测试用例失败。构建失败也会以非零状态退出 |
| 2 | 参数、文件或输入 JSON 有误 |
| 3 | `run` 到达触发入口，未持久化后续执行状态 |

流程停止或执行失败时，部分动作可能已经完成。重试前请先确认实际业务结果。
