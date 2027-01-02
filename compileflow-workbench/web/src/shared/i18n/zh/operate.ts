const zhOperate = {
  'executions.simulateTimeout': '模拟首次执行超时（可在调用账本重试）',
  'executions.simulated': '已记录本次模拟执行',
  'executions.simulationHint': '选择已发布的版本或别名，模拟执行结果会同步到监控和日志。',
  'process.demoManagementDesc': '编辑流程草稿，查看模拟发布记录，或在浏览器中审查本地对比报告。',
  'process.history': '发布记录',
  'process.unpublished': '未发布',
  'process.snapshot': '已发布的流程定义',
  'process.publishFirst': '发布当前草稿后，即可选择版本部署或运行。',
  'process.publishDraft': '发布当前草稿',
  'deployment.needStable': '灰度发布前，请先为该别名全量部署一个稳定版本。',
  'deployment.activeCanary': '此别名已有灰度版本，请先推广或中止。',
  'deployment.sameCanary': '灰度版本与稳定版本相同，请选择另一个版本。',
  'deployment.health.reason.insufficient': '灰度执行次数尚未达到样本阈值。',
  'deployment.health.reason.errorRate': '灰度错误率已超过阈值。',
  'deployment.health.reason.latency': '灰度 P95 耗时已超过阈值。',
  'executions.byAlias': '按别名执行',
  'executions.byVersion': '按版本执行',
  'operate.hourly': '执行 {{total}} · 失败 {{failed}}',
  'operate.noSamples': '暂无执行数据',
  'operate.canaryShare': '灰度 {{share}}%',
  'executions.demoLedger': '打开调用账本',
  'deployment.health.demoHealthy': '灰度版本健康',
  'deployment.health.demoUnhealthy': '灰度版本不健康',
  'deployment.demoCanaryUpdated': '灰度权重已更新',

  'executions.title': '流程执行',
  'executions.description':
    '执行已发布的版本或别名。通过调用 ID 查询请求是否已被接受、调用状态和返回结果。',
  'executions.namespace': 'Workbench 命名空间：default',
  'executions.attempts':
    '每次提交最多尝试一次完整调用。重新入队死信前，请查看调用记录并核实已发生的业务操作。',
  'executions.submit': '执行已发布流程',
  'executions.browse': '选择',
  'executions.chooseProcess': '选择已发布流程',
  'executions.chooseVersion': '选择已发布版本',
  'executions.publishedOnly': '仅显示已发布的流程，包括草稿已删除的流程。',
  'executions.catalogSearch': '按前缀搜索',
  'executions.catalogUnavailable': '无法加载已发布的流程或版本。可以重试，或手动输入准确的标识。',
  'executions.catalogEmpty': '没有匹配的已发布流程或版本。',
  'executions.moreChoices': '加载更多',

  'executions.ledger': '查看调用记录',
  'executions.reserved': '已分配调用 ID，尚未确认服务器是否接受请求。',
  'executions.observed': '已找到调用记录',
  'executions.unknown':
    '尚未确认服务器是否接受了本次调用。请继续查询原调用 ID；暂时查不到记录，不代表原请求不会被接受。另建调用可能重复执行业务。',
  'executions.readFailed': '无法确认调用的最新状态。',
  'executions.query': '查询调用状态',
  'executions.new': '新建调用',
  'executions.response': '查看原始执行响应',
  'executions.durable': '当前 Server 使用 Durable，请前往持久化运行创建实例。',

  'durable.loadingList': '正在加载…',
  'durable.refreshingList': '正在刷新…',
  'durable.noResults': '没有符合条件的记录',
  'durable.listUnavailable': '记录加载失败，请重试。',
  'durable.workUnavailable': '无法加载未完成工作，暂未确认完整列表。',
  'durable.timelineUnavailable': '运行事件读取失败。',
  'durable.lastSuccessfulPage': '当前显示上次成功加载的内容，尚未取得下一页。',

  'durable.dueAt': '计划唤醒 / 截止时间',
  'durable.requiredFields': '请补全必填项',
  'durable.lensCallAmbiguity':
    '此流程可能调用其他流程。当前数据无法区分活动实例属于哪个定义，因此不推断节点状态。请以下方未完成工作列表为准。',

  'durable.lensOccurrenceMissing':
    '所选实例不在当前页，这不代表它已完成或失败。请重新选择要查看的实例。',
  'durable.lensEffectStatus': 'Effect 状态',
  'durable.lensSelection': '所选节点的运行详情',
  'durable.lensNoNodeEvidence': '当前页没有此节点的已确认活动实例。这不代表节点已完成或失败。',
  'durable.lensWaitReason': '等待回调',
  'durable.lensTimerReason': '等待定时器',
  'durable.lensEffectReason': '外部操作',
  'durable.lensEffectOperations': '处置 Effect 前，请先确认外部操作的实际结果。',
  'durable.lensFrontier': 'Frontier ID',
  'durable.lensSequence': '实例序号',
  'durable.lensCreatedAt': '创建时间',
  'durable.lensEffectId': 'Effect ID',
  'durable.lensReadiness': '就绪诊断码',
  'durable.lensDispatchAttempts': '派发次数',
  'durable.lensReconcileAttempts': '核实次数',
  'durable.lensNextAttempt': '下次尝试时间',
  'durable.lensReviewAt': '需人工核实的时间',
  'durable.lensTitle': '流程运行图',

  'durable.lensDescription': '本次运行使用的流程定义及当前页确认的活动实例。',

  'durable.lensFrozen': '本次运行的定义',

  'durable.lensTopology': '流程图',
  'durable.lensContextTopology': '所选节点及相邻节点',

  'durable.lensContextNotice':
    '当前作用域共 {{total}} 个节点，此图只显示 {{shown}} 个（所选节点及部分直接相邻节点）。',

  'durable.lensLocateNode': '在流程图中定位',

  'durable.lensLocateHint': '选择节点，查看附近的连线和节点。',

  'durable.lensContextEdges': '连线：{{shown}} / {{total}}',

  'durable.lensScope': '作用域',

  'durable.lensRoot': '根作用域',

  'durable.lensGraphUnavailable': '此流程或作用域暂无法显示流程图，可在下方查看原始源码。',

  'durable.lensNeutral': '此图不是历史执行轨迹，未高亮节点的状态不能据此判断。',

  'durable.lensActive': '活动实例',

  'durable.lensRefreshing': '正在刷新运行详情…',

  'durable.lensWorkUnavailable': '无法确认当前未完成的工作，因此不标记节点状态。',

  'durable.lensPageOnly': '选择当前页中的实例，在流程图中定位对应节点。',

  'durable.lensUnmapped': '有 {{count}} 个实例无法定位到本次运行的流程定义。',

  'durable.lensNone': '当前页没有可在图中定位的活动实例。',

  'durable.lensLoading': '正在读取本次运行的定义…',

  'studio.runCenter': '发布与运行',
  'studio.durableIntro': '管理流程版本与部署，查看运行进度、等待中的工作及异常。',
  'studio.processIntro': '管理流程版本与部署，查看调用结果、运行指标和日志。',
  'studio.recentRun': '最近运行',
  'studio.recentRuns': '运行实例',
  'studio.noRuns': '还没有运行实例',
  'studio.signalUnavailable': '无法读取运行状态，请刷新连接后重试。',
  'studio.processEvidenceOnly': '当前主机使用 Durable 执行。',
  'studio.durableEvidenceDescription':
    '请在运行实例中查看执行事件、等待和结果。普通调用的指标及日志不适用于 Durable。',

  'studio.waits': '等待',
  'studio.timers': '定时器',
  'studio.effects': 'Effect',
  'studio.inspectRun': '查看运行详情',
  'studio.runStatus.RUNNABLE': '待运行',
  'studio.runStatus.RUNNING': '运行中',
  'studio.runStatus.WAITING': '等待中',
  'studio.runStatus.SUCCEEDED': '已完成',
  'studio.runStatus.FAILED': '失败',
  'studio.runStatus.CANCELLED': '已取消',

  'durable.title': '持久化运行',
  'durable.run': 'Run ID',
  'durable.refresh': '刷新',
  'durable.start': '启动运行',
  'durable.code': '流程编码',
  'durable.version': '精确版本',
  'durable.status': '运行状态',
  'durable.control': '执行控制',
  'durable.retryDiagnostic': '执行诊断',
  'durable.retryReason': '原因',
  'durable.retryCode': '诊断码',
  'durable.retryFaults': '连续故障次数',
  'durable.retryObservedAt': '记录时间',
  'durable.retryUnavailable': '暂无信息',
  'durable.retryTurnFault': '本轮执行或提交发生故障。',
  'durable.retryContinuationInvalid': '保存的执行状态无法通过校验。',
  'durable.retryOccurrenceResultInvalid': '已提交的 Wait、Timer 或 Effect 结果无法通过校验。',
  'durable.retryPublicationSealUnsupported': '当前存储不支持本轮请求的提前封存发布。',
  'durable.retryPublicationClosed': '发布已封存，本轮执行仍尝试追加发布记录。',
  'durable.retryUnknown': '服务器报告了执行异常，请根据诊断码排查。',
  'durable.created': '创建时间',
  'durable.more': '下一页',
  'durable.selector': '版本选择方式',
  'durable.target': '版本或 Alias',
  'durable.params': '输入参数（JSON）',
  'durable.objectParams': '参数必须是 JSON 对象',
  'durable.authority': '部署只修改别名路由，不会自动启动 Run。请在列表中查看运行状态。',
  'durable.retention':
    '这里只能查询保留的 Run。找不到记录（404）不代表该 Run ID 从未执行，请勿重用。',
  'durable.ambiguous': '尚未确认创建结果，请查询原 Run ID。系统不会自动重试创建请求。',
  'durable.unavailable': '当前服务器使用 ProcessEngine。请连接支持 Durable 的服务器。',
  'durable.loadingCapabilities': '正在确认服务器支持的执行方式…',
  'durable.previewTitle': 'Durable 草稿预览',
  'durable.previewExplanation': '在隔离预览环境运行当前草稿，并保存执行进度。',
  'durable.previewDisabled':
    '当前服务器未启用 Durable 草稿预览。请连接启用了该功能的独立预览服务器。',
  'durable.previewAdmissionDisabled': '当前预览服务器暂停接收新的 Run。',
  'durable.startPreview': '启动预览',
  'durable.accepted': '已创建 Run：',
  'durable.reserved': '已分配 Run ID：',
  'durable.newRun': '新建预览',
  'durable.backToRuns': '返回运行列表',
  'durable.readResult': '读取结果',
  'durable.result': '运行结果',
  'durable.pause': '暂停',
  'durable.resume': '恢复',
  'durable.cancel': '请求取消',
  'durable.inline': '直接定义',
  'durable.termination': '终止意图',
  'durable.active': '未完成工作',
  'durable.sectionNavigation': '运行详情导航',
  'durable.reviewCount': '待人工核实 {{count}} 项',
  'durable.runDetails': '运行详情',
  'durable.stopPolicy': '停止策略',
  'durable.waitConfirmed': '等待结果确认',
  'durable.boundedDrain': '限时等待后结束执行',
  'durable.drainDeadline': '原始等待截止时间',
  'durable.unresolvedAtSeal': '执行结束时的未决操作数',
  'durable.sealHistory':
    '执行结束时的未决操作数是历史记录。另列的 Effect 是当前结果仍不确定的操作，核实后数量可能减少。',
  'durable.sealedUncertain': '执行已结束，外部结果仍不确定',
  'durable.sealedUncertainExplanation':
    '该状态不能证明外部操作已取消。再次进行相关业务变更前，请核实原操作的实际结果。',
  'durable.unknownEffects': '结果不确定的 Effect',
  'durable.unknownSince': '结果不确定的起始时间',
  'durable.draining': '已请求终止，正在等待已发出工作的结果。',
  'durable.kind': '类型',
  'durable.element': '元素',
  'durable.review': '待人工核实',
  'durable.actions': '操作',
  'durable.resolve': '核实并处置',
  'durable.decision': '处置决定',
  'durable.decision.CONFIRM_SUCCEEDED': '确认外部操作成功',
  'durable.decision.CONFIRM_NOT_EXECUTED_RETRY': '确认未执行，允许重试',
  'durable.decision.FAIL_RUN': '按失败处置',
  'durable.reason': '处置原因',
  'durable.confirmedResult': '已确认的成功结果（JSON）',
  'durable.effectExplanation':
    '先核实外部操作结果。只有确认未执行时才能请求重试。此操作不会撤销终止请求；Run 已终止时，只处理 Effect 的未决结果，不会重新执行 Run。提交时会检查当前复核修订号。',
  'durable.controlExplanation': '暂停和取消请求可能需要时间生效，不会撤销已经发生的外部操作。',
  'durable.outboxExplanation':
    '这里只展示消息投递状态。Wait 凭证仅交给后端集成，不会在浏览器中显示。',
  'durable.deliveryStatus': '投递状态',
  'durable.outboxEventId': '事件 ID',
  'durable.outboxRevision': '投递修订号',
  'durable.outboxDecision.RETRY': '重试投递',
  'durable.outboxDecision.ABANDON': '放弃投递',
  'durable.outboxWaitReview': '此等待通知只能重试投递。重试不会重新执行流程，也不会完成等待。',
  'durable.outboxDeliveryReview': '仅处理此消息的投递，不会重新启动或取消原运行。',
  'durable.attempts': '投递次数',
  'durable.timeline': '运行事件',
  'durable.event': '事件',
  'durable.timelineExplanation':
    '这里展示本次查询的持久化事件，并非完整的节点执行轨迹。刷新可获取更新的快照。',
  'durable.actualDefinition': '流程定义与来源',
  'durable.rootDefinitionExplanation':
    '这里显示本次运行的根流程。不同子流程可能有同名节点，请用 Frontier ID 和实例序号，或 Effect ID，区分具体实例。',
  'durable.occurrence': '执行分支 / 实例序号',
  'durable.reviewRevision': '复核修订号',
  'durable.controlRevision': '控制修订号',
  'durable.operationViewChanged': '确认期间运行状态发生了变化。请核对最新状态，再发起操作。',

  // 流程管理

  'process.management': '流程管理',

  'process.managementDesc': '创建和编辑草稿，检查流程是否可以发布，并查看已发布版本。',

  'process.publish': '发布',
  'comparison.title': '变更审查',
  'comparison.choose': '选择对比报告',
  'comparison.replace': '更换报告',
  'comparison.local': '仅在浏览器读取 JSON（最大 5 MiB）。不会上传文件、执行流程或修改发布。',
  'comparison.reading': '正在读取对比报告…',
  'comparison.error': '无法读取对比报告',
  'comparison.invalid': '请选择 ./cf compare --json 生成的完整 UTF-8 报告。',
  'comparison.size': '报告超过 5 MiB。请减少样本或省略输出值后重新生成。',
  'comparison.example': '在本地或 CI 中生成示例报告',
  'comparison.counterexample':
    '用下面的规则检查同一批用例。六例都符合预期，但业务验收会发现反例。命令返回退出码 1，仍会写出报告。',
  'comparison.inputDigests': '输入文件摘要 · SHA-256',
  'comparison.verify.hint':
    '请选用独立维护的原始文件，每份不超过 1 MiB。文件仅在浏览器内核对。摘要一致只说明文件与报告所列摘要相符，无法证明报告真实，也不代表已批准发布。',
  'comparison.verify.unavailable':
    '请在支持 Web Crypto 的浏览器中通过 HTTPS 或 localhost 打开页面，再核对本地文件。',
  'comparison.verify.contract': '核对规则文件',
  'comparison.verify.cases': '核对用例文件',
  'comparison.verify.idle': '未核对',
  'comparison.verify.reading': '正在核对…',
  'comparison.verify.match': '摘要一致',
  'comparison.verify.mismatch': '摘要不一致',
  'comparison.verify.oversized': '文件超过 1 MiB',
  'comparison.verify.error': '无法核对，请重新选择文件。',
  'comparison.casesDigest': '回归用例',
  'comparison.overall.PASS': '本次检查通过',
  'comparison.overall.FAIL': '本次检查未通过',
  'comparison.overall.INCOMPLETE': '本次检查未完成',
  'comparison.contract': '独立业务验收',
  'comparison.noContract': '未提供验收规则，本次未检查业务要求。',
  'comparison.ruleCounts': '{{passed}} / {{total}} 条规则通过',
  'comparison.independent': '验收规则使用独立样本。它们不计入回归用例和调用点覆盖统计。',
  'comparison.rule.PASS': '通过',
  'comparison.rule.FAIL': '未通过',
  'comparison.rule.INCOMPLETE': '未完成',
  'comparison.rule.MAX_INCREASE': '相对变更前的增加值',
  'comparison.rule.MAX_DECREASE': '相对变更前的减少值',
  'comparison.rule.NON_DECREASING': '输入递增时，变更后的值不得下降',
  'comparison.rule.UNCHANGED': '与变更前保持一致',
  'comparison.samples': '{{total}} 个样本',
  'comparison.violations': '违反规则 {{total}} 次',
  'comparison.incomplete': '未完成 {{total}} 次',
  'comparison.firstViolation': '首个反例 · 样本 #{{sample}}',
  'comparison.conflictingCases': '用例 {{cases}} 的预期结果与这条规则冲突。请先确认业务要求。',
  'comparison.firstIncomplete': '首次未完成 · 样本 #{{sample}}',
  'comparison.baselineAtSample': '当前样本在变更前的值',
  'comparison.masked': '报告隐藏了具体数值。可在隔离环境中添加 --show-values 重新生成报告。',
  'comparison.reason.NO_OUTPUT': '未取得两侧的完整输出',
  'comparison.reason.MISSING_FIELD': '输出缺少指定字段',
  'comparison.reason.NOT_NUMERIC': '指定字段缺少可比较的数值，或超出了支持的精度范围',
  'comparison.actions':
    '内置示例可安全试用。用自己的流程运行 compare 会实际执行动作，请使用隔离的测试环境。',
  'comparison.root': '主流程源码摘要',
  'comparison.changedCalls': '变更调用点',
  'comparison.gaps': '覆盖有缺口',
  'comparison.changed': '输出变化',
  'comparison.checks': '两侧均符合预期',
  'comparison.visible': '含用例名和输出值，分享前请检查',
  'comparison.hidden': '用例名和输出值已隐藏',
  'comparison.limits':
    '结果来自本地预检和同输入双后端对比，仅代表本批样本，无法证明生产覆盖或应用兼容。',
  'comparison.calls': '子流程调用',
  'comparison.toCases': '跳到用例',
  'comparison.noCalls': '两侧均未发现子流程调用点。',
  'comparison.gateFailed': '未通过调用点覆盖检查，{{total}} 个变更调用点缺少命中证据',
  'comparison.gapsFound': '{{total}} 个变更调用点缺少命中证据',
  'comparison.gapExplanation':
    '变更前后须分别有样本命中对应调用点。新增只看变更后，移除只看变更前。',
  'comparison.evidence':
    '按每侧有路径证据的用例统计命中数。命中与输出变化同时出现，不能证明因果关系。',
  'comparison.search': '搜索调用方、节点或子流程',
  'comparison.onlyGaps': '只看覆盖缺口',
  'comparison.gap': '覆盖有缺口',
  'comparison.hits': '{{verified}} 例已验证，命中 {{hits}} 例',
  'comparison.unknownPaths': '另有 {{total}} 例路径未验证',
  'comparison.matching': '查看相关用例',
  'comparison.cases': '用例结果 · 共 {{total}} 例',
  'comparison.clear': '清除调用点筛选',
  'comparison.correlation': '显示任一侧命中此调用点的用例。命中不代表该调用导致输出变化。',
  'comparison.all': '全部',
  'comparison.unexpected': '预期不符',
  'comparison.unverified': '未验证',
  'comparison.noMatch': '没有符合筛选条件的记录。',
  'comparison.output.CHANGED': '输出变化',
  'comparison.output.UNCHANGED': '输出未变',
  'comparison.output.INCOMPLETE': '输出未验证',
  'comparison.before': '变更前',
  'comparison.after': '变更后',
  'comparison.CHANGED': '已变更',
  'comparison.UNCHANGED': '未变更',
  'comparison.ADDED': '新增',
  'comparison.REMOVED': '移除',
  'comparison.PASS': '符合预期',
  'comparison.OUTPUT_MISMATCH': '预期不符',
  'comparison.EXECUTION_FAILED': '执行失败',
  'comparison.TRIGGER': '等待触发',
  'comparison.INVALID_OUTPUT': '输出无效',
  'comparison.MODES_DISAGREE': '双后端结果不一致',
  'comparison.hit': '命中',
  'comparison.notHit': '未命中',
  'comparison.absent': '无此调用',
  'comparison.showFields': '查看字段差异',
  'comparison.hideFields': '收起字段差异',
  'comparison.missing': '无此字段',

  'publicationCheck.title': '发布检查',
  'publicationCheck.readOnly': '本次检查不会发布版本，也不会改变路由。',
  'publicationCheck.revision': '草稿修订',
  'publicationCheck.pending': '正在检查草稿和引用的子流程版本…',
  'publicationCheck.passed': '发布检查通过',
  'publicationCheck.existing': '本次发布请求已有保存的版本。',
  'publicationCheck.readiness':
    '请另行确认运行环境是否就绪。本次检查无法确认版本是否已安装或路由是否生效。',
  'publicationCheck.saved': '已保存版本',
  'publicationCheck.planned': '拟发布版本',
  'publicationCheck.noBindings': '该版本没有调用子流程。',
  'publicationCheck.failed': '暂时无法确认该修订可发布',
  'publicationCheck.stale': '草稿已更新。请刷新列表后重新检查新修订。',
  'publicationCheck.exactVersion':
    '请为子流程指定已发布的精确版本。使用类路径引用的子流程无法随父流程发布。',
  'publicationCheck.missingDependency':
    '未找到指定的子流程版本。请先发布子流程，或在当前命名空间中选择已有版本。',
  'publicationCheck.dependency': '子流程 · {{dependency}}',
  'publicationCheck.unsupported': '当前服务器不支持发布检查。',
  'publicationCheck.unverified':
    '未能核实本次草稿修订的检查结果。请刷新列表后重试。如果问题持续，请确认服务器是否支持发布检查。',
  'publicationCheck.reload': '刷新草稿列表',
  'publicationCheck.back': '返回草稿列表',

  'process.code': '流程编码',

  'process.name': '流程名称',

  'process.type': '流程类型',

  'process.updatedAt': '更新时间',

  'process.allTypes': '全部类型',

  'process.create': '创建流程',

  'process.import': '导入流程',

  'process.deleteSuccess': '草稿已删除',

  'process.duplicateSuccess': '流程已复制',

  'process.createdBy': '创建人',

  'process.deleteError': '未能确认草稿已删除，请刷新列表后再试。',

  'process.duplicateError': '未能确认复制结果，请刷新列表后再试。',

  'process.createError': '未能确认创建结果，请刷新列表后再试。',

  'process.newProcessDefaultName': '未命名流程',

  'process.duplicateSuffix': '（副本）',

  'process.publishSuccess': '流程已发布',

  'process.projectionPending': '版本已保存，制品投影尚未完成。',
  'process.projectionRetry':
    '请在当前页面对同一草稿修订重试发布，系统会沿用已保存的版本。确认投影完成后再调整路由。',
  'process.publishCommitted': '版本已保存，请核对运行时就绪状态。',
  'process.publishUnknown': '发布结果尚未确认。',
  'process.publishRecovery': '请先查看已发布版本。再次发布同一草稿修订时，将重试原请求。',
  'process.discardPending': '忘记本次请求',
  'process.discardPendingWarning': '已保存的版本不会撤销。再次发布同一草稿修订可能创建另一个版本。',
  'process.publishError': '发布失败，请查看诊断信息。',

  'process.preflightNextSteps':
    '先在设计器中检查节点、连线和属性。若仍无法定位原因，请让服务器维护者使用发布失败时的同一份定义、引擎配置和依赖，在宿主环境复现。',

  'process.importSuccess': '流程已导入',

  'process.importError': '导入失败，请检查 XML 后重试。',

  // 监控

  'monitoring.partialLoadError': '部分监控数据刷新失败',

  'monitoring.partialLoadErrorDescription':
    '暂不可用：{{sources}}。其他面板继续刷新，受影响面板保留最近一次成功加载的数据。',

  'monitoring.staleData': '刷新失败，显示上次加载的数据',

  'monitoring.source.metrics': '执行指标',

  'monitoring.source.trends': '执行趋势',

  'monitoring.source.topProcesses': '流程排行',

  'monitoring.source.errors': '最近错误',

  'monitoring.source.versionDistribution': '版本分布',

  'monitoring.source.deployRuntime': '部署运行时',

  'monitoring.source.routingOutboxControl': '部署任务队列',

  'monitoring.source.asyncHealth': '异步调用队列',

  // 部署管理

  'deployment.processName': '流程',

  'deployment.version': '版本',

  'deployment.alias': '别名',

  'deployment.alias.dev': '开发（DEV）',

  'deployment.alias.staging': '预发（STAGING）',

  'deployment.alias.production': '生产（PRODUCTION）',

  'deployment.loadDetailError': '加载部署详情失败。',

  'deployment.operation': '操作类型',

  'deployment.operation.deploy': '部署',

  'deployment.operation.rollback': '回滚',
  'deployment.operation.retire': '下线别名',
  'deployment.retiredAlias': '已下线',
  'deployment.retireAlias': '下线别名',
  'deployment.retireConfirm': '确认下线此别名？',
  'deployment.retireWarning':
    '别名下线生效后，通过它发起的新执行将被拒绝。已发布版本及已接受的执行会保留。',
  'deployment.retireSuccess': '别名下线已提交',
  'deployment.retireError': '尚未确认别名下线结果，请检查当前路由和部署历史。',

  'deployment.strategy': '策略',

  'deployment.strategy.all_at_once': '全量切换',

  'deployment.strategy.canary': '灰度发布',

  'deployment.status': '状态',

  'deployment.detail': '部署详情',

  'deployment.baselineVersion': '基线版本',

  'deployment.baseRouteRevision': '起始路由修订号',

  'deployment.routeRevision': '应用后路由修订号',

  'deployment.deployedAt': '部署时间',

  'deployment.newDeployment': '新建部署',

  'deployment.deploySuccess': '部署成功',

  'deployment.rollback': '回滚',

  'deployment.rollbackSuccess': '回滚路由已提交',

  'deployment.rollbackConfirm': '确认回滚',

  'deployment.rollbackWarning': '是否恢复到本次部署的基线版本？',

  'deployment.routeChanged': '当前路由已变更，部署数据已刷新。',

  'deployment.routeSuperseded': '新的部署已修改此路由，不能再操作本次部署。',

  'deployment.abortMissingBaseline': '无法中止灰度：基线版本不可用。',

  'deployment.rollbackMissingBaseline': '无法回滚：基线版本不可用。',

  'deployment.routeControl': '路由控制',

  'deployment.rollbackHint': '回滚会新增一条部署记录，并恢复基线版本。',

  'deployment.partialRefresh': '操作已完成，但路由或事件数据刷新失败。',

  'deployment.abort': '中止灰度',

  'deployment.abortSuccess': '灰度中止已提交',

  'deployment.abortConfirm': '中止灰度',

  'deployment.abortWarning': '是否中止灰度，并将全部流量切回稳定版本？',

  'deployment.processCode': '流程编码',

  'deployment.selectProcessPlaceholder': '选择要部署的流程',

  'deployment.canaryWeightBps': '灰度流量权重',

  'deployment.notes': '备注',

  'deployment.notesPlaceholder': '填写部署备注…',

  'deployment.status.in_progress': '进行中',

  'deployment.status.completed': '已完成',

  'deployment.status.aborted': '已中止',

  'deployment.history': '部署历史',

  'deployment.noEvents': '暂无部署事件',

  'deployment.event.CANARY_STARTED': '开始灰度',

  'deployment.event.COMPLETED': '部署完成',

  'deployment.event.CANARY_WEIGHT_UPDATED': '灰度权重已更新',

  'deployment.event.PROMOTED': '已全量发布',

  'deployment.event.ABORTED': '灰度已中止',
  'deployment.event.RETIRED': '别名已下线',

  'deployment.event.enteredPhase': '状态变更为 {{phase}}',

  'deployment.event.phaseTransition': '{{from}} → {{to}}',

  'deployment.event.targetWeight': '目标权重：{{weight}}%',

  'deployment.event.actor': '变更人：{{actor}}',

  'deployment.phase.in_progress': '进行中',

  'deployment.phase.completed': '已完成',

  'deployment.phase.aborted': '已中止',

  'deployment.canaryControl': '灰度发布',

  'deployment.canaryControlHint':
    '查看灰度指标，调整候选版本的流量比例，或切换全部流量至候选版本或稳定版本。',

  'deployment.updateCanary': '调整权重',

  'deployment.canaryUpdated': '灰度权重变更已提交',

  'deployment.canaryUpdateError': '更新灰度权重失败。',

  'deployment.evaluateHealth': '健康评估',

  'deployment.healthEvaluationError': '灰度健康评估失败。',

  'deployment.health.healthy': '灰度评估通过',

  'deployment.health.unhealthy': '灰度评估未通过',

  'deployment.health.insufficient_data': '灰度样本不足',

  'deployment.health.candidateSamples': '候选版本样本数',

  'deployment.health.baselineSamples': '基线版本样本数',

  'deployment.health.candidateErrorRate': '候选错误率',

  'deployment.health.candidateP95': '候选版本 P95 延迟',

  'deployment.promoteCanary': '全量发布',

  'deployment.canaryPromoted': '候选版本的全量路由已提交',

  'deployment.commitPending': '路由已保存，请核对当前路由与运行时就绪状态。',
  'deployment.commitUnknown': '路由变更尚未确认。请先核对部署历史与当前路由，再决定是否重试。',
  'deployment.canaryPromoteError': '候选版本全量发布失败。',

  'deployment.promoteConfirm': '确认全量发布',

  'deployment.promoteWarning.healthy': '最近一次健康评估已通过，是否将全部流量切换到候选版本？',

  'deployment.promoteWarning.unhealthy': '最近一次健康评估未通过，是否仍将全部流量切换到候选版本？',

  'deployment.promoteWarning.insufficient_data': '当前样本不足，是否仍要全量发布候选版本？',

  'deployment.promoteWarning.notEvaluated': '当前候选版本尚未执行健康评估，是否仍要全量发布？',

  // 部署向导

  'deployment.wizard.title': '部署',

  'deployment.wizard.subtitle': '选择已发布的流程版本，为别名配置路由，核对后部署。',

  'deployment.wizard.selectProcess': '选择流程',

  'deployment.wizard.selectAlias': '选择别名',

  'deployment.wizard.confirm': '核对信息',

  'deployment.wizard.step1.desc': '选择要部署的流程',

  'deployment.wizard.step2.desc': '选择路由别名',

  'deployment.wizard.step3.desc': '核对信息并部署',

  'deployment.wizard.selectProcessLabel': '流程',

  'deployment.wizard.selectProcessRequired': '请选择要部署的流程',

  'deployment.wizard.versionRequired': '请选择已发布版本',

  'deployment.wizard.versionPlaceholder': '选择已发布版本',

  'deployment.wizard.noPublishedVersions': '暂无已发布版本',

  'deployment.wizard.versionLoadFailed': '加载已发布版本失败',

  'deployment.wizard.selectAliasRequired': '请输入路由别名',

  'deployment.wizard.selectAliasPlaceholder': '别名',

  'deployment.wizard.aliasInvalid':
    '长度为 1–64，只能使用字母、数字、点、下划线或连字符，且必须以字母或数字开头。',

  'deployment.wizard.step1.hint': '部署前请确认流程已完成测试。',

  'deployment.wizard.step2.warningTitle': '此别名可能正在使用',

  'deployment.wizard.step2.warningDesc': '确认所选版本可以处理该别名的业务流量。',

  'deployment.wizard.confirmTitle': '确认部署',

  'deployment.wizard.processType': '流程类型',

  'deployment.wizard.readyTitle': '准备部署',

  'deployment.wizard.readyDesc': '核对版本、别名和流量分配后部署。',

  'deployment.wizard.deployFailed': '尚未确认部署结果。请检查当前路由，或保持表单不变后重试。',

  'process.preflightNode': '节点：{{nodeId}}',
  'process.preflightLocate': '在设计器中定位 {{nodeId}}',
  'process.preflightField': '字段：{{fieldPath}}',

  'publishedVersion.review': '审阅版本',
  'publishedVersion.title': '已发布版本：{{code}} @ {{version}}',
  'publishedVersion.immutable': '此版本的内容已经固定，之后修改草稿或别名不会影响它。',
  'publishedVersion.digest': '版本摘要',
  'publishedVersion.publishedAt': '发布时间',
  'publishedVersion.publishedBy': '发布人',
  'publishedVersion.sourceRevision': '发布时的草稿修订号',
  'publishedVersion.noSourceRevision': '未记录',
  'publishedVersion.changelog': '发布说明',
  'publishedVersion.topology': '流程图（只读）',
  'publishedVersion.callBindings': '已固定的子流程版本',
  'publishedVersion.source': '已发布 XML 源码',
  'publishedVersion.unavailable': '无法读取或确认此版本的内容，请重试。',
  'publishedVersion.demoUnavailable': '演示模式没有真实的发布版本源码。',
  'deployment.wizard.routeReview': '核对当前路由',
  'deployment.wizard.routeReading': '正在读取当前路由…',
  'deployment.wizard.initialRouteFailed': '无法读取当前路由，请重试后再确认部署。',
  'deployment.wizard.submittedRoute':
    '以下是请求提交时使用的路由修订号。若未确认部署结果，重试会沿用同一请求。',
  'deployment.wizard.currentCandidateWeight': '当前候选权重',
  'deployment.wizard.targetStableVersion': '变更后稳定版本',
  'deployment.wizard.targetCandidateVersion': '变更后候选版本',
  'deployment.wizard.targetCandidateWeight': '变更后候选权重',
  'deployment.wizard.canaryNeedsStable': '灰度发布需要稳定版本。首次部署此别名时，请选择全量切换。',

  'deployment.wizard.notCommitted': '本次请求未提交。请先核对之前的部署记录，再决定是否重试。',
  'deployment.wizard.originalRoute': '原请求的路由修订号为 {{revision}}',
  'deployment.wizard.retryReceipt': '查询已提交的部署',
  'deployment.wizard.alreadyStable': '该版本已接收此别名的全部流量。',
  'deployment.wizard.routeConflict': '当前路由已变更',
  'deployment.wizard.routeConflictDescription':
    '路由已经变化，本次部署未提交。读取并核对最新路由后再部署。',
  'deployment.wizard.reloadRoute': '重新读取当前路由',
  'deployment.wizard.routeReloadFailed': '读取路由失败，本次未发起新部署。请重试读取，再确认部署。',
  'deployment.wizard.refreshedRouteRevision': '当前路由修订号：{{revision}}',
  'deployment.wizard.reviewRefreshedRoute': '核对下方最新路由。点击「部署」后才会提交变更。',
  'deployment.wizard.currentStableVersion': '当前稳定版本',
  'deployment.wizard.currentCandidateVersion': '当前候选版本',
  'deployment.wizard.noCandidate': '无候选版本',
  'deployment.wizard.routeAbsent': '此别名尚未绑定版本，部署时将创建路由。',

  'deployment.wizard.deploySuccess': '部署已提交',

  'deployment.wizard.deploySuccessDesc':
    '已提交「{{process}}」到 {{alias}} 的部署变更。执行节点可能尚未全部就绪。',

  'deployment.wizard.viewDeployment': '查看部署',

  'deployment.wizard.continueDeploy': '新建部署',

  'deployment.wizard.deploying': '部署中…',

  // 监控

  'monitoring.sectionNavigation': '监控页内导航',
  'monitoring.title': '监控',

  'monitoring.subtitle': '查看调用次数、失败率、任务积压和部署状态。',

  'monitoring.totalExecutions': '总执行次数',

  'monitoring.successExecutions': '成功次数',

  'monitoring.failedExecutions': '失败次数',

  'monitoring.successRate': '成功率',

  'monitoring.executionTrends': '执行趋势',

  'monitoring.topProcesses': '流程排行',

  'monitoring.recentErrors': '最近错误',

  'monitoring.noData': '暂无数据',

  'monitoring.noErrors': '暂无错误',

  'monitoring.success': '成功',

  'monitoring.failed': '失败',

  'monitoring.opsControlPlane': '运维状态',

  'monitoring.opsActionFailed': '操作失败',

  'monitoring.opsRefreshFailed': '操作已完成，但状态刷新失败',

  'monitoring.deploymentOutbox': '部署任务队列',

  'monitoring.deploymentRunning': '部署任务投递中',

  'monitoring.deploymentStopped': '部署任务投递已停止',

  'monitoring.outboxPending': '待处理',

  'monitoring.outboxProcessing': '处理中',

  'monitoring.outboxExpiredClaims': '租约已过期',

  'monitoring.outboxDeadLetters': '死信',

  'monitoring.dispatcherRunning': '投递服务',

  'monitoring.deploymentDeadLettersRequeued': '部署死信任务已重新入队',

  'monitoring.requeueDeploymentDeadLetters': '重新入队部署死信任务',

  'monitoring.requeueDeploymentDeadLettersConfirm': '确认重新入队全部部署死信任务？',

  'monitoring.requeueDeploymentDeadLettersWarning': '这些部署任务将再次尝试执行。',

  'monitoring.asyncInvocationQueue': '异步调用队列',

  'monitoring.asyncInvocationQueueTitle': '异步调用重试队列（持久化）',

  'monitoring.asyncReady': '待执行',

  'monitoring.asyncOldestReady': '最长等待时间',

  'monitoring.asyncDelayed': '延迟中',

  'monitoring.asyncRunning': '执行中',

  'monitoring.asyncExpired': '租约已过期',

  'monitoring.asyncDeadLetters': '死信',

  'monitoring.asyncWorker': '工作节点',

  'monitoring.asyncLease': '租约',

  'monitoring.asyncConcurrency': '并发上限',

  'monitoring.asyncDeadLettersRequeued': '所选调用的重新入队请求已处理',

  'monitoring.requeueAsyncInvocationDeadLetters': '重新入队异步调用死信',

  'monitoring.requeueAsyncDeadLettersConfirm': '确认重新入队这 {{count}} 条异步调用死信？',

  'monitoring.requeueAsyncDeadLettersWarning':
    '这些调用可能再次执行业务操作。本次仅重新入队下列调用及对应的重投代次，状态已变化的调用会被跳过。',
  'monitoring.noAsyncDeadLetters': '当前没有可重新入队的异步调用死信。',
  'monitoring.asyncRequeuePrepareFailed': '无法读取待核实的调用记录，尚未提交重投请求。',
  'monitoring.asyncRequeueConflicts':
    '已重新入队 {{requeued}} 条，另有 {{conflicts}} 条状态已变化或不可用。请核对最新状态，再决定是否重试。',
  'monitoring.invocationRequeueTarget': '{{id}} · 重投代次 {{redrive}}',
  'monitoring.invocationRequeueFailed': '尚未确认重投结果，正在刷新状态。请核对后再提交。',

  'monitoring.invocationLedgerEyebrow': '持久化异步执行',

  'monitoring.invocationLedger': '异步调用记录',

  'monitoring.invocationLedgerDescription': '查看每次调用的执行尝试、重试记录及引擎调用链路。',

  'monitoring.invocationLedgerStale': '调用记录刷新失败，显示上次加载的数据',

  'monitoring.invocationProcessFilter': '流程编码',

  'monitoring.invocationStatusFilter': '调用状态',

  'monitoring.invocationProcess': '流程',

  'monitoring.invocationId': '调用 ID',

  'monitoring.invocationTraceId': '链路 ID',

  'monitoring.invocationStatus': '状态',

  'monitoring.invocationStatus.queued': '排队中',

  'monitoring.invocationStatus.running': '执行中',

  'monitoring.invocationStatus.succeeded': '成功',

  'monitoring.invocationStatus.dead_letter': '死信',

  'monitoring.invocationAttempts': '执行尝试',

  'monitoring.invocationAttemptSummary':
    '累计 {{total}} 次 · 本轮 {{current}}/{{maximum}} 次 · 重新入队 {{redrives}} 次',

  'monitoring.invocationVersion': '实际版本',

  'monitoring.invocationUpdatedAt': '更新时间',

  'monitoring.invocationDetail': '异步调用详情',

  'monitoring.invocationDetailFailed': '加载调用详情失败',

  'monitoring.invocationAttemptHistory': '执行历史',

  'monitoring.invocationAttemptGeneration': '重新入队：{{redrive}} 次 · 执行尝试：{{attempt}} 次',

  'monitoring.invocationWorker': '工作节点',

  'monitoring.invocationStartedAt': '开始',

  'monitoring.invocationFinishedAt': '结束',

  'monitoring.invocationNextAttemptAt': '下次尝试',

  'monitoring.invocationDuration': '耗时',

  'monitoring.invocationAttemptFailed': '执行尝试失败',

  'monitoring.invocationOutcome.running': '执行中',

  'monitoring.invocationOutcome.succeeded': '成功',

  'monitoring.invocationOutcome.failed': '失败',

  'monitoring.invocationOutcome.lease_expired': '租约过期',

  'monitoring.invocationDisposition.succeeded': '已完成',

  'monitoring.invocationDisposition.retry_scheduled': '已安排重试',

  'monitoring.invocationDisposition.dead_lettered': '已移入死信队列',

  'monitoring.noInvocations': '暂无异步调用',

  'monitoring.noInvocationAttempts': '暂无执行尝试',

  'monitoring.requeueInvocation': '重新入队',

  'monitoring.invocationRequeued': '调用已重新入队',

  'monitoring.invocationRequeueConfirm': '是否重新入队这条死信调用？',

  'monitoring.invocationRequeueWarning':
    '请先解决导致失败的问题。重新入队采用至少一次投递，可能导致外部操作重复执行。',

  'monitoring.statusUnavailable': '状态不可用',

  'monitoring.unavailable': '不可用',

  'monitoring.runtimeStatus.healthy': '健康',

  'monitoring.runtimeStatus.degraded': '降级',

  'monitoring.runtimeStatus.down': '中断',

  'monitoring.runtimeStatus.stopped': '已停止',

  'monitoring.runtimeStatus.unavailable': '不可用',

  'monitoring.deployRuntime': '部署运行时',

  'monitoring.deployRuntimeLocalNode': '当前节点诊断',

  'monitoring.deployRuntimeAvailable': '运行时热部署可用',

  'monitoring.deployRuntimeUnavailable': '运行时热部署不可用',

  'monitoring.runtimeStarted': '已启动',

  'monitoring.runtimeInflight': '并发安装',

  'monitoring.runtimeDesiredAliases': '目标别名',

  'monitoring.runtimeLocalReadyAliases': '当前节点已就绪的别名',

  'monitoring.runtimePendingAliases': '同步中的别名',

  'monitoring.runtimeFailedAliases': '同步失败的别名',

  'monitoring.runtimeDemanded': '所需版本',

  'monitoring.runtimeBackedOff': '等待重试的版本',

  'monitoring.runtimeListRange': '第 {{start}}–{{end}} 项，共 {{total}} 项',

  'monitoring.runtimeAliases': '别名同步状态',

  'monitoring.runtimeAliasState.local_ready': '当前节点已就绪',

  'monitoring.runtimeAliasState.pending': '同步中',

  'monitoring.runtimeAliasState.failed': '失败',

  'monitoring.runtimeAliasRevisions': '目标 r{{desired}}，当前节点就绪 r{{localReady}}',

  'monitoring.runtimeDemandedList': '所需版本',

  'monitoring.runtimeBackedOffList': '等待重试',

  'monitoring.runtimeDeployedList': '本地已安装',

  'monitoring.versionDistribution': '版本分布',

  'monitoring.version': '版本',

  'monitoring.timeRange.1h': '近 1 小时',
  'monitoring.timeRangeLabel': '时间范围',

  'monitoring.timeRange.6h': '近 6 小时',

  'monitoring.timeRange.24h': '近 24 小时',

  'monitoring.timeRange.7d': '近 7 天',

  'monitoring.timeRange.30d': '近 30 天',

  // 日志

  'logs.title': '日志',

  'logs.subtitle': '按流程、时间和状态筛选日志，查看执行结果与失败原因。',

  'logs.namespace': '命名空间',

  'logs.requestedVersion': '请求版本',

  'logs.effectiveVersion': '实际版本',

  'logs.routingSource': '路由来源',

  'logs.routingSource.alias': '别名路由',

  'logs.routingSource.version': '指定版本',

  'logs.routingSource.definition': '当前流程定义',

  'logs.routeAlias': '路由别名',

  'logs.routeRevision': '路由修订号',

  'logs.endTime': '结束时间',

  'logs.dateRange': '执行时间范围',

  'logs.startDatePlaceholder': '开始日期',

  'logs.endDatePlaceholder': '结束日期',

  'logs.processCode': '流程编码',

  'logs.invocationId': '调用 ID',

  'logs.traceId': '链路 ID',

  'logs.status': '状态',

  'logs.duration': '耗时',

  'logs.startTime': '开始时间',

  'logs.searchPlaceholder': '搜索日志…',

  'logs.selectStatus': '选择状态',

  'logs.export': '导出',

  'logs.purge': '清理日志',

  'logs.purgeTitle': '清理历史执行日志',

  'logs.purgeBefore': '清理此时间之前的日志',

  'logs.purgeWarning': '此操作将永久删除截止时间之前的执行日志，无法撤销。',

  'logs.purgeConfirm': '确认清理',

  'logs.purgeSuccess': '已清理 {{count}} 条执行日志',

  'logs.purgeFailed':
    '清理中断。本次已确认删除 {{count}} 条，最后一批结果未确认。请核对刷新后的列表再重试。',

  'logs.noData': '暂无执行日志',

  // 通用筛选

  'filters.clear': '清空筛选',

  'filters.active': '当前筛选：',

  'filters.difficulty': '难度',

  'filters.category': '分类',

  'filters.search': '搜索',

  'filters.resultCount': '共找到 {{count}} 个示例',

  // 排序

  'sort.name': '按名称',

  'sort.difficulty': '按难度',

  'sort.duration': '按时长',

  // 日志详情

  'logs.detail': '日志详情',

  'logs.errorCode': '错误码',

  'logs.errorMessage': '错误信息',

  'logs.exportSuccess': '导出成功',

  'logs.status.success': '成功',

  'logs.status.failed': '失败',

  // 流程操作

  'process.searchPlaceholder': '搜索流程…',

  'process.deleteConfirm': '删除此草稿？已发布版本和部署将保留。',

  // 部署筛选与校验

  'deployment.management': '部署管理',

  'deployment.managementDesc': '查看流程版本、别名和流量分配，追踪部署及路由变化。',

  'deployment.canaryRange': '灰度权重必须介于 1–9,999 个基点。',
  'deployment.canaryInteger': '灰度权重必须为整数基点值。',

  'deployment.canaryRequired': '请输入灰度流量权重。',

  'deployment.health.reason.withinThresholds': '灰度指标均符合配置的阈值。',

  'deployment.health.metricsScope': '指标范围',

  'deployment.health.metricsScope.workbench_server': '当前 Workbench 服务',

  'deployment.health.metricsSource': '指标来源',

  'deployment.health.metricsSource.execution_logs': '执行日志',

  'deployment.deploy': '部署',

  // 部署列表

  'deployment.searchPlaceholder': '按流程编码或部署 ID 搜索',

  'deployment.filterStatus': '选择状态',

  'deployment.filterAlias': '选择别名',

  // 运维概览

  'operate.title': '运维',

  'operate.subtitle': '管理流程版本和部署，查看执行记录及运行状态。',

  'operate.deploy': '部署流程',

  'operate.monitor': '监控',

  'operate.explore': '运维工具',

  'monitoring.runtimeTopology': '运行时拓扑',

  'monitoring.runtimeTopology.embedded': '内嵌',

  'monitoring.runtimeTopology.distributed': '分布式',

  'operate.processMgmt': '流程管理',

  'operate.processMgmtDesc': '编辑草稿，检查发布条件，查看已发布版本。',

  'operate.deployMgmt': '部署管理',

  'operate.deployMgmtDesc': '将已发布版本部署到指定别名，管理灰度流量与版本切换。',

  'operate.realtimeMonitor': '监控',

  'operate.realtimeMonitorDesc': '查看调用指标、任务积压和部署状态。',

  'operate.logQuery': '日志',

  'operate.logQueryDesc': '按流程、时间或状态查找执行日志。',

  'operate.processesWithAliases': '已配置别名的流程',

  'operate.unit.process': '个',

  'operate.unit.items': '次',

  'operate.unit.times': '次',

  'operate.processExecutions': '最近 24 小时执行次数',

  'operate.successRate': '成功率',

  'operate.failedExecutions': '失败次数',

  'operate.recentDeploys': '最近部署',

  'operate.noRecentDeployments': '暂无部署记录',

  'operate.recentDeploymentsUnavailable': '最近部署暂不可用',

  'operate.viewAll': '查看全部',

  'operate.deploying': '部署中',

  'operate.failed': '失败',

  'operate.pending': '等待中',

  // 监控错误详情

  'monitoring.errorCount': '次数',

  'monitoring.lastOccurred': '最近发生',

  // 设计器

  'process.editInDesigner': '在设计器中编辑',
} as const

export default zhOperate
