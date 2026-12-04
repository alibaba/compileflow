# 安全指南

CompileFlow 在应用自身的 JVM 中执行流程，编译模式会先生成 Java 代码。因此，请像对待应用代码一样审查每一份流程定义。

本文说明上线前需要配置哪些安全措施，以及日常运维中应如何管理它们。各类威胁、已有防护和仍需部署环境处理的风险，见[威胁模型](threat-model.md)。

## 代码扫描策略

CodeQL 工作流使用 `security-and-quality` 查询套件，报告安全、可靠性和可维护性问题。`master` 分支启用的 CodeQL 规则集会阻断 High 及以上级别的安全告警（`high_or_higher`）；仅涉及代码质量的告警不会触发这条规则的合并阻断。维护者须结合源码审查告警，关闭告警时记录理由，真实缺陷须修复并补充回归测试。其他合并和发布检查仍然适用。

## 安全边界

只执行来源可信、经过审查和授权的流程定义。流程定义中的 XML、脚本和业务组件调用最终都可能使用应用自身的权限。CompileFlow 不提供用于执行任意用户代码的安全沙箱。

接入方应用或运维平台负责验证用户身份、判断操作权限，并落实租户隔离、审批和审计。

只嵌入引擎的应用，重点检查流程来源、动作权限和资源限制。部署 Workbench Server 时，还要配置服务端认证、网关授权、草稿执行权限和审计。

## 生产环境要求

### 使用可信流程来源

优先使用类路径、受控代码仓库或受控数据库来源：

```java
ProcessDefinition definition =
        ProcessDefinition.classpath(ProcessModelType.BPMN, "order.process", "flows/order.bpmn");
engine.runtime().warmUp(definition);
```

接收外部 XML 时，先确认提交者有权提供流程定义，并完成代码审查，再在可信环境中进行严格预检。预检检查根流程定义及所选执行模式能否准备运行时，包括声明的类、方法和脚本语言，但不会查找应用中的业务对象，也不验证外部依赖是否可用。脚本执行器可能将自身编译推迟到执行阶段，例如 MVEL，因此严格预检通过并不保证脚本能够执行。预检不是安全沙箱。不要在未授权的响应或普通日志中返回原始诊断消息，它们可能包含流程源码中的字面量：

```java
ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "order.process", xmlContent);
ProcessPreflightOptions options = ProcessPreflightOptions.strict();
ProcessPreflightReport report = engine.tooling().preflight(definition, options);
if (report.getOverallStatus() == ProcessPreflightReport.OverallStatus.FAIL) {
    // 详细报告只供有权查看源码的维护人员使用。
    throw new SecurityException("Flow preflight failed");
}
```

### 服务端认证

`compileflow-workbench-server` 使用 `X-API-Key` 验证请求。通过 `compileflow.workbench.server.authentication.api-key` 或 `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_API_KEY` 配置密钥，并通过 `compileflow.workbench.server.authentication.service-principal` 指定它代表的服务账号。服务端会把这个账号记为控制面操作的操作者。

认证模式默认为 `API_KEY`。在此模式下，密钥缺失，或长度、字符不符合要求时，服务端启动失败。
生产密钥应随机生成。启动检查要求 32–256 个字符，仅允许 `A-Z`、`a-z`、`0-9`、`.`、`_`、`~`、`-`，不检测密钥的随机性。
两种模式均须配置服务账号：1～128 个可见 ASCII 字符，不含空白。`DISABLED` 要求显式启用 `dev` 或 `test`，且不配置 API 密钥。即使使用 `API_KEY` 模式，服务端也不允许同时启用 `prod` 和任一上述本地环境 profile。本地开发关闭认证时，应让 Server 只监听回环地址（`--server.address=127.0.0.1`），不要将该实例暴露给其他机器。

生产环境由可信网关认证和授权终端用户，再向受保护的上游连接注入 Workbench Server 的私有密钥。网关必须先删除客户端提供的 `X-API-Key`、内部身份、转发信息和客户端 IP 请求头。Vite 会将所有 `VITE_*` 值发送给浏览器，因此 Web 配置不接受凭据。

例如，Alice 和 Bob 通过同一个网关访问 Server，网关使用同一把服务密钥时，Server 会将两人的操作都记在该密钥对应的服务账号下。Server 不读取浏览器提供的操作者请求头，也不会据此识别终端用户。需要按用户追责时，网关应保存已认证用户的身份、授权结果和操作审计；Server 仍记录配置的服务账号。

