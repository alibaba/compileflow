# 语义验证

这些测试用于核对不同运行模式和数据库实现的执行行为。预期行为见[支持范围](architecture/supported-surfaces.md)、[节点支持](node-support.md)和[格式规范](specifications/README.md)。

差分测试将同一定义交给不同执行方式，再比较结果。部分测试还用独立算法计算预期执行轨迹或 token 结果，再与各引擎结果比较，避免两个实现产生相同的错误而未被发现。

## 选择要验证的行为

| 比较内容 | 执行方式 | 检查什么 |
| --- | --- | --- |
| ProcessEngine 执行 | 编译模式与解释模式 | 对通过校验的同一定义和输入，检查预期输出或错误。触发入口仍启动一次新调用。 |
| TBBPM 共同子集 | ProcessEngine 两种模式与 Durable 两个后端 | 对可重放、可完成的固定案例，比较值、默认值、变量作用域、循环顺序和结构化分支合并。案例集有限，未覆盖所有受支持元素在四条路径中的组合。 |
| Durable 状态机 | 编译与解释程序 | 比较被测 Turn 产生的请求、用于恢复执行的状态、已处理的 occurrence 结果和最终状态。 |
| Durable 生命周期与 Store | 运行时及各官方数据库实现 | 检查 Wait、Timer、Effect 的处理、旧租约拒绝、并发提交结果、恢复和投递，遵循 Durable 自己的生命周期规则。 |

选择测试时先区分两种执行方式：ProcessEngine 的 Wait 入口通过 `trigger(...)` 发起新调用；Durable Wait 恢复数据库中已有的 occurrence。ProcessEngine 不支持 Durable Timer。普通 Action 成功执行，只检查了这次调用；Effect 的持久化派发、重试和结果不明时的恢复，需要 Durable 测试。

## 运行相关测试

在仓库根目录使用受支持的 JDK，并通过 Maven reactor 构建相关依赖。如果同一工作树还有其他构建任务，请在独立的检出目录运行这些命令。`clean` 会删除旧报告，包括前面命令在相同 reactor 模块中生成的报告；执行下一条命令前应保存本次报告。`failIfNoSpecifiedTests=false` 允许没有匹配测试的前置模块通过，因此执行后要查看目标模块报告，确认指定测试确实运行。
比较 ProcessEngine 两种模式，并运行两组随机图测试：

```bash
./mvnw clean test -pl compileflow-integration-tests -am \
  -Dtest=ProcessRuntimeModeDifferentialTest,StructuredGatewayDifferentialTest,StructuredConcurrentGatewayDifferentialTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

比较四条执行路径，并检查 Durable 程序、编解码和恢复位置：

```bash
./mvnw clean test -pl compileflow-durable/compileflow-durable-runtime -am \
  -Dtest=TbbpmProcessDurableDifferentialTest,DurableCompiledInterpretedDifferentialTest,TbbpmDurableConcurrentGatewayTest,DurableSemanticContractTest,DurableValueSerializerTest,DurableKernelJsonCodecTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

检查定义校验和语义前端：

