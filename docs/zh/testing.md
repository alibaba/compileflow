# 测试指南

先选能直接验证行为的测试：解析规则通常用单元测试，数据库事务需要真实数据库，跨模块工作流需要集成测试。[语义验证指南](semantic-verification.md)列出了各类执行行为对应的套件、运行命令和覆盖范围。

## 测试层级

| 层级       | 范围                                   | 典型用途                                              |
| ---------- | -------------------------------------- | ----------------------------------------------------- |
| 单元测试   | 单个类或纯规则                         | 解析、校验、路由、状态转换和错误映射。                |
| 模块集成   | 一个 Maven 模块及其依赖                | Spring 组装、生成代码、资源生命周期和 Provider 行为。 |
| 存储契约   | 一个受支持的真实数据库实现             | 事务、数据库迁移、锁、租约和恢复语义。                |
| 跨模块集成 | Engine、Deploy、Durable 或 Server 组合 | 公开工作流和实际执行版本。                            |
| Workbench  | pnpm workspace                         | TypeScript、契约、UI 和浏览器行为。                   |

测试结果必须可重复。不要依赖执行顺序、开发者主目录、默认时区、不可控的外部服务或其他测试遗留的静态状态。
数据库和浏览器测试必须明确声明并准备所需基础设施。

## Java 测试

测试放在相应生产模块中。公开行为尽量通过公开 API 验证，让测试名说清要验证什么。修复缺陷时，用能重现问题的最小输入编写回归测试。

对于并发和生命周期代码：

- 使用 latch、barrier 或可控时钟，不使用任意时长的 sleep；
- 检查谁负责释放资源、取消何时生效、旧租约令牌是否被拒绝，以及关闭何时完成；
- 关闭执行器、类加载器、数据库连接和子进程；
- 同时验证正常执行和出错后拒绝继续执行的情况。

生成 Java 代码的测试应检查输出结果和执行行为，不要依赖容易变化的格式细节。只有生成结构本身属于契约时，才使用源码快照。

## 持久化测试