服务端使用恒定时间摘要比较验证 API 密钥。有效的共享密钥可以通过所有已注册的非公开接口的身份认证，但不区分用户或操作权限；这些权限检查由可信网关或接入应用负责。在 `API_KEY` 模式下，只有配置的健康检查端点及其精确的 `liveness`、`readiness` 子路径可以匿名访问。使用默认 Actuator 配置时，这三个路径分别是 `/actuator/health`、`/actuator/health/liveness` 和 `/actuator/health/readiness`。路径放行规则应逐项列出，避免意外开放其他 Actuator、部署或控制接口。代理连接失败的详细信息只写入受保护日志；浏览器只收到不含敏感信息的 Problem Detail 或通用网关错误。

### 受信任的草稿执行

在 `PROCESS` 执行模式下，`POST /api/executions/preview` 会以 Workbench Server 的权限编译并执行提交的定义，可能产生真实副作用。预检通过也不能保证执行安全。接口默认不注册，只有设置 `compileflow.workbench.server.preview-execution.enabled=true` 后才可用。

`DURABLE` 模式使用 `POST /api/durable/preview-runs`，会创建持久化 Run。Server 要求允许接收新 Run、启用上述预览开关，并使用隔离的 `PREVIEW` 宿主。其 Store、Worker、凭据和外部集成必须与生产环境隔离；仅打开预览开关并不够。具体配置见 [Durable Workbench](../../compileflow-workbench/server/docs/DURABLE_WORKBENCH.md)。

生产环境应保持关闭。确需使用时，网关只向受信任的流程作者授予专门的草稿执行权限；服务端以最小的文件系统、网络、数据库和容器权限运行，并审查这些流程调用的 Spring 业务方法及其权限要求。只需校验定义时，调用预检接口。

### 限制可执行动作

`class` 动作、`bean` 动作和 Java 脚本都以应用自身的权限执行。