```bash
./mvnw clean test -pl compileflow-tbbpm,compileflow-bpmn -am \
  -Dtest=TbbpmSemanticFrontendTest,TbbpmStructuredControlFlowContractTest,BpmnSemanticFrontendTest,BpmnSemanticContractTest,StructuredControlFlowAnalyzerTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

上述命令只运行各自指定的测试，报告位于相应模块的 `target/surefire-reports`。其他测试层和仓库检查见[测试指南](testing.md)；真实 PostgreSQL/MySQL 命令及必需的竞争场景见[Durable Store 测试](durable-testing.md)。

## 测试套件与覆盖范围

| 验证内容 | 对应测试 | 范围与限制 |
| --- | --- | --- |
| 模型校验与结构化控制流 | [TBBPM 前端](../../compileflow-tbbpm/src/test/java/com/alibaba/compileflow/engine/tbbpm/semantic/TbbpmSemanticFrontendTest.java)、[TBBPM 结构化控制流契约](../../compileflow-tbbpm/src/test/java/com/alibaba/compileflow/engine/tbbpm/semantic/TbbpmStructuredControlFlowContractTest.java)、[BPMN 前端](../../compileflow-bpmn/src/test/java/com/alibaba/compileflow/engine/bpmn/semantic/BpmnSemanticFrontendTest.java)、[BPMN 契约](../../compileflow-bpmn/src/test/java/com/alibaba/compileflow/engine/bpmn/BpmnSemanticContractTest.java)、[结构化分析器](../../compileflow-core/src/test/java/com/alibaba/compileflow/engine/core/controlflow/StructuredControlFlowAnalyzerTest.java) | 检查生成的语义计划和非法模型的拒绝结果。实际执行行为由运行时测试验证。 |
| ProcessEngine 两种模式的一致性 | [ProcessRuntimeModeDifferentialTest](../../compileflow-integration-tests/src/test/java/com/alibaba/compileflow/engine/test/quality/boundary/ProcessRuntimeModeDifferentialTest.java) | TBBPM/BPMN 案例覆盖表达式、脚本、循环失败、作用域、子流程映射、并发、触发入口、输出顺序和预期失败。 |
| 随机图与独立预期结果 | [StructuredGatewayDifferentialTest](../../compileflow-integration-tests/src/test/java/com/alibaba/compileflow/engine/test/quality/boundary/StructuredGatewayDifferentialTest.java)、[StructuredConcurrentGatewayDifferentialTest](../../compileflow-integration-tests/src/test/java/com/alibaba/compileflow/engine/test/quality/boundary/StructuredConcurrentGatewayDifferentialTest.java) | 两种 ProcessEngine 模式使用同一种子生成相同案例，再与独立计算的轨迹或 token 结果比较。顺序选择使用种子 `20260808`，每种模式生成 12 张图，并为每个叶节点生成一条覆盖路径；混合 exclusive/parallel/inclusive 区域使用种子 `20260809`，每模式 8 图 × 16 路由。只覆盖这些有界 TBBPM 图，不覆盖任意图或 Durable 恢复。 |
| 四种执行方式的共同行为 | [TbbpmProcessDurableDifferentialTest](../../compileflow-durable/compileflow-durable-runtime/src/test/java/com/alibaba/compileflow/durable/runtime/program/TbbpmProcessDurableDifferentialTest.java) | ProcessEngine 的编译、解释模式与 Durable 的两个后端，根据明确的预期输出检查顺序执行、嵌入作用域、顺序及嵌套循环、有序聚合、缺省与显式 null、结构化分支合并。不运行真实 Store。 |
| Durable Turn 一致性 | [DurableCompiledInterpretedDifferentialTest](../../compileflow-durable/compileflow-durable-runtime/src/test/java/com/alibaba/compileflow/durable/runtime/program/DurableCompiledInterpretedDifferentialTest.java) | 比较每轮执行产生的 Wait/Timer/Effect 请求、已完成记录的消费、并发分支的待执行位置（frontier），以及恢复后的执行状态。完成记录由测试模拟，外部投递和数据库原子性需另行验证。 |
| Durable 并发恢复 | [TbbpmDurableConcurrentGatewayTest](../../compileflow-durable/compileflow-durable-runtime/src/test/java/com/alibaba/compileflow/durable/runtime/program/TbbpmDurableConcurrentGatewayTest.java) | 检查独立 Wait 完成、确定性合并、冲突写入、嵌套分支、frontier 队列保存，以及状态编码后再解码的结果是否一致。 |
| 恢复位置与持久化数据 | [DurableSemanticContractTest](../../compileflow-durable/compileflow-durable-runtime/src/test/java/com/alibaba/compileflow/durable/runtime/machine/DurableSemanticContractTest.java)、[DurableValueSerializerTest](../../compileflow-durable/compileflow-durable-runtime/src/test/java/com/alibaba/compileflow/durable/runtime/codec/DurableValueSerializerTest.java)、[DurableKernelJsonCodecTest](../../compileflow-durable/compileflow-durable-runtime/src/test/java/com/alibaba/compileflow/durable/runtime/codec/DurableKernelJsonCodecTest.java) | 检查计划和恢复位置不依赖生成程序的标识，并验证带类型信息的变量值及框架数据的编解码。 |
| 运行时资源与生命周期 | [DefaultDurableProcessEngineTest](../../compileflow-durable/compileflow-durable-runtime/src/test/java/com/alibaba/compileflow/durable/runtime/DefaultDurableProcessEngineTest.java)、[DurableWorkerCoordinatorTest](../../compileflow-durable/compileflow-durable-runtime/src/test/java/com/alibaba/compileflow/durable/runtime/worker/DurableWorkerCoordinatorTest.java)、[DurableEffectWorkerTest](../../compileflow-durable/compileflow-durable-runtime/src/test/java/com/alibaba/compileflow/durable/runtime/worker/DurableEffectWorkerTest.java) | 检查运行时决策、工作节点是否仍持有执行租约、续租和 Effect 结果。使用测试替身隔离这些规则；真实数据库竞争由下一行测试。 |
| 数据库事务与实现差异 | [DurableStoreContract](../../compileflow-durable/compileflow-durable-testkit/src/main/java/com/alibaba/compileflow/durable/testkit/DurableStoreContract.java)、[PostgreSQL Provider 测试](../../compileflow-durable/storage/compileflow-durable-postgresql/src/test/java/com/alibaba/compileflow/durable/postgres)、[MySQL Provider 测试](../../compileflow-durable/storage/compileflow-durable-mysql/src/test/java/com/alibaba/compileflow/durable/mysql) | 使用真实数据库检查事务、任务领取、旧租约拒绝、Wait/Timer/Effect 状态转换、Outbox、保留清理和并发竞争。各数据库实现还通过专门的回归测试和结构校验补充通用测试套件。 |
| 进程崩溃与 Outbox ACK 丢失 | [LocalPostgresDurableOutboxAckLossTest](../../compileflow-durable/storage/compileflow-durable-postgresql/src/test/java/com/alibaba/compileflow/durable/postgres/LocalPostgresDurableOutboxAckLossTest.java)、[LocalPostgresDurableBpmnCrashMatrixTest](../../compileflow-durable/storage/compileflow-durable-postgresql/src/test/java/com/alibaba/compileflow/durable/postgres/LocalPostgresDurableBpmnCrashMatrixTest.java) | 检查 PostgreSQL 的进程崩溃与恢复。MySQL、故障切换与 PITR 需要各自的验证；外部操作的去重和幂等性需在应用及其真实适配器上验证，不能由 Store 契约保证。 |
| 应用集成与恢复 | [Durable PostgreSQL 示例](../../examples/spring-boot-durable-postgresql/README.md) | 使用 PostgreSQL 验证引擎重启后恢复审批、持久化定时器，以及发布响应丢失后沿用原 Effect ID 进行幂等重试。 |

两个后端共用的前端或转换代码可能含有同一个缺陷，因此还要用明确预期值、独立图计算、非法输入和真实 Store 测试交叉检查。目前随机图测试只覆盖 ProcessEngine。四种执行方式的固定案例尚不足以验证 Durable 的随机图行为，也不能证明两种流程格式完全等价。

## 确认数据库测试实际运行

官方 Testcontainers 契约测试类设置了 `disabledWithoutDocker=true`。没有 Docker 时，即使 Maven 成功，这些类也可能被跳过。应记录容器测试套件未执行；真实本地数据库测试可提供独立的数据库覆盖证据，但不能替代发布资格要求的容器测试套件。本地数据库测试需要明确配置仅供测试、允许清空的数据库，并遵守 Store 测试指南的清库提示。

[Durable CI](../../.github/workflows/durable-ci.yml)选择数据库/JDK 矩阵与套件：PostgreSQL 作业运行显式本地数据库测试，MySQL 作业要求容器契约测试。必须运行的测试用例和允许跳过的规则由 [verify_durable_release_evidence.py](../../scripts/verify_durable_release_evidence.py)定义，其 `suite` 命令检查每个作业的报告。以实际报告判断通过与否；H2、内存 Store 或仅检查 SQL 形状的测试不能代替真实数据库测试。

## 记录与解读结果

一次验证应同时保留：

1. 被测源码：commit ID；有未提交改动时，还要保存实际补丁或内容清单。
2. 完整命令、选中的测试、固定种子、JDK，以及相关 provider、数据库和镜像版本。
3. 本次生成的 JUnit XML 和日志，能够核对预期 suite/testcase，以及失败、错误、跳过和不稳定重跑情况。
4. 实际验证范围及遗漏。例如，“ProcessEngine 两种模式的随机图测试通过，真实 MySQL 尚未执行”。基础设施缺失应记为未验证。

[Integration CI](../../.github/workflows/integration-tests.yml)保留 ProcessEngine 测试报告。Durable CI 还记录源码、环境和机器可读结果。[测试证据校验器](../../scripts/verify_durable_test_evidence.py)记录报告哈希，检查必需通过用例、数量、跳过和重跑失败；[发布证据验证](../../scripts/verify_durable_release_evidence.py)汇总并检查预先定义的发布要求。每次验证都使用该次源码和环境生成的报告。
