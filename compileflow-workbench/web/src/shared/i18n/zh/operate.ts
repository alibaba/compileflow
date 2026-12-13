const zhOperate = {
  'executions.browse': '选择',
  'executions.chooseProcess': '选择已发布流程',
  'executions.chooseVersion': '选择已发布版本',
  'executions.publishedOnly': '仅显示已发布的流程，包括草稿已删除的流程。',
  'executions.catalogSearch': '按前缀搜索',
  'executions.catalogUnavailable': '无法加载已发布的流程或版本。可以重试，或手动输入准确的标识。',
  'executions.catalogEmpty': '没有匹配的已发布流程或版本。',
  'executions.moreChoices': '加载更多',
  'monitoring.sectionNavigation': '监控页内导航',
  'monitoring.runtimeListRange': '第 {{start}}–{{end}} 项，共 {{total}} 项',
  'executions.simulateTimeout': '模拟首次执行超时（可在调用账本重试）',
  'executions.simulated': '已记录本次模拟执行',
  'executions.simulationHint': '选择已发布的版本或别名，模拟执行结果会同步到监控和日志。',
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
  'executions.title': '已发布流程执行',
  'executions.description': '执行不可变 Version 或明确指定的 Alias，并查看持久化调用记录。',
  'executions.namespace': 'Workbench 命名空间：default',
  'executions.attempts':
    '每次提交最多进行一次完整流程调用。显式重投死信前，请在调用账本中核实已有业务副作用。',
  'executions.submit': '执行已发布流程',
  'executions.ledger': '打开调用账本',
  'executions.reserved': '已分配调用 ID，尚未确认 Server 已接纳。',
  'executions.observed': '已找到持久化调用记录',
  'executions.unknown':
    '接纳结果尚不确定，请查询同一个调用 ID。暂未找到记录不能证明原请求不会随后被接纳；另建调用可能重复执行原业务。',
  'executions.readFailed': '尚无法确认调用的最新状态。',
  'executions.query': '查询此调用',
  'executions.new': '另建一次执行',
  'executions.response': '查看精确执行响应',
  'executions.durable': '当前 Server 使用 Durable，请前往持久化运行创建实例。',

  'durable.loadingList': '正在加载…',
  'durable.refreshingList': '正在刷新…',
  'durable.noResults': '没有符合条件的记录',
  'durable.listUnavailable': '记录加载失败，请重试。',
  'durable.workUnavailable': '未完成工作读取失败，当前无法确认完整列表。',
  'durable.timelineUnavailable': '运行事件读取失败。',
  'durable.lastSuccessfulPage': '下方保留上次成功读取的一页，尚未取得下一页。',

  'durable.dueAt': '计划唤醒 / 截止时间',
  'durable.requiredFields': '请补全必填项',
  'studio.runCenter': '发布与运行',
  'studio.durableIntro': '管理流程版本与部署，查看运行进度、等待中的工作及异常。',
  'studio.processIntro': '管理流程版本与部署，查看调用结果、运行指标和日志。',
  'studio.recentRun': '最近运行',
  'studio.recentRuns': '运行实例',
  'studio.noRuns': '还没有运行实例',
  'studio.signalUnavailable': '无法读取运行状态，请刷新连接后重试。',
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
  'durable.start': '创建 Run',
  'durable.code': '流程编码',
  'durable.version': '精确版本',
  'durable.status': '运行状态',
  'durable.control': '执行控制',
  'durable.retryDiagnostic': '执行诊断',
  'durable.retryReason': '原因',
  'durable.retryCode': '诊断码',
  'durable.retryFaults': '连续故障次数',
  'durable.retryObservedAt': '观测时间',
  'durable.retryUnavailable': '暂无信息',
  'durable.retryTurnFault': '本轮执行或提交发生故障。',
  'durable.retryContinuationInvalid': '保存的执行状态无法通过校验。',
  'durable.retryOccurrenceResultInvalid': '已提交的 Wait、Timer 或 Effect 结果无法通过校验。',
  'durable.retryPublicationSealUnsupported': '当前存储不支持本轮请求的提前封存发布。',
  'durable.retryPublicationClosed': '发布已封存，本轮执行仍尝试追加发布记录。',
  'durable.retryUnknown': '服务端报告了执行诊断，请结合诊断码排查原因。',
  'durable.created': '时间',
  'durable.more': '下一页',
  'durable.selector': '版本选择方式',
  'durable.target': '版本或 Alias',
  'durable.params': '输入参数 JSON',
  'durable.objectParams': '参数必须是 JSON 对象',
  'durable.authority': '部署会保存别名路由。可在 Run 列表中查看 Run 是否已启动及其执行进度。',
  'durable.retention':
    '查询只覆盖仍保留的 Run。404 不能证明这个 Run ID 从未执行；请勿重用 Run ID。',
  'durable.ambiguous': '响应不确定时，查询同一个 Run ID。创建请求不会自动重试。',
  'durable.unavailable': '当前 Server 使用普通 ProcessEngine。请连接启用 Durable 的 Server。',
  'durable.loadingCapabilities': '正在读取 Server 执行能力…',
  'durable.previewTitle': 'Durable 草稿运行',
  'durable.previewExplanation': '在预览环境中运行当前草稿，并保存执行进度。',
  'durable.previewDisabled':
    '当前 Server 未启用 Durable 草稿运行。请连接已启用草稿运行的隔离预览 Server。',
  'durable.previewAdmissionDisabled': '当前预览服务器暂停接收新的 Run。',
  'durable.startPreview': '创建预览 Run',
  'durable.accepted': '已创建 Run：',
  'durable.reserved': '已分配 Run ID：',
  'durable.newRun': '另建一个 Run',
  'durable.backToRuns': '返回 Run 列表',
  'durable.readResult': '读取结果',
  'durable.result': '运行结果',
  'durable.pause': '暂停',
  'durable.resume': '恢复',
  'durable.cancel': '请求取消',
  'durable.inline': '直接定义',
  'durable.termination': '终止意图',
  'durable.active': '未完成工作',
  'durable.stopPolicy': '停止策略',
  'durable.waitConfirmed': '等待结果确认',
  'durable.boundedDrain': '限时等待后结束执行',
  'durable.drainDeadline': '原始等待截止时间',
  'durable.unresolvedAtSeal': '执行结束时的未决操作数',
  'durable.sealHistory':
    '执行结束时的未决操作数是历史记录。当前结果不确定的操作另行展示，可在核实后减少。',
  'durable.sealedUncertain': '执行已结束，外部结果仍不确定',
  'durable.sealedUncertainExplanation':
    '该状态不能证明外部操作已取消。再次进行相关业务变更前，请核实原操作的实际结果。',
  'durable.unknownEffects': '结果不确定的 Effect',
  'durable.unknownSince': '外部结果未决起点',
  'durable.draining': '已记录终止意图，仍在等待已发出的工作收敛。',
  'durable.kind': '类型',
  'durable.element': '元素',
  'durable.review': '待人工核实',
  'durable.actions': '操作',
  'durable.resolve': '核实并处置',
  'durable.decision': '处置决定',
  'durable.reason': '处置原因',
  'durable.confirmedResult': '已核实成功的结果 JSON',
  'durable.effectExplanation':
    '先核实外部实际结果。仅在确认未执行时请求重试。该请求不会覆盖 Run 的终止意图；已终止的 Run 只结算 Effect，不会重新执行。处置受当前复核修订号约束。',
  'durable.controlExplanation':
    '控制请求按持久化状态收敛。暂停或取消不会撤销已经发生的外部副作用。',
  'durable.outboxExplanation': '此处仅展示投递状态。Wait 凭证只交给后端集成，不在浏览器中展示。',
  'durable.attempts': '投递次数',
  'durable.timeline': '运行事件',
  'durable.event': '事件',
  'durable.timelineExplanation':
    '这是固定快照中的持久化事件，不是完整节点追踪。刷新可读取较新的快照。',
  'durable.actualDefinition': '查看已存储的根流程定义和接收来源',
  'durable.rootDefinitionExplanation':
    '这里展示根流程。子流程可能使用相同的元素名称；请通过执行分支与发生序号，或 Effect ID，识别具体工作项。',
  'durable.occurrence': '工作项 · 执行分支 / 发生序号',
  'durable.reviewRevision': '复核修订号',
  'durable.controlRevision': '控制修订号',
  'durable.operationViewChanged': '确认期间运行状态已变化，请查看当前状态后重新发起操作。',

  // 流程管理

  'process.management': '流程管理',

  'process.managementDesc': '创建、编辑和发布流程定义。',

  'process.publish': '发布',

  'process.code': '流程编码',

  'process.name': '流程名称',

  'process.type': '流程类型',

  'process.updatedAt': '更新时间',

  'process.allTypes': '全部类型',

  'process.create': '创建流程',

  'process.import': '导入流程',

  'process.deleteSuccess': '可编辑草稿已删除',

  'process.duplicateSuccess': '流程已复制',

  'process.createdBy': '创建人',

  'process.deleteError': '删除流程失败，请重试。',

  'process.duplicateError': '复制流程失败，请重试。',

  'process.createError': '创建流程失败，请重试。',

  'process.newProcessDefaultName': '未命名流程',

  'process.duplicateSuffix': '（副本）',

  'process.publishSuccess': '流程已发布',

  'process.publishError': '发布失败，请查看诊断信息。',

  'process.preflightNextSteps':
    '先在设计器查看节点、连线和属性校验。若仍无法定位，请让宿主维护者使用失败发布的同一份流程定义、相同引擎配置和依赖，在宿主本地复验以获取详细诊断。',

  'process.importSuccess': '流程已导入',

  'process.importError': '导入失败，请检查 XML 后重试。',

  // 监控

  'monitoring.partialLoadError': '部分监控数据刷新失败',

  'monitoring.partialLoadErrorDescription':
    '不可用的数据源：{{sources}}。其他面板会继续刷新，受影响的面板显示最近可用数据。',

  'monitoring.staleData': '无法刷新，当前显示最近可用数据',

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
    '路由收敛后，不再接受通过该别名发起的新执行。已发布版本和已准入的执行不会被删除。',
  'deployment.retireSuccess': '别名下线已提交',
  'deployment.retireError': '未能确认别名下线结果，请检查当前路由和发布历史。',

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

  'deployment.rollbackSuccess': '已回滚',

  'deployment.rollbackConfirm': '确认回滚',

  'deployment.rollbackWarning': '是否恢复到本次部署的基线版本？',

  'deployment.routeChanged': '当前路由已变更，部署数据已刷新。',

  'deployment.routeSuperseded': '更新的部署已变更当前路由，不能再修改本次部署。',

  'deployment.abortMissingBaseline': '无法中止灰度：基线版本不可用。',

  'deployment.rollbackMissingBaseline': '无法回滚：基线版本不可用。',

  'deployment.routeControl': '路由控制',

  'deployment.rollbackHint': '回滚会新增一条部署记录，并恢复基线版本。',

  'deployment.partialRefresh': '操作已完成，但路由或事件数据刷新失败。',

  'deployment.abort': '中止灰度',

  'deployment.abortSuccess': '灰度已中止',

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
    '查看流量指标，调整灰度权重，将候选版本全量发布，或恢复稳定版本。',

  'deployment.updateCanary': '调整权重',

  'deployment.canaryUpdated': '灰度权重已更新',

  'deployment.canaryUpdateError': '更新灰度权重失败。',

  'deployment.evaluateHealth': '健康评估',

  'deployment.healthEvaluationError': '灰度健康评估失败。',

  'deployment.health.healthy': '灰度版本健康',

  'deployment.health.unhealthy': '灰度版本不健康',

  'deployment.health.insufficient_data': '灰度样本不足',

  'deployment.health.candidateSamples': '候选版本样本数',

  'deployment.health.baselineSamples': '基线版本样本数',

  'deployment.health.candidateErrorRate': '候选错误率',

  'deployment.health.candidateP95': '候选版本 P95 延迟',

  'deployment.promoteCanary': '全量发布',

  'deployment.canaryPromoted': '候选版本的全量路由已提交',

  'deployment.canaryPromoteError': '候选版本全量发布失败。',

  'deployment.promoteConfirm': '确认全量发布',

  'deployment.promoteWarning.healthy': '最近一次健康评估已通过，是否将全部流量切换到候选版本？',

  'deployment.promoteWarning.unhealthy': '最近一次健康评估未通过，是否仍将全部流量切换到候选版本？',

  'deployment.promoteWarning.insufficient_data': '当前样本不足，是否仍要全量发布候选版本？',

  'deployment.promoteWarning.notEvaluated': '当前候选版本尚未执行健康评估，是否仍要全量发布？',

  // 部署向导

  'deployment.wizard.title': '部署',

  'deployment.wizard.subtitle': '通过三个步骤，将别名指向已发布的流程版本。',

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

  'deployment.wizard.step2.warningTitle': '变更正在使用的别名前',

  'deployment.wizard.step2.warningDesc': '请确认所选版本已可承接该别名的流量。',

  'deployment.wizard.confirmTitle': '确认部署',

  'deployment.wizard.processType': '流程类型',

  'deployment.wizard.readyTitle': '准备部署',

  'deployment.wizard.readyDesc': '请核对以上信息，然后开始部署。',

  'deployment.wizard.deployFailed': '未能确认部署结果。请检查当前路由，或保持表单不变后重试。',

  'deployment.wizard.routeConflict': '当前路由已变更',
  'deployment.wizard.routeConflictDescription':
    '本次部署未提交。请重新读取当前路由，核对后再次确认部署。',
  'deployment.wizard.reloadRoute': '重新读取当前路由',
  'deployment.wizard.routeReloadFailed': '读取路由失败，已保留原部署请求。请重试读取，再确认部署。',
  'deployment.wizard.refreshedRouteRevision': '当前路由修订号：{{revision}}',
  'deployment.wizard.reviewRefreshedRoute':
    '请核对以下当前路由。尚未提交部署，点击“部署”后才会应用变更。',
  'deployment.wizard.currentStableVersion': '当前稳定版本',
  'deployment.wizard.currentCandidateVersion': '当前候选版本',
  'deployment.wizard.noCandidate': '无候选版本',
  'deployment.wizard.routeAbsent': '该别名当前没有路由，部署将创建路由。',

  'deployment.wizard.deploySuccess': '部署成功',

  'deployment.wizard.deploySuccessDesc':
    '流程「{{process}}」部署到 {{alias}} 的变更已提交，运行时路由可能仍在收敛。',

  'deployment.wizard.viewDeployment': '查看部署',

  'deployment.wizard.continueDeploy': '继续部署',

  'deployment.wizard.deploying': '部署中…',

  // 监控

  'monitoring.title': '监控',

  'monitoring.subtitle': '当前 Workbench 服务的执行指标和运行状态。',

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

  'monitoring.asyncInvocationQueueTitle': '异步调用的持久化重试队列',

  'monitoring.asyncReady': '待执行',

  'monitoring.asyncOldestReady': '最长等待时间',

  'monitoring.asyncDelayed': '延迟中',

  'monitoring.asyncRunning': '执行中',

  'monitoring.asyncExpired': '租约已过期',

  'monitoring.asyncDeadLetters': '死信',

  'monitoring.asyncWorker': '工作节点',

  'monitoring.asyncLease': '租约',

  'monitoring.asyncConcurrency': '并发上限',

  'monitoring.asyncDeadLettersRequeued': '所选调用的重驱请求已处理',

  'monitoring.requeueAsyncInvocationDeadLetters': '重新入队异步调用死信',

  'monitoring.requeueAsyncDeadLettersConfirm': '确认重新入队这 {{count}} 条异步调用死信？',

  'monitoring.requeueAsyncDeadLettersWarning':
    '这些调用可能再次执行业务操作。本次只提交下列调用及其重驱代次，已变化的调用会被跳过。',
  'monitoring.noAsyncDeadLetters': '当前没有可重新入队的异步调用死信。',
  'monitoring.asyncRequeuePrepareFailed': '无法加载待审阅调用，尚未提交重驱请求。',
  'monitoring.asyncRequeueConflicts':
    '已重新入队 {{requeued}} 条，{{conflicts}} 条状态已变化或不可用。请审阅刷新后的状态，再决定是否提交。',
  'monitoring.invocationRequeueTarget': '{{id}} · 重驱代次 {{redrive}}',
  'monitoring.invocationRequeueFailed': '重驱结果未确认，正在刷新状态；请重新审阅后再提交。',

  'monitoring.invocationLedgerEyebrow': '持久化异步执行',

  'monitoring.invocationLedger': '异步调用记录',

  'monitoring.invocationLedgerDescription': '查看每次调用及其执行尝试、重试决策和引擎调用链路。',

  'monitoring.invocationLedgerStale': '调用记录刷新失败，当前显示最近可用数据',

  'monitoring.invocationProcessFilter': '流程编码',

  'monitoring.invocationStatusFilter': '调用状态',

  'monitoring.invocationProcess': '流程',

  'monitoring.invocationId': '调用 ID',

  'monitoring.invocationTraceId': '追踪 ID',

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

  'monitoring.runtimeLocalReadyAliases': '本地就绪的别名',

  'monitoring.runtimePendingAliases': '同步中的别名',

  'monitoring.runtimeFailedAliases': '同步失败的别名',

  'monitoring.runtimeDemanded': '所需版本',

  'monitoring.runtimeBackedOff': '等待重试的版本',

  'monitoring.runtimeAliases': '别名同步状态',

  'monitoring.runtimeAliasState.local_ready': '本地就绪',

  'monitoring.runtimeAliasState.pending': '同步中',

  'monitoring.runtimeAliasState.failed': '失败',

  'monitoring.runtimeAliasRevisions': '目标 r{{desired}}，本地就绪 r{{localReady}}',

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

  'logs.subtitle': '搜索并查看流程执行历史。',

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

  'logs.purgeWarning': '该操作会永久删除截止时间之前的执行日志，且无法撤销。',

  'logs.purgeConfirm': '确认清理',

  'logs.purgeSuccess': '已清理 {{count}} 条执行日志',

  'logs.purgeFailed': '日志清理失败',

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

  'process.deleteConfirm': '删除此可编辑草稿？已发布版本和部署将保留。',

  // 部署筛选与校验

  'deployment.management': '部署管理',

  'deployment.managementDesc': '管理已发布版本及其路由别名。',

  'deployment.canaryRange': '灰度权重必须介于 1–9,999 个基点。',
  'deployment.canaryInteger': '灰度权重必须为整数基点值。',

  'deployment.canaryRequired': '请输入灰度流量权重。',

  'deployment.health.reason.withinThresholds': '灰度指标在配置阈值范围内。',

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

  'operate.hourly': '执行 {{total}} · 失败 {{failed}}',
  'operate.noSamples': '暂无执行数据',
  'operate.canaryShare': '灰度 {{share}}%',
  'operate.title': '运维',

  'operate.subtitle': '管理流程版本与发布，监控执行状态，并查看运行日志。',

  'operate.deploy': '部署流程',

  'operate.monitor': '监控',

  'operate.explore': '快捷入口',

  'monitoring.runtimeTopology': '运行时拓扑',

  'monitoring.runtimeTopology.embedded': '内嵌',

  'monitoring.runtimeTopology.distributed': '分布式',

  'operate.processMgmt': '流程管理',

  'operate.processMgmtDesc': '查看并管理流程定义。',

  'operate.deployMgmt': '部署管理',

  'operate.deployMgmtDesc': '管理已发布版本和别名路由。',

  'operate.realtimeMonitor': '监控',

  'operate.realtimeMonitorDesc': '执行状态和性能指标。',

  'operate.logQuery': '日志',

  'operate.logQueryDesc': '搜索并查看流程执行日志。',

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