可选的 MVEL 执行器用于可信表达式。读取属性可能调用 getter，对映射输入的方法调用使用宿主应用的权限。详见 [MVEL 执行策略](../../compileflow-scripts/compileflow-script-mvel/README.md#expression-and-execution-policy)。

可选的 QLExpress 执行器限制脚本访问应用对象，但仍要求审查定义和控制资源。接入该语言前，检查[QLExpress 输入与执行限制](#qlexpress-输入与执行限制)中的允许类型、快照行为和超时范围。

`class` 动作会生成直接构造对象、调用方法的代码。引擎先校验类名和方法名，目标类必须有生成代码可访问的 `public` 无参构造器。引擎不会改用私有反射或依赖注入来创建对象。需要调用已有业务对象时，使用 `bean` 动作，并按下文配置业务对象的查找方式。

Java 脚本（`language="java"`）是一段方法体，CompileFlow 为其生成带类型的包装代码，并使用 `javac --release 17` 编译。核心模块自带 Java 执行器的服务声明，声明的输入和输出只能使用 Java 平台类型。编译脚本时不将应用的 JAR 加入类路径，避免脚本意外依赖这些 JAR；脚本运行时仍拥有应用进程的权限。在 Workbench Server 中只执行可信代码；不可信代码需要放到 CompileFlow 部署之外、受操作系统或容器隔离的执行环境中。

使用 Spring Boot 集成时，组件动作按声明的名称和类型，从应用的 `ApplicationContext` 获取业务对象；这些对象无须另写扩展声明。Bean 不存在或类型不符时执行失败，不会按 XML 中的 `class` 创建替代对象。

普通 Java 应用可通过 `ProcessEngineFactory.create(config, resolver)` 提供 `ProcessComponentResolver`，让流程调用应用已有的业务对象。解析器和业务对象均由应用管理，引擎不会关闭它们。配置方法见[扩展指南](extension-guide.md)。无论采用哪种接入方式，审查定义时都要检查它调用的业务方法及其权限要求。

流程变量的默认值始终按数据字面量处理，并在生成 Java 源码前严格解析，`@` 没有特殊含义。非法字面量和不支持的对象默认值会导致预检失败，不会自动转为 `null` 或当作源码执行。

将整数转换为取值范围更小的类型时，数值必须保持不变。解析时间文本时使用明确的 ISO 格式，转换错误中不包含原始值。`Instant` 表示绝对时间；与 JDBC 本地日历类型（`java.sql.Date`、`Time`、`Timestamp`）相互转换时，保留 JDK 默认时区的行为，因此交换这些值的 JVM 应使用一致时区。完整规则见[流程数据类型与转换](type-system.md)。

自定义 `ScriptExecutor` 需要明确该语言的安全、超时、缓存和 ClassLoader 策略，并在 Extension 服务文件中声明实现类。引擎通过 public 无参构造器创建实例；实现 `AutoCloseable` 的扩展实例也由引擎负责关闭。
生产环境应：

- 只允许经过审查、来源可信且已授权的流程定义上线，无论使用哪种脚本语言，包括 Java、QLExpress 和 MVEL。
- 将供流程调用的业务方法组织在职责清晰的业务组件或接口中，并审查其中的外部访问与敏感操作。
- 使用最小权限运行宿主应用、容器、数据库账号和网络访问。

### 保护部署与 Operate API

- 生产环境同时配置 `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_API_KEY` 和 `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_SERVICE_PRINCIPAL`，按[服务端认证](#服务端认证)配置网关和审计。
- API 使用 HTTPS，或由可信网关终止 TLS。Workbench Server 和数据库部署在受访问控制保护的私有网络中；Actuator、部署和控制 API 不直接暴露到公网。
- 服务端 API 密钥只在受保护的服务端连接中传递，不能发送给浏览器。CORS 和普通入口路由不能代替认证。

### 隔离租户与环境

嵌入式引擎和 Deploy 的 namespace 用于区分逻辑作用域，不能代替授权。Workbench 只支持 `default`；需要隔离租户时，使用独立部署，严格的数据隔离还应使用独立数据库。

发布版本、创建或调整 rollout、全量切换、中止、回滚、下线 Alias、执行和查看流程之前，都应检查操作者权限。执行节点感知 Alias 下线后，不再通过该 Alias 接收新执行；已接收的执行不会被取消，已发布版本也不会被删除。

### 限制资源使用

- 对执行入口设置限流和请求大小限制。
- 限制工作节点并发和租约时长。在应用或网关限制异步调用的受理速率，并监控持久化队列积压；Worker 并发上限不限制数据库中的待执行记录数。
- 监控编译耗时、执行耗时、内存占用和失败率。
- 根据生产流程定义的实际大小设置 `compileflow.engine.definition.max-size`；提高该上限，也会增加每个并发解析任务可能占用的内存。
- 部署前拒绝结构非法的流程定义。
- 在 Workbench 中，把流程表达式视为用户输入。客户端模拟必须使用白名单表达式解释器，不使用 `eval` 或
  `new Function`。

### 审计敏感操作

记录以下操作的操作者、时间、租户/环境和目标对象：

- 流程创建与更新。
- 预检、发布、创建或调整 rollout、全量切换、中止、回滚、Alias 下线和删除。
- 真实执行请求。
- API 密钥与生产配置变更。

审计日志应保存到只允许追加写入的存储，或集中式日志系统。

上线前，在受控环境中验证这些措施的实际效果：未认证请求不能访问部署、执行和控制 API；没有相应权限的用户被网关拒绝；关闭草稿执行时预览接口不可用。再核对浏览器构建产物不含服务端密钥，并确认一次授权操作能在网关和 Server 的审计中对应起来。

## 内置保护

### XML 解析加固

BPMN/TBBPM 共用的流式解析器会禁用 DTD、外部实体和外部 DTD 访问，并将 XML 元素嵌套深度限制为 128 层。启用 XSD 校验时，Schema 工厂还会开启安全处理；工厂和校验器都会禁止访问外部 DTD 与 Schema。Schema 导入仅允许受限的相对类路径资源。若无法设置必需的安全属性，本次解析会在读取流程模型前失败。

`ProcessEngine` 的内联定义和类路径定义均受 `compileflow.engine.definition.max-size` 限制，默认 4 MiB。Durable 使用独立配置 `compileflow.durable.definition.max-size`，默认也是 4 MiB。加载器保留一份不超过大小限制的不可变字节快照。类路径上存在多个同名资源时，内容必须完全一致，否则拒绝加载。Schema 校验与模型解析使用选定的同一份快照。加载器在打开输入流前检查类路径 URL 的语法，只接受本地 `file`、`jrt` 或 `nested` 位置（包括受支持的 JAR 包装），拒绝远程主机地址、UNC 路径及其他协议。这不是对自定义类加载器或 URL 处理器的安全沙箱，宿主提供的实现必须可信。

嵌入式引擎不通过 URL 下载流程定义。需要远程制品时，由应用或部署解析器获取，并在交给编译器前完成认证、网络访问控制、超时和大小限制以及摘要校验。

### QLExpress 输入与执行限制

可选模块 `compileflow-script-qlexpress` 通过标准 Extension 服务声明提供 QLExpress 4 执行器。该执行器固定使用 `ISOLATED`，禁止调用应用对象的方法，只提供一组固定的安全函数。QL 中创建的数组每一维最多 10,000 个元素。

每次求值前，执行器会为 Action 显式映射的输入建立快照。即使脚本没有读取某个已映射的输入，该输入也必须符合以下规则；未映射到 Action 的流程变量不会被遍历。

| 输入种类 | 允许的值 |
| --- | --- |
| 空值和基本标量 | `null`、`String`、`Boolean`、`Character` |
| 数值 | JDK 的 `Byte`、`Short`、`Integer`、`Long`、`Float`、`Double`、`BigInteger`、`BigDecimal` |
| 容器 | Map、List、Set 和数组；容器中的值也必须满足本节的类型限制 |

标量值必须使用表中列出的具体类型，不接受自定义标量实现或这些类型的子类。复制容器时，还遵循以下规则：

- Map 键和 Set 成员只能使用上述不可变标量或 `null`。
- Map、List、Set 会被复制为标准数据容器，不保留自定义容器类型、比较器，也不保留按对象是否为同一实例进行查找的规则。
- Map 的值、List 元素和数组元素中的共享引用、循环引用会在快照中保留。脚本对副本赋值，不会修改调用方的容器。
- 如果原容器中的不同 Map 键或 Set 成员，在副本中会被当成同一个值，执行器会以 `EVALUATION_FAILED` 拒绝输入。

不属于上述允许类型的应用对象（包括 `Function` 和自定义标量实现）会导致 `EVALUATION_FAILED`。数组副本保留原来的元素类型；如果复制后的元素不能放入该类型的数组，也会以 `EVALUATION_FAILED` 失败。

建立快照需要遍历已映射的输入对象及其引用关系。若对象数量为 V、引用数量为 E，时间和空间开销为 O(V + E)。快照建立完成后，解释器才开始执行脚本，并计算一秒的协作式超时。这一超时设置不保证整个调用在一秒内结束，也不限制总内存用量。QL 数组每维 10,000 个元素的限制只约束脚本创建的数组，不限制输入对象的总大小。流程定义仍需经过审查，应用仍需设置资源限制。

准备好的 QL 程序由加载它的 Process 运行时持有。执行器只保存堆内存中的状态，不维护全局表达式缓存，也不需要显式关闭。

该模块提供的 `qlexpress` 执行器不能开放对应用对象的访问。需要其他函数或访问策略时，可以实现自定义 `ScriptExecutor`：提供 public 无参构造器，用 `@ExtensionRealization` 设置更高的优先级，并在 Extension 服务文件中写入实现类名。自定义实现可以继续使用同一个语言键，完整声明方法见[扩展指南](extension-guide.md)。

若同一引擎中的流程定义需要选择不同的语言语义或访问策略，则使用不同的语言键。每个语言键按声明的优先级选择实现。语言键不负责权限校验，也不构成沙箱；应用仍需负责所选实现的安全和 Durable 重放语义。

### Java 标识符规范化

引擎通过 `JavaIdentifiers` 和 `GeneratedProcessNames` 规范化生成的 Java 包名、类名及辅助方法名。流程变量名则必须是合法、非保留的 Java 标识符，校验通过后保留原名，让模型、表达式、源码映射和运行状态中的名称保持一致。这样可以防止生成非法标识符，并降低通过名称注入代码的风险。

写入磁盘前，编译器会校验 Java 全限定名、规范化文件路径，再将源码和 class 文件写入配置的编译目录。内存编译返回 class 字节的副本，调用方修改副本不会改变内部编译结果。

## 漏洞报告

请通过 [GitHub Security Advisories](https://github.com/alibaba/compileflow/security/advisories/new) 私密报告漏洞。

不要为安全漏洞创建公开 GitHub issue。

## 参考

- [OWASP XXE Prevention Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/XML_External_Entity_Prevention_Cheat_Sheet.html)
- [OWASP SQL Injection Prevention Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/SQL_Injection_Prevention_Cheat_Sheet.html)
- [GitHub CodeQL 查询套件](https://docs.github.com/zh/code-security/code-scanning/managing-your-code-scanning-configuration/codeql-query-suites)
- [GitHub 处理代码扫描告警](https://docs.github.com/zh/code-security/how-tos/manage-security-alerts/manage-code-scanning-alerts/resolve-alerts)
- [CompileFlow 资源管理指南](resource-management.md)