数据库迁移和事务行为必须在功能涉及的每一种受支持数据库上验证。发布矩阵须使用 [`release-baselines.json`](../../release-baselines.json) 固定的 PostgreSQL 和 MySQL 精确版本；支持这些数据库的模块见[支持范围](architecture/supported-surfaces.md#目标平台基线)。H2 测试不能证明生产数据库兼容性。

持久化变更至少覆盖：

1. 空数据库结构创建和迁移校验；
2. 提交与回滚；
3. 并发领取任务，或通过 CAS（比较并更新）修改状态；
4. 适用时的重启、租约过期和恢复；
5. 明确的错误或死信处理。

存储实现必须通过通用的 Store 测试套件。

变更数据库结构、持久化格式或标识规则时，先验证写入的数据能按同一套规则读回，再用固定输入及预期结果检查编码与摘要。预期结果应独立于被测实现确定。检查大小边界，并拒绝未知或损坏的数据库结构和数据格式。

重新打开已保存数据，验证受影响的重启恢复、未完成的 Wait/Effect，以及保留的已结束流程结果；仅做编解码往返测试不能证明这些行为。支持范围和数据完整性要求见[版本与数据完整性](data-integrity.md)。

## Spring 与 Server 测试

只加载测试所需的 Spring 上下文。检查必需组件是否存在、存储实现配置不完整时是否启动失败，以及可选功能关闭后是否仍意外要求数据库。

服务端接口测试覆盖请求校验、认证模式、Problem Detail 响应、OpenAPI 结构、数据库写入结果和幂等性。Workbench Server `/api/**` 与同版本前端配套使用；接口变更时，同步更新 Controller 类型、OpenAPI 快照、生成的前端类型、运行时校验和测试。

## 定向命令

先按[贡献指南](../../CONTRIBUTING.md)配置受支持的 JDK，并运行 `./mvnw -version` 确认 Maven 实际使用的版本。下面的命令从仓库根目录运行。

以 Core 的事件分发测试为例，运行一个测试类；测试其他行为时，替换模块和测试类名称：

```bash
./mvnw -pl compileflow-core -am -Dtest=ProcessEventPublisherTest -Dsurefire.failIfNoSpecifiedTests=false test
```

执行后检查目标模块的 `target/surefire-reports`，确认指定测试确实运行，且没有失败、错误或非预期跳过。`failIfNoSpecifiedTests=false` 只是允许前置模块没有匹配测试，不能用构建成功代替这项检查。

下面命令中的 `<module>` 和 `<TestClass>` 是占位符，运行前应替换为实际值。

同时构建依赖模块：

```bash
./mvnw -pl <module> -am -DskipTests compile
```

运行指定的集成测试：

```bash
./mvnw -pl compileflow-integration-tests -am -Dtest=<TestClass> -Dsurefire.failIfNoSpecifiedTests=false test
```

架构源码检查需要 JDK 17 或更高版本：设置 `JAVA_HOME`，或将 `java`、`javac` 放到 `PATH`。它按 Java 17 语法解析源码，识别全限定引用，跳过注释和字符串；反射字符串仍需人工检查，类型检查仍由编译器完成。

使用 Python 3.12 创建隔离环境，安装锁定版本的 Markdown 解析依赖，然后从仓库根目录运行文档与架构检查：

```bash
python3.12 -m venv target/docs-venv
target/docs-venv/bin/python -m pip --isolated install \
  --index-url https://pypi.org/simple --only-binary=:all: --require-hashes \
  -r scripts/requirements-docs.txt
. target/docs-venv/bin/activate
python3 scripts/check_repository_hygiene.py
python3 scripts/check_bilingual_parity.py
python3 scripts/check_architecture_boundaries.py
python3 scripts/check_spec_impl_parity.py
git diff --check
```

在 `compileflow-workbench` 中使用 `.node-version` 和 `package.json` 指定的 Node.js 与 pnpm 版本运行检查：

```bash
pnpm install --frozen-lockfile
pnpm type-check
pnpm test
pnpm build
```

变更影响浏览器工作流时，运行对应的 Playwright 测试，并显式配置服务端和浏览器目标。如果测试所需的服务端或浏览器不可用，应报告失败，不得跳过测试后声称验证通过。

浏览器集成测试会创建定义、版本、部署和调用，应使用独立测试环境。通用测试只打开再取消全局死信重新入队、执行日志清理的确认框，不执行这两类全局操作；重试测试也只使用自己创建的调用 ID。全局维护操作的成功路径由隔离的组件和 Server 测试验证。

## 可执行 Server 冒烟测试

当变更影响打包、配置、数据库迁移、认证或跨模块组装时，应使用受支持数据库运行打包后的可执行 JAR。至少验证启动、数据库结构校验、一次认证请求、一次流程执行、启用 Deploy 后的一次部署操作和正常关闭。单元测试或只使用 H2 的测试不足以覆盖这些场景。

## 失败诊断

遇到偶发失败时，在受保护的位置保留随机种子、输入、线程状态、数据库日志和相关配置。对外分享诊断信息前，先移除凭据和业务敏感数据。先查清是产品竞态、资源泄漏、环境依赖，还是测试本身不稳定，再修复原因并加入可重复的回归测试。延长等待、弱化断言或无限重试会掩盖问题。

## 提交前清单

- 新行为有测试，修复缺陷有回归测试；
- 测试在合适的最小层级证明公开契约；
- 并发和时间相关测试使用可控的同步机制和时钟；
- 持久化变更已在所有相关的受支持数据库上验证；
- API、配置、REST、数据库结构、传输协议和生成客户端的变更已覆盖对应契约层；
- 当前审查源码的相关测试和仓库检查均已通过，要求运行的测试没有无说明的跳过；正式发布还需同一提交的 CI 和数据库矩阵证据；
- 提交内容不包含生成的构建产物。
