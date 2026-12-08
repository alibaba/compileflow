const zhAuthoring = {
  'designer.props.wait.resolvedAtVariable': '裁决时间写入变量',
  'designer.props.wait.resolvedAtVariableHelp':
    '可选的 Instant 变量，记录原裁决所用的数据库时间样本。它不是事务提交完成时间、业务决定时间，也不是恢复时观察到的时间。',
  'designer.props.wait.resolvedAtVariableInvalid':
    '请选择已声明且类型严格为 java.time.Instant 的流程变量。',
  'designer.props.wait.resolvedAtVariableEmpty': '请先声明 Instant 流程变量。',
  'designer.props.wait.outputs': '回调字段映射',
  'designer.props.wait.outputsHelp':
    '回调须恰好提供已列出的顶层字段。目标变量类型允许时可传 null。没有映射时，请发送空对象 {} 确认完成。',
  'designer.props.wait.timeoutOutputsHint':
    '超时不会写入回调字段，目标变量保留原值。如果后续步骤需要本轮回复，请绑定等待结果变量并在 COMPLETED 分支读取；有意使用旧值作为兜底时可不绑定。',
  'designer.props.wait.outputSource': '回调字段',
  'designer.props.wait.outputTarget': '流程变量',
  'designer.props.wait.addOutput': '添加回调字段',
  'designer.props.wait.removeOutput': '删除回调字段',
  'designer.validation.property.wait.resolvedAt.invalid': '等待裁决时间必须写入 Instant 变量',
  'designer.validation.property.wait.outputs.invalid':
    '等待映射的源字段和目标变量均不得重复，目标变量必须已声明，且不得与投影目标冲突',
  'designer.props.wait.timeoutExpression': '相对超时表达式',
  'designer.props.wait.outcomeVariable': '等待完成或超时结果写入变量',
  'designer.props.wait.outcomeVariableHelp':
    '可选的已声明 WaitOutcome 变量。每次等待恢复时写入结果：已接纳外部完成为 COMPLETED，等待期限耗尽为 TIMED_OUT。沿用普通变量的输入、默认值和 Action 输出规则；COMPLETED 不表示业务已批准。',
  'designer.props.wait.outcomeVariableInvalid': '请选择已声明且类型严格为 WaitOutcome 的流程变量。',
  'designer.props.wait.outcomeVariableEmpty': '请先在流程变量中声明 WaitOutcome 变量。',
  'designer.props.common.executionUnspecified': '未指定（普通引擎）',
  'designer.props.col.value': '字面量值',
  'designer.props.ph.value': '输入字面量值',
  'designer.props.node.timerTask.wakeAt': '唤醒时刻',
  'designer.props.node.timerTask.wakeAtHelp': 'ISO-8601 Instant，例如 2026-12-01T09:00:00Z',
  'designer.validation.property.timerTask.wakeAt': '唤醒时刻须为带时区的 ISO-8601 Instant。',

  'designer.props.wait.deadline': '等待截止方式',
  'designer.props.wait.none': '无截止时间',
  'designer.props.wait.timeout': '相对超时',
  'designer.props.wait.deadlineAt': '绝对截止时刻（Instant）',
  'designer.props.wait.deadlineAtExpression': '绝对截止时刻表达式',
  'designer.props.wait.deadlineHelp':
    '只能选择一种期限。相对超时表达式返回 Duration，绝对截止时间表达式返回 Instant；两者均须精确到整毫秒。',

  'designer.conflict.title': '已保留当前编辑，保存已暂停',
  'designer.conflict.changed':
    '流程已在其他位置更改。可以继续编辑、导出当前内容或另存本地副本；确认不再需要当前编辑时，再加载最新版本。',
  'designer.conflict.deleted':
    '流程已在其他位置删除，当前编辑仍保留在这里。请导出或另存本地副本以恢复内容。',
  'designer.conflict.export': '导出当前编辑',
  'designer.conflict.copy': '另存本地副本',
  'designer.conflict.copySuffix': '（恢复副本）',
  'designer.conflict.copied': '已将“{{name}}”保存到本地工作区，当前编辑仍然保留。',
  'designer.conflict.reload': '加载最新版本',
  'designer.conflict.reloadConfirm':
    '这将替换当前所有编辑，包括尚未应用的 XML。需要保留时请先导出或另存副本。',
  'designer.conflict.reloadFailed': '无法加载最新版本，当前编辑已保留。',

  'code.copy': '复制',

  'code.download': '下载',

  'code.copySuccess': '已复制到剪贴板',

  'code.copyFailed': '复制失败',

  'code.downloadSuccess': '已开始下载',

  // 导航

  'exec.title': '服务器执行',

  'exec.desc':
    '将在服务器上执行当前草稿。动作可能访问外部系统并产生不可撤销的变更，请在隔离环境中使用安全参数。',

  'exec.params': '输入参数（JSON）',

  'exec.paramsPlaceholder': '{"参数1": "值1", "参数2": 123}',

  'exec.execute': '执行流程',

  'exec.executing': '执行中…',

  'exec.success': '执行成功',
  'exec.reachedTrigger': '本次调用已到达触发入口',

  'exec.failed': '执行失败',

  'exec.result': '执行结果',

  'exec.error': '执行失败：{{error}}',

  'exec.paramError': '请输入有效的 JSON 对象作为参数。',

  'exec.noCode': '没有可执行的流程',

  // 主题

  'workspace.title': '构建',

  'workspace.subtitle': '从空白画布创建流程，或使用模板快速开始。',

  'workspace.newBpmn': '新建 BPMN',

  'workspace.newTbbpm': '新建 TBBPM',

  'workspace.browseExamples': '浏览示例',

  'workspace.newBpmnAction': '新建 BPMN 流程',

  'workspace.newBpmnDesc': '在空白画布上创建 BPMN 流程。',

  'workspace.newTbbpmAction': '新建 TBBPM 流程',

  'workspace.newTbbpmDesc': '创建支持编译执行的 TBBPM 流程。',

  'workspace.browseExamplesAction': '浏览示例',

  'workspace.browseExamplesDesc': '查看常用流程模式和配置。',

  'workspace.apiIntegration': 'API 集成',

  'workspace.apiIntegrationDesc': '将 CompileFlow 集成到应用中。',

  'workspace.exportAll': '全部导出',

  'workspace.importData': '导入',

  'workspace.myProcesses': '我的流程',

  'workspace.availableTemplates': '可用模板',

  'workspace.thisMonth': '本月',

  'workspace.recentProjects': '最近项目',

  'workspace.noRecentProjects': '暂无最近项目',

  'workspace.open': '打开',

  'workspace.quickStart': '快速开始',

  'workspace.myWork': '我的工作',

  'workspace.quickTemplates': '快速模板',

  'workspace.use': '使用',

  'workspace.importFileLabel': '选择 Workbench JSON 文件',

  'workspace.template.tpl-1.name': 'BPMN 入门模板',

  'workspace.template.tpl-1.description': '从开始到结束的最小可执行流程',

  'workspace.template.tpl-2.name': 'TBBPM 问候示例',

  'workspace.template.tpl-2.description': '包含输入和输出映射的 QLExpress 脚本',

  'workspace.template.tpl-3.name': '空白 BPMN',

  'workspace.template.tpl-3.description': '用于可视化建模的空白 BPMN 流程',

  'workspace.template.tpl-4.name': 'TBBPM 入门模板',

  'workspace.template.tpl-4.description': '最小可执行 TBBPM 流程',

  // 运维首页

  'designer.view.visual': '可视化',

  'designer.view.tabsLabel': '视图模式',

  'designer.view.code': '代码',

  'designer.view.preview': '分栏',

  'designer.view.previewEmpty': '暂无内容',

  'designer.header.backToWorkspace': '返回构建',

  'designer.header.workspace': '构建',

  'designer.header.editName': '重命名流程',

  'designer.header.unsavedChanges': '有未保存的更改',

  'designer.header.saving': '保存中…',

  'designer.header.saveDirty': '保存 *',

  'designer.header.saved': '已保存',

  'designer.status.draft': '草稿',

  'designer.status.local': '本地',

  'designer.xmlEditor.dirtyHint': '点击「应用到画布」，用 XML 修改更新画布。',
  'designer.xmlEditor.conflictTitle': 'XML 与画布均已修改',
  'designer.xmlEditor.conflictHint':
    '开始编辑 XML 后，画布又发生了修改。两边的内容均已保留，请选择保留画布或明确用 XML 覆盖画布。「导出 XML」可备份当前输入。',
  'designer.xmlEditor.keepCanvas': '保留画布并放弃 XML 修改',
  'designer.xmlEditor.overwrite': '用 XML 覆盖画布',

  'designer.xmlEditor.parseError': 'XML 解析错误',

  'designer.xmlEditor.applyFailed': '应用 XML 失败',

  'designer.xmlEditor.applySuccess': 'XML 已应用到画布',

  'designer.xmlEditor.reset': '放弃修改',

  'designer.xmlEditor.apply': '应用到画布',

  'designer.xmlEditor.discardTitle': '放弃 XML 修改？',

  'designer.xmlEditor.discardMessage': 'XML 编辑器中的修改尚未应用到画布。',

  'designer.xmlEditor.discardConfirm': '放弃',

  'designer.xmlEditor.editorRegion': 'XML 代码编辑器',

  'designer.debug.simulationBanner':
    '浏览器模拟仅支持部分 Java 条件，动作结果为模拟数据。服务器执行能力由所连接 Server 的显式配置决定。',

  'designer.debug.modeSimulation': '浏览器模拟',

  'designer.debug.modeEngine': '服务器执行',

  'designer.debug.engineBanner':
    '在当前 ProcessEngine Server 上执行受信任的草稿 XML。Durable Run 使用独立的执行入口和隔离预览环境。',

  'designer.debug.engineMockBanner':
    '当前连接开发模拟服务。预览返回模拟结果，不会执行草稿中的脚本、类方法动作或 Bean。',

  'designer.debug.engineUnavailable': '所连接服务器的配置已禁用草稿预览。',

  'designer.debug.engineTitle': '服务器执行',

  'designer.debug.enginePreviewEnabled': '预览已启用',

  'designer.debug.enginePreviewDisabled': '预览已禁用',

  'designer.debug.engineRefreshCapabilities': '刷新执行能力',

  'designer.debug.engineRun': '在服务器运行草稿',

  'designer.debug.engineExecutionWarningTitle': '服务器执行',

  'designer.debug.engineExecutionWarning':
    '此操作会在 Workbench Server 上执行当前草稿。脚本、类方法动作和 Bean 可以访问服务器资源和外部系统。',

  'designer.debug.engineReset': '清空日志',

  'designer.debug.engineProcessCode': '流程代码',

  'designer.debug.engineParams': '输入参数（JSON）',

  'designer.debug.engineMissingCode': '请输入流程编码后再执行',

  'designer.debug.engineInvalidParams': '请输入有效的 JSON 对象作为参数',

  'designer.debug.engineStart': '正在服务器上执行 {{code}}',

  'designer.debug.engineSuccess': '服务器执行完成',

  'designer.debug.engineFailed': '服务器执行失败',

  'designer.save.workspaceSuccess': '已保存',

  'designer.save.operateSuccess': '已保存到流程管理',

  'designer.save.incomplete': '更改尚未保存：请先完善以下流程配置。',

  'designer.save.failed': '保存失败',

  'designer.delete.operateSuccess': '流程已删除',

  'designer.autoSave.failed': '自动保存失败',

  'designer.autoSave.pending': '未保存 · 即将自动保存',

  'designer.toolbar.label': '画布工具栏',
  'designer.toolbar.moreActions': '更多画布操作',

  'designer.toolbar.alignGroup': '对齐工具',

  'designer.toolbar.distributeGroup': '分布工具',

  'designer.toolbar.batchGroup': '批量操作',

  'designer.toolbar.viewGroup': '视图控制',

  'designer.toolbar.alignLeft': '左对齐',

  'designer.toolbar.alignCenterV': '垂直居中对齐',

  'designer.toolbar.alignRight': '右对齐',

  'designer.toolbar.alignTop': '顶部对齐',

  'designer.toolbar.alignCenterH': '水平居中对齐',

  'designer.toolbar.alignBottom': '底部对齐',

  'designer.toolbar.distributeH': '水平分布',

  'designer.toolbar.distributeV': '垂直分布',

  'designer.toolbar.copySelected': '创建选中节点的副本（Ctrl+D）',

  'designer.toolbar.createConnection': '连接节点（无需拖拽）',

  'designer.toolbar.deleteSelected': '删除选中节点（Delete）',

  'designer.toolbar.selectAll': '全选（Ctrl+A）',

  'designer.toolbar.zoomIn': '放大（Ctrl+滚轮）',

  'designer.toolbar.zoomOut': '缩小（Ctrl+滚轮）',

  'designer.toolbar.zoomFit': '适应画布',

  'designer.toolbar.zoomReset': '重置视图',

  'designer.layout.tabProperties': '属性',

  'designer.layout.rightPanelTabs': '右侧面板分区',

  'designer.layout.tabValidation': '验证',

  'designer.layout.tabDebug': '调试',

  'designer.layout.expandPalette': '展开节点面板',

  'designer.layout.collapsePalette': '收起节点面板',

  'designer.layout.expandProperties': '展开属性面板',

  'designer.layout.collapseProperties': '收起属性面板',

  'designer.layout.emptyTitle': '选择节点或边',

  'designer.layout.emptySub': '在画布上点击元素以查看其属性',

  'designer.layout.emptyHint': '使用工具栏中的「验证」和「调试」检查流程',

  'designer.statusBar.zoomOut': '缩小',

  'designer.statusBar.zoomReset': '重置缩放',

  'designer.statusBar.zoomIn': '放大',

  'designer.statusBar.nodeCount': '节点数',

  'designer.statusBar.edgeCount': '边数',

  'designer.statusBar.nodes': '{{count}} 节点',

  'designer.statusBar.edges': '{{count}} 连线',

  'designer.statusBar.saving': '保存中…',

  'designer.statusBar.unsaved': '未保存',

  'designer.statusBar.saved': '已保存',

  'designer.contextMenu.editProps': '编辑属性',

  'designer.contextMenu.copy': '复制',

  'designer.contextMenu.delete': '删除',

  'designer.contextMenu.breakpoint': '设置断点',

  'designer.contextMenu.editCondition': '编辑条件',

  'designer.contextMenu.deleteEdge': '删除连接',

  'designer.contextMenu.paste': '粘贴',

  'designer.contextMenu.selectAll': '全选',

  'designer.palette.searchPlaceholder': '搜索节点…',

  'designer.palette.addNode': '点击或拖拽添加节点：{{label}}',

  'designer.palette.empty': '未找到匹配的节点',

  'designer.palette.emptyHint': '试试其他关键词，如「开始」或「网关」',

  'designer.palette.tbbpmTitle': '节点工具箱',

  'designer.palette.bpmnTitle': 'BPMN 节点',

  'designer.header.undo': '撤销（Ctrl+Z）',

  'designer.header.redo': '重做（Ctrl+Shift+Z）',

  'designer.header.copy': '复制（Ctrl+C）',

  'designer.header.paste': '粘贴（Ctrl+V）',

  'designer.header.toggleGrid': '切换网格（Ctrl+G）',

  'designer.header.searchNodes': '搜索节点（Ctrl+F）',

  'designer.header.validate': '验证流程',

  'designer.header.debug': '调试流程',

  'designer.header.variables': '变量管理',

  'designer.header.shortcuts': '快捷键（Ctrl+/）',

  'designer.header.help': '帮助文档',

  'designer.header.menu.exportGroup': '导入和导出',

  'designer.header.menu.moreActions': '更多操作',

  'designer.header.menu.editingGroup': '编辑',

  'designer.header.menu.toolsGroup': '工具',

  'designer.header.menu.exportXml': '导出 XML',

  'designer.header.menu.exportImage': '导出图片',

  'designer.header.menu.importXml': '导入 XML',

  'designer.header.menu.xmlEditor': 'XML 源码编辑器',

  'designer.header.menu.flowGroup': '流程操作',

  'designer.header.menu.duplicate': '创建副本',

  'designer.header.menu.deleteProcess': '删除流程',

  'designer.header.deleteConfirmTitle': '删除流程？',

  'designer.header.deleteConfirmContent': '删除流程「{{name}}」？此操作无法撤销。',

  'designer.layout.breakpointSet': '已在节点 {{nodeId}} 设置断点',

  'designer.debug.sim.runComplete': '执行完成',

  'designer.debug.sim.runFailed': '执行失败：{{message}}',

  'designer.debug.sim.resetDone': '已重置',

  'designer.debug.sim.addBreakpointTitle': '添加断点',

  'designer.debug.sim.selectBreakpointNode': '选择要添加断点的节点',

  'designer.debug.sim.breakpointCondition': '断点条件',

  'designer.debug.sim.breakpointConditionPh': '可选 Java 条件，例如 hit == true（留空则始终命中）',

  'designer.debug.sim.breakpointUnconditional': '始终',

  'designer.debug.sim.selectNodeWarning': '请先选择节点',

  'designer.debug.sim.breakpointAdded': '已在节点 "{{name}}" 添加断点',

  'designer.debug.sim.breakpointRemoved': '断点已删除',

  'designer.debug.sim.panelTitle': '流程调试器',

  'designer.debug.sim.start': '开始',

  'designer.debug.sim.step': '单步',

  'designer.debug.sim.continue': '继续',

  'designer.debug.sim.reset': '重置',

  'designer.debug.sim.startTooltip': '开始执行',

  'designer.debug.sim.stepTooltip': '单步执行',

  'designer.debug.sim.continueTooltip': '继续执行',

  'designer.debug.sim.resetTooltip': '重置',

  'designer.debug.sim.initialVars': '初始变量（JSON格式）',

  'designer.debug.sim.currentNode': '当前节点',

  'designer.debug.sim.breakpoints': '断点',

  'designer.debug.sim.variables': '变量',

  'designer.debug.sim.eventLog': '执行日志',

  'designer.debug.sim.noVariables': '暂无变量',

  'designer.debug.sim.add': '添加',

  'designer.debug.state.ready': '准备就绪',

  'designer.debug.state.running': '运行中',

  'designer.debug.state.paused': '已暂停',

  'designer.debug.state.completed': '已完成',

  'designer.debug.state.error': '错误',

  'designer.debug.event.nodeEnter': '进入节点',

  'designer.debug.event.nodeExit': '退出节点',

  'designer.debug.event.edgeTraverse': '遍历连线',

  'designer.debug.event.variableChange': '变量变化',

  'designer.debug.event.breakpointHit': '断点命中',

  'designer.debug.event.error': '错误',

  'designer.debug.col.nodeId': '节点 ID',

  'designer.debug.col.condition': '条件',

  'designer.debug.col.status': '状态',

  'designer.debug.col.hitCount': '命中次数',

  'designer.debug.col.actions': '操作',

  'designer.debug.col.time': '时间',

  'designer.debug.col.type': '类型',

  'designer.debug.col.details': '详情',

  'designer.debug.enabled': '启用',

  'designer.debug.disabled': '禁用',

  'designer.debug.detail.node': '节点：{{id}}',

  'designer.debug.detail.edge': '连线：{{id}}',

  'designer.debug.detail.error': '错误：{{message}}',

  'designer.props.exampleTitle': '配置示例',

  'designer.props.nodeId': '节点 ID',

  'designer.props.nodeName': '节点名称',

  'designer.props.nodeNameRequired': '请输入节点名称',

  'designer.props.nodeNamePlaceholder': '请输入节点名称',

  'designer.props.nodeType': '节点类型',

  'designer.props.documentation': '节点说明',

  'designer.props.documentationPlaceholder': '输入节点说明（可选）',

  'designer.palette.tbbpm.cat.flow': '流程控制',

  'designer.palette.tbbpm.cat.task': '任务节点',

  'designer.palette.tbbpm.cat.gateway': '网关节点',

  'designer.palette.tbbpm.cat.subprocess': '子流程',

  'designer.palette.tbbpm.cat.loop': '循环',

  'designer.palette.tbbpm.cat.control': '循环控制',

  'designer.palette.tbbpm.cat.annotation': '注释',

  'designer.palette.tbbpm.node.start': '开始',

  'designer.palette.tbbpm.node.startDesc': '流程起点',

  'designer.palette.tbbpm.node.end': '结束',

  'designer.palette.tbbpm.node.endDesc': '流程终点',

  'designer.palette.tbbpm.node.autoTask': '自动任务',

  'designer.palette.tbbpm.node.autoTaskDesc': 'Java 方法或 Bean',

  'designer.palette.tbbpm.node.waitTask': '等待任务',

  'designer.palette.tbbpm.node.waitTaskDesc': '等待外部信号',

  'designer.palette.tbbpm.node.timerTask': '定时任务',

  'designer.palette.tbbpm.node.timerTaskDesc': 'Durable 等待固定时长或指定时刻',

  'designer.palette.tbbpm.node.scriptTask': '脚本任务',

  'designer.palette.tbbpm.node.scriptTaskDesc': '内联代码 · Java、QLExpress',

  'designer.palette.tbbpm.node.exclusive': '排他网关',

  'designer.palette.tbbpm.node.exclusiveDesc': '条件分支',

  'designer.palette.tbbpm.node.parallel': '并行网关',

  'designer.palette.tbbpm.node.parallelDesc': '并行执行',

  'designer.palette.tbbpm.node.inclusive': '包容网关',

  'designer.palette.tbbpm.node.inclusiveDesc': '多条件分支',

  'designer.palette.tbbpm.node.subBpm': '内嵌 BPM',

  'designer.palette.tbbpm.node.subBpmDesc': '将节点组织为内嵌 BPM',

  'designer.palette.tbbpm.node.bpmCall': 'BPM 调用',

  'designer.palette.tbbpm.node.bpmCallDesc': '调用其他流程',

  'designer.palette.tbbpm.node.while': '条件循环',

  'designer.palette.tbbpm.node.whileDesc': '条件成立时重复执行循环体',

  'designer.palette.tbbpm.node.foreach': '集合遍历',

  'designer.palette.tbbpm.node.foreachDesc': '依次处理集合中的每个元素，或使用 Durable 并行执行',

  'designer.palette.tbbpm.node.continue': '继续循环',

  'designer.palette.tbbpm.node.continueDesc': '跳过当前迭代',

  'designer.palette.tbbpm.node.break': '中断循环',

  'designer.palette.tbbpm.node.breakDesc': '退出循环',

  'designer.palette.tbbpm.node.note': '注释',

  'designer.palette.tbbpm.node.noteDesc': '流程注释说明',

  'designer.palette.bpmn.cat.events': '事件',

  'designer.palette.bpmn.cat.tasks': '任务',

  'designer.palette.bpmn.cat.gateways': '网关',

  'designer.palette.bpmn.cat.composition': '组合',

  'designer.palette.bpmn.node.startEvent': '流程开始',

  'designer.palette.bpmn.node.startEventDesc': '流程起点',

  'designer.palette.bpmn.node.endEvent': '流程结束',

  'designer.palette.bpmn.node.endEventDesc': '流程终点',

  'designer.palette.bpmn.node.serviceTask': '服务任务',

  'designer.palette.bpmn.node.serviceTaskDesc': '自动化服务',

  'designer.palette.bpmn.node.scriptTask': '脚本任务',

  'designer.palette.bpmn.node.scriptTaskDesc': '脚本执行',

  'designer.palette.bpmn.node.receiveTask': '接收任务',

  'designer.palette.bpmn.node.receiveTaskDesc': '接收消息',

  'designer.palette.bpmn.node.exclusiveGateway': '排他网关',

  'designer.palette.bpmn.node.exclusiveGatewayDesc': '单一路径选择',

  'designer.palette.bpmn.node.parallelGateway': '并行网关',

  'designer.palette.bpmn.node.parallelGatewayDesc': '并行执行',

  'designer.palette.bpmn.node.inclusiveGateway': '包容网关',

  'designer.palette.bpmn.node.inclusiveGatewayDesc': '多条件分支',

  'designer.palette.bpmn.node.callActivity': '调用活动',

  'designer.palette.bpmn.node.callActivityDesc': '调用另一个流程',

  'designer.palette.bpmn.node.subProcess': '嵌入式子流程',

  'designer.palette.bpmn.node.subProcessDesc': '将活动组织为内嵌子流程',

  'designer.props.common.add': '添加',

  'designer.props.common.close': '关闭',

  'designer.props.common.done': '完成',

  'designer.props.common.optional': '可选',

  'designer.props.common.actionType': '动作类型',

  'designer.props.common.actionTypeClass': 'Java 类方法',

  'designer.props.common.actionTypeBean': 'Bean',

  'designer.props.common.actionTypeScript': '内联脚本',

  'designer.props.common.execution': '执行语义',

  'designer.props.common.executionHelp':
    '普通引擎（直接或托管执行）可省略此配置。Durable 必须明确选择：确定性重放，或持久化操作请求及结果。外部接口支持幂等重试并不等于可重放。',

  'designer.props.common.executionReplayable': '确定性重放（replayable）',

  'designer.props.common.executionEffect': '持久化操作结果（effect）',

  'designer.props.common.effectPolicyEnabled': '配置操作恢复策略',

  'designer.props.common.effectPolicyMode': '恢复策略来源',

  'designer.props.common.effectPolicyStatic': '静态配置',

  'designer.props.common.effectPolicyDynamic': '流程变量',

  'designer.props.common.effectRecovery': '恢复策略',

  'designer.props.common.effectRecoveryManual': '人工处理',

  'designer.props.common.effectRecoveryRetry': '重试',

  'designer.props.common.effectRecoveryReconcile': '对账',

  'designer.props.common.recoveryPlanVariable': '恢复计划变量',

  'designer.props.common.recoveryDelay': '恢复延迟',

  'designer.props.common.maxRecoveryDuration': '最长恢复时长',

  'designer.props.common.maxReconcileAttempts': '最大对账尝试次数',

  'designer.props.common.reconcileActionEnabled': '配置对账动作',
  'designer.props.common.reconcileJavaScriptHelp':
    '内置 java 脚本语言执行器只支持 Java 平台类型。对账动作可使用返回 EffectReconcileOutcome 的 Java 类、Bean 或支持该类型的自定义执行器。',
  'designer.validation.property.effectPolicy.effectIdType':
    'Effect ID 以字符串传入，类型 {{type}} 无法接收该值。',

  'designer.props.common.className': 'Java 类名',

  'designer.props.common.classNameHelp': '包含包名的完整 Java 类名',

  'designer.props.common.methodName': '方法名',

  'designer.props.common.methodNameOptional': '方法名（可选）',

  'designer.props.common.methodNameOptionalHelp':
    '默认调用 execute。输入的 target 填写声明类型上的方法形参名。',

  'designer.props.common.beanName': 'Bean 名称',

  'designer.props.common.beanNameHelp': '宿主应用提供的稳定 Bean 名称',

  'designer.props.common.scriptLanguage': '语言',

  'designer.props.common.scriptSource': '源码',

  'designer.props.common.timeout': '超时',

  'designer.props.common.timeoutHelp': 'ISO 8601 时长，例如 PT30S（30 秒）',

  'designer.props.common.invocationTimeout': '调用总超时',

  'designer.props.common.invocationTimeoutHelp':
    '整次调用的时间预算，包括重试和退避等待。取消动作可能需要额外时间。',

  'designer.props.common.attemptTimeout': '单次尝试超时',

  'designer.props.common.attemptTimeoutHelp':
    '单次尝试的时间预算。超时会请求取消，但动作可能不会立即停止。',

  'designer.props.common.invocationPolicyEnabled': '启用调用策略',

  'designer.props.common.maxAttempts': '最大调用次数',

  'designer.props.common.maxAttemptsHelp': '包含首次尝试，范围 1 到 100',

  'designer.props.common.effectMaxAttempts': '最大调度次数（含首次）',

  'designer.props.common.initialBackoff': '初始退避',

  'designer.props.common.initialBackoffHelp': '非负 ISO 8601 时长，例如 PT5S',

  'designer.props.common.backoffMultiplier': '退避倍数',

  'designer.props.common.backoffMultiplierHelp': '必须是大于等于 1.0 的有限数',

  'designer.props.common.maxBackoff': '最大退避',

  'designer.props.common.maxBackoffHelp':
    '不小于初始退避的 ISO 8601 时长；省略时为初始退避的 100 倍。',

  'designer.props.common.jitter': '重试抖动',

  'designer.props.common.jitterHelp': '全抖动会将重试随机分散在退避时间内，默认开启',

  'designer.props.common.jitterFull': '全抖动（推荐）',

  'designer.props.common.jitterNone': '不使用抖动',

  'designer.props.common.retryOn': '重试条件',
  'designer.props.common.broadRetryWarning':
    '多次尝试且 retryOn=always（默认值）时，调用失败后可能再次执行该业务方法。请确认操作可以安全重试，或选择更严格的重试条件。',

  'designer.props.common.onFailure': '失败处理',
  'designer.props.common.onFailureHelp':
    'continue 适用于弱依赖：最终失败后继续，保留原有输出值；成功返回 null 时仍写入 null。',

  'designer.props.common.action': '动作',

  'designer.props.common.defaultValueEnabled': '配置默认值',

  'designer.props.common.defaultEdgeId': '默认出向流',

  'designer.props.common.defaultEdgeIdHelp': '没有任何条件命中时使用的已有出向流',

  'designer.props.common.gatewayJoinNoConfig': '汇合网关无需配置路由条件。',

  'designer.props.common.exprBuilderTooltip': '可视化编辑表达式',

  'designer.props.section.basic': '基础配置',

  'designer.props.section.actionType': '动作类型',

  'designer.props.section.execControl': '执行控制',

  'designer.props.section.outgoingConditions': '出边条件',

  'designer.props.section.invocationPolicy': '执行策略',

  'designer.props.section.actionConfig': '动作配置',

  'designer.props.section.invocationPolicyTitle': '调用策略',

  'designer.props.section.effectPolicyTitle': 'Effect 恢复',

  'designer.props.section.reconcileActionTitle': '对账动作',

  'designer.props.common.methodParameter': '方法形参名',
  'designer.props.common.moveInputUp': '提前对此输入求值',
  'designer.props.common.moveInputDown': '延后对此输入求值',
  'designer.props.section.varParams': '变量参数',

  'designer.props.section.varTransfer': '变量映射',

  'designer.props.col.seq': '序号',

  'designer.props.col.targetNode': '目标节点',

  'designer.props.col.conditionExpr': '条件表达式',

  'designer.props.col.varName': '变量名',

  'designer.props.col.localVarName': '局部变量名',

  'designer.props.col.javaType': 'Java 类型',

  'designer.props.col.direction': '方向',

  'designer.props.col.mappingReference': '来源/目标',

  'designer.props.col.defaultValue': '默认值',

  'designer.props.col.description': '说明',

  'designer.props.table.emptyParams': '暂无参数，点击「添加」创建',

  'designer.props.table.emptySubVars': '暂无变量映射',

  'designer.props.alert.noOutgoingEdges': '暂无出边',

  'designer.props.alert.noOutgoingEdgesExclusiveDesc': '请从此排他网关连线到其他节点后再配置条件',

  'designer.props.alert.noOutgoingEdgesGatewayDesc': '请从此网关节点连线到其他节点后再配置条件',

  'designer.props.node.note.title': '注释',

  'designer.props.node.note.desc': '用于补充流程说明，不影响执行',

  'designer.props.node.note.content': '注释内容',

  'designer.props.node.note.contentPlaceholder': '输入注释内容…',

  'designer.props.node.parallel.title': '并行网关',

  'designer.props.node.parallel.desc':
    '分叉时激活所有出分支；汇合时等待匹配分叉本次激活的逻辑分支完成',

  'designer.props.node.parallel.noConfig': '无需额外配置',

  'designer.props.node.parallel.noConfigDesc':
    '所有出边都会被激活并行执行。汇聚时等待所有并行分支全部到达后继续。',

  'designer.props.node.break.title': '中断循环（break）',

  'designer.props.node.break.desc': '退出当前循环，可配置执行条件',

  'designer.props.node.continue.title': '继续循环（continue）',

  'designer.props.node.continue.desc': '跳过当前迭代，进入下一次循环，可配置执行条件',

  'designer.props.node.conditionOptional': '执行条件（可选）',

  'designer.props.node.conditionBreakHelp': '仅当表达式为 true 时执行中断；留空则无条件中断',

  'designer.props.node.conditionContinueHelp': '仅当表达式为 true 时执行继续；留空则无条件继续',

  'designer.props.node.exclusive.title': '排他网关',

  'designer.props.node.exclusive.desc': '基于条件选择唯一的输出路径',

  'designer.props.node.inclusive.title': '包容网关',

  'designer.props.node.inclusive.desc': '满足条件的所有出边都会被激活并行执行',

  'designer.props.node.autoTask.title': '自动任务',

  'designer.props.node.autoTask.desc': '调用应用提供的 Java 方法或 Bean',

  'designer.props.node.subBpm.title': '内嵌 BPM',

  'designer.props.node.subBpm.desc': '将当前 BPM 的部分节点组织为内嵌流程',

  'designer.props.node.subBpm.boundaryHint':
    '内嵌 BPM 必须包含且仅包含一个开始节点和一个结束节点。',

  'designer.props.node.subBpm.children': '内部节点',

  'designer.props.node.subBpm.childrenHelp': '选择包含在该内嵌 BPM 中的节点。',

  'designer.props.node.bpmCall.title': 'BPM 调用',

  'designer.props.node.bpmCall.desc': '调用另一个 BPM 定义',

  'designer.props.node.bpmCall.code': 'BPM 代码',

  'designer.props.node.bpmCall.codeHelp': '被调用 BPM 的唯一标识',

  'designer.props.node.waitTask.title': '等待任务',

  'designer.props.node.waitTask.desc':
    '普通引擎到达此节点后返回，后续 trigger 发起新调用。Durable 保存本次等待，在完成或超时后恢复。',

  'designer.props.node.waitTask.eventEnabled': '限定事件名称',

  'designer.props.node.waitTask.eventName': '事件名称',

  'designer.props.node.waitTask.eventHelp':
    '可选的精确事件名称。启用后必须填写非空白名称，不表示自动订阅消息。',

  'designer.props.node.timerTask.title': '定时任务',

  'designer.props.node.timerTask.desc':
    'Durable 在到期时恢复本次等待。定时器没有回调令牌，也没有 trigger 入口。',

  'designer.props.node.timerTask.scheduleType': '定时方式',

  'designer.props.node.timerTask.duration': '固定时长',

  'designer.props.node.timerTask.durationHelp': 'ISO-8601 Duration，例如 PT30S',

  'designer.props.node.timerTask.durationExpression': '时长表达式',

  'designer.props.node.timerTask.durationExpressionHelp': '返回 Duration 的 Java 表达式',

  'designer.props.node.timerTask.wakeAtExpression': '唤醒时刻表达式',

  'designer.props.node.timerTask.wakeAtExpressionHelp': '返回唤醒时刻的 Java 表达式',

  'designer.props.node.scriptTbbpm.title': '脚本任务',

  'designer.props.node.scriptTbbpm.desc': '执行内联 QLExpress 或受信任的进程内 Java 17 代码',

  'designer.props.node.loop.whileTitle': 'While 循环',

  'designer.props.node.loop.whileDesc': 'Java 条件为 true 时重复执行循环体',

  'designer.props.node.loop.forEachTitle': 'Foreach 循环',

  'designer.props.node.loop.forEachDesc': '顺序处理集合，或使用 Durable 有序并行执行',

  'designer.props.node.loop.execution': '执行方式',

  'designer.props.node.loop.executionHelp':
    '顺序模式接受 Iterable 或数组；并行模式仅支持 Durable 执行，且输入必须兼容 List',

  'designer.props.node.loop.sequentialExecution': '顺序执行',

  'designer.props.node.loop.parallelExecution': '并行执行',

  'designer.props.node.loop.whileExpr': '循环条件表达式',

  'designer.props.node.loop.whileExprHelp': '表达式为 true 时继续，为 false 时退出',

  'designer.props.node.loop.maxIterations': '最大迭代次数',

  'designer.props.node.loop.collection': '集合变量名',

  'designer.props.node.loop.collectionHelp': '包含输入集合的已声明流程变量或外层循环变量',

  'designer.props.node.loop.item': '元素变量名',

  'designer.props.node.loop.itemHelp': '当前遍历元素的变量名（在循环体内使用）',

  'designer.props.node.loop.itemType': '元素类型',

  'designer.props.node.loop.itemTypeHelp': '与集合元素类型一致的 Java 类名',

  'designer.props.node.loop.index': '索引变量名',

  'designer.props.node.loop.indexHelp': '当前元素的索引变量名（可选，从 0 开始）',

  'designer.props.node.loop.outputTarget': '输出目标',

  'designer.props.node.loop.outputSource': '输出来源',

  'designer.props.node.loop.outputTargetHelp':
    '用于按输入顺序接收结果的已声明 List 流程变量；两个输出字段必须同时配置或同时留空',

  'designer.props.node.loop.outputSourceHelp':
    '已声明的内部流程变量；每次迭代前重置，迭代后追加到输出集合',

  'designer.props.node.loop.bodyNodes': '循环体节点',

  'designer.props.node.loop.bodyNodesHelp': '选择直接包含在当前循环中的节点',

  'designer.props.node.loop.bodyNodesPlaceholder': '选择循环体节点',

  'designer.props.bpmnLoop.title': 'BPMN 循环特征',

  'designer.props.bpmnLoop.mode': '循环模式',

  'designer.props.bpmnLoop.none': '不循环',

  'designer.props.bpmnLoop.standard': '标准 while/do-while 循环',

  'designer.props.bpmnLoop.multiInstance': '多实例',

  'designer.props.bpmnLoop.testBefore': '首次迭代前判断',

  'designer.props.bpmnLoop.testBeforeHelp':
    '开启时每次迭代前判断；关闭时先执行一次再判断（do-while）。条件为 true 时继续循环。',

  'designer.props.bpmnLoop.maximum': '最大迭代次数',

  'designer.props.subProcess.body': '嵌入式流程体',

  'designer.props.subProcess.children': '直属子节点',

  'designer.props.subProcess.childrenHelp':
    '请选择且仅选择一个开始事件、一个结束事件，以及该子流程直接拥有的全部节点',

  'designer.props.subProcess.boundaryHint': '顺序流不能跨越内嵌子流程的边界。',

  'designer.props.node.exclusiveGateway.title': '排他网关（XOR）',

  'designer.props.node.exclusiveGateway.desc':
    '选择首个条件为真的出边；没有匹配时走默认流（如已配置）。条件在连接线上配置。',

  'designer.props.node.inclusiveGateway.title': '包容网关（OR）',

  'designer.props.node.inclusiveGateway.desc':
    '所有条件为真的出边都会被激活并行执行；汇聚时等待所有被激活的入边完成。',

  'designer.props.node.parallelGateway.desc':
    '分叉时激活所有出边并行执行；汇聚时等待所有入边完成后继续。无需配置额外属性。',

  'designer.props.node.edgeConditionHint': '选中连接线后在「边属性」面板编辑条件',

  'designer.validation.title': '流程验证',

  'designer.validation.revalidate': '重新验证',

  'designer.validation.notRun': '未验证',

  'designer.validation.notRunDesc': '点击工具栏中的「验证流程」进行检查',

  'designer.validation.executionBoundary':
    '这里执行本地模型检查。发布由所连接 Server 按配置的执行类型进行预检查；通过预检查不代表 Run 已接收或 Worker 已就绪。',

  'designer.validation.passed': '本地模型检查通过',

  'designer.validation.passedDesc': '未发现本地模型问题；发布仍以服务器编译预检为准。',

  'designer.validation.errors': '错误',

  'designer.validation.warnings': '警告',

  'designer.validation.infos': '信息',

  'designer.validation.suggestion': '修复建议：',

  'designer.validation.involvedNodes': '涉及节点：',

  'designer.validation.involvedEdges': '涉及连接线：',

  'designer.validation.type.cycle': '环路',

  'designer.validation.type.isolated': '孤岛',

  'designer.validation.type.deadlock': '死锁',

  'designer.validation.type.unreachable': '不可达',

  'designer.validation.type.multiStart': '多起点',

  'designer.validation.type.multiEnd': '多终点',

  'designer.validation.type.noEnd': '无终点',

  'designer.validation.type.orphanEdge': '孤立边',

  'designer.validation.type.property': '节点属性',

  'designer.validation.toast.passed': '本地模型检查通过；发布仍需通过服务器预检',

  'designer.validation.toast.errors': '发现 {{count}} 个错误，请打开「验证」查看详情',

  'designer.validation.toast.warnings': '发现 {{count}} 个警告，请打开「验证」查看详情',

  'designer.validation.property.start.mustHaveOutgoing': '开始节点必须有至少一条出边',

  'designer.validation.property.start.shouldNotHaveIncoming': '开始节点不应有入边',

  'designer.validation.property.end.mustHaveIncoming': '结束节点必须有至少一条入边',

  'designer.validation.property.end.shouldNotHaveOutgoing': '结束节点不应有出边',

  'designer.validation.property.gateway.invalidShape':
    '网关应为分流（1 条入边、至少 2 条出边）或汇聚（至少 2 条入边、1 条出边）；排他分流也允许多条入边。',

  'designer.validation.property.gateway.joinConditionUnsupported': '汇聚网关的出边不能配置条件',

  'designer.validation.property.gateway.parallelConditionUnsupported': '并行网关的出边不能配置条件',

  'designer.validation.property.gateway.multipleDefaultBranches':
    '包容网关最多只能配置一条无条件默认分支',

  'designer.validation.property.gateway.nestedConcurrencyUnsupported':
    '循环内暂不支持并行或包容分流',

  'designer.validation.property.node.requiresExplicitGateway': '只有网关可以创建分支，请先添加网关',

  'designer.validation.property.node.conditionRequiresGateway':
    '条件只能配置在排他或包容分流网关的出边上',

  'designer.validation.property.node.inapplicableProperty':
    '属性「{{property}}」不适用于 TBBPM 节点类型「{{nodeType}}」',

  'designer.validation.property.condition.invalidType': '条件必须是文本形式的 Java 表达式',

  'designer.validation.property.condition.directMutation':
    'Java 表达式必须只读，不允许直接修改状态「{{operator}}」',

  'designer.validation.property.mapping.blankTypedLiteral':
    '输入 {{target}} 的 {{type}} 字面量不能为空或全为空白。',
  'designer.props.common.invocationAdvanced': '高级超时与重试配置',
  'designer.props.common.maxBackoffDefault': '由初始退避自动推导',
  'designer.props.common.recoveryPlanVariableHelp':
    '仅当不同操作需要不同恢复策略时使用。创建操作时固定本次恢复方案。',
  'designer.props.common.effectRecoveryHelp.manual': '结果无法确定时等待人工处理，不会自动重试。',
  'designer.props.common.effectRecoveryHelp.retry': '仅在同一次外部操作能够安全重复执行时选择。',
  'designer.props.common.effectRecoveryHelp.reconcile':
    '先查询原操作结果，确认未执行后才允许重新发起。',
  'designer.props.common.policyInvalidShape':
    '策略结构或字段类型无效。关闭此策略可移除导入的配置。',
  'designer.props.common.reconcileActionInvalidShape':
    '对账动作结构或字段类型无效。请先移除此动作，再重新配置。',
  'designer.props.common.removeInvalidReconcileAction': '移除无效对账动作',
  'designer.props.common.actionInvalidShape': '导入的动作结构无效。请明确替换该动作后重新配置。',
  'designer.props.common.replaceInvalidAction': '替换无效动作',
  'designer.props.common.actionFieldsInvalidShape':
    '部分动作字段类型无效。移除这些字段后可继续编辑，其余配置将保留。',
  'designer.props.common.removeInvalidActionFields': '移除无效动作字段',
  'designer.props.common.actionMappingsInvalidShape':
    '部分映射的结构或字段类型无效。移除后可继续编辑；其余映射将保留，但仍可能需要校验。',
  'designer.props.common.removeInvalidActionMappings': '移除无效映射',
  'designer.props.common.propertyValueInvalidShape':
    '导入的字段值类型无效。请明确清除此值后继续编辑，其余配置将保留。',
  'designer.props.common.removeInvalidPropertyValue': '清除无效值',
  'designer.props.common.invocationPolicyInapplicable':
    '持久化操作不能使用普通调用策略。请删除该策略，或明确修改执行语义。',
  'designer.props.common.effectPolicyInapplicable':
    '该恢复策略仅适用于持久化操作。请删除它，或修改执行语义。',
  'designer.props.common.invocationAdvancedConfigured': '高级超时与重试配置（已配置）',
  'designer.props.common.recoveryPlanVariableInvalid':
    '请选择当前作用域内声明为 EffectRecoveryPlan 的变量。已有非法值会保留，直到你选择有效变量。',
  'designer.props.common.recoveryPlanVariableEmpty':
    '请先声明 EffectRecoveryPlan 变量，或使用当前作用域内该类型的迭代元素。',
  'designer.props.common.effectRecoveryConflict':
    '部分配置不适用于当前恢复策略。请选择适用的策略，或移除冲突配置。',
  'designer.props.common.removeIncompatibleRecoverySettings': '移除不适用的配置',
  'designer.validation.property.invocationPolicy.inapplicable':
    '持久化操作（effect）不能声明普通调用策略。',
  'designer.validation.property.effectPolicy.recoveryPlanVariableUnknown':
    '恢复方案变量 {{name}} 在当前动作的作用域中不可见。',
  'designer.validation.property.effectPolicy.recoveryPlanVariableType':
    '恢复方案变量 {{name}} 必须声明为 EffectRecoveryPlan 类型。',
  'designer.props.common.chooseOneSource': '请选择一种来源，修正冲突的配置。',
  'designer.props.col.inputValueSource': '参数值来源',
  'designer.props.common.inputFromProcess': '流程数据或表达式',
  'designer.props.common.inputFromLiteral': '固定值',
  'designer.props.common.inputFromRequest': '原请求字段',
  'designer.props.common.inputFromGeneratedRequest': '引擎生成的请求标识',
  'designer.props.common.generatedRequestHelp':
    '引擎为每次 Effect 操作生成独立标识，重试和对账复用它。它不能用于不同 Run 之间去重；外部服务仍需支持安全重试或结果查询。',
  'designer.props.common.savedRequestFieldHelp':
    '填写原动作的参数名。恢复时读取保存的请求值，而不是当前流程变量。',
  'designer.props.common.invalidInputSource':
    '请选择一种有效的参数值来源，修正冲突或不受支持的绑定。',
  'designer.validation.property.mapping.inapplicableMetadata':
    'metadata 仅用于 Effect 输入，且不能与 source 或 value 同时声明',
  'designer.validation.property.mapping.inapplicableValue':
    'value 仅适用于未设置 source 的输入映射（{{reason}}）',

  'designer.validation.property.action.missingType': '请选择动作类型',

  'designer.validation.property.action.invalidExecution':
    '动作 execution 如有声明，必须为 replayable 或 effect',

  'designer.validation.property.action.missingClass': '请输入动作对应的 Java 类',

  'designer.validation.property.action.invalidClass': '请输入包含包名的完整 Java 类名',

  'designer.validation.property.action.invalidMethod': '请输入有效的 Java 方法名',

  'designer.validation.property.action.missingBean': '请输入动作对应的Bean名称',

  'designer.validation.property.action.invalidBean':
    'Bean名称不能有首尾空白，也不能包含控制字符或隐藏格式字符',

  'designer.validation.property.action.missingScriptLanguage': '请选择脚本语言',

  'designer.validation.property.action.missingScriptSource': '请输入脚本内容',

  'designer.validation.property.action.unsupportedType': '不支持动作类型「{{actionType}}」',

  'designer.validation.property.scriptTask.unsupportedActionType':
    'scriptTask 不支持动作类型「{{actionType}}」，请使用 script',

  'designer.validation.property.autoTask.unsupportedActionType':
    'autoTask 不支持动作类型「{{actionType}}」，请使用 class 或 bean',

  'designer.validation.property.invocationPolicy.invalid': '调用策略无效：{{message}}',

  'designer.validation.property.effectPolicy.invalid': 'Effect 恢复策略无效：{{message}}',

  'designer.validation.property.wait.event.invalid':
    '请输入非空白事件名称（最长 512 个码点，不得包含首尾空白、控制字符或隐藏格式字符）。',

  'designer.validation.property.timerTask.schedule':
    '定时任务只能设置一项：duration、durationExpression、wakeAt 或 wakeAtExpression',

  'designer.validation.property.timerTask.duration':
    '固定时长须为非负 ISO-8601 时长、精确到整毫秒，且不超过支持范围',

  'designer.validation.property.bpmCall.missingCode': '请输入要调用的 BPM 编码',

  'designer.validation.property.processCall.targetRequired':
    '请为被调用流程选择 Classpath 路径或精确版本',

  'designer.validation.property.processCall.targetConflict':
    '被调用流程的 Classpath 路径和版本不能同时设置',

  'designer.validation.property.processCall.invalidReference':
    '被调用流程的 code、classpath 或 version 不合法',

  'designer.validation.property.container.unknownParent': '父节点「{{parentId}}」不存在',

  'designer.validation.property.container.invalidParent':
    '父节点「{{parentId}}」不能包含 TBBPM 节点',

  'designer.validation.property.container.invalidChildType': '当前区域不支持 {{nodeType}} 节点',

  'designer.validation.property.container.parentCycle': '节点包含关系存在环',

  'designer.validation.property.container.crossBoundaryTransition': '连线不能跨越所属区域的边界',

  'designer.validation.property.loop.endHasOutgoing': '循环体的结束节点不能有出边',

  'designer.validation.property.loop.missingBody': '请在循环体中至少添加一个节点',

  'designer.validation.property.loop.missingCondition': '请输入条件循环的表达式',

  'designer.validation.property.loop.invalidMaxIterations':
    'maxIterations 必须是 1 到 2,147,483,647 之间的整数',

  'designer.validation.property.loop.missingCollection': '请选择要遍历的集合',

  'designer.validation.property.loop.unknownCollection': 'collection「{{name}}」未声明',

  'designer.validation.property.loop.missingItem': '请输入集合元素的变量名',

  'designer.validation.property.loop.invalidLocalVariable':
    '{{property}}「{{value}}」不是合法变量名',

  'designer.validation.property.loop.variableShadowing': '局部变量「{{name}}」不能遮蔽已有变量',

  'designer.validation.property.loop.itemIndexCollision': 'item 和 index 必须不同',

  'designer.validation.property.loop.invalidItemType': 'itemType 必须是合法 Java 类型名',

  'designer.validation.property.loop.unknownOutputReference': '输出引用「{{name}}」未声明',

  'designer.validation.property.loop.outputReferenceCollision': '输出目标和输出来源不能相同',

  'designer.validation.property.loop.outputSourceNotInner': '输出来源必须是内部流程变量',

  'designer.validation.property.loop.parallelBreakUnsupported': '并行集合遍历不支持 break',

  'designer.validation.property.loop.rootOnlyChildType': 'break/continue 必须位于循环体内',

  'designer.validation.property.conn.missingSource': '源节点「{{nodeId}}」不存在',

  'designer.validation.property.conn.missingTarget': '目标节点「{{nodeId}}」不存在',

  'designer.validation.property.conn.selfLoop': '节点不能连接到自己',

  'designer.validation.property.note.transitionNotAllowed': '注释节点不能与可执行节点连线',

  'designer.validation.property.bpmn.start.mustHaveOutgoing': '开始事件必须有出边',

  'designer.validation.property.bpmn.start.shouldNotHaveIncoming': '开始事件不应有入边',

  'designer.validation.property.bpmn.end.mustHaveIncoming': '结束事件必须有入边',

  'designer.validation.property.bpmn.end.shouldNotHaveOutgoing': '结束事件不应有出边',

  'designer.validation.property.bpmn.serviceTask.missingAction':
    '请为服务任务配置 CompileFlow 动作',

  'designer.validation.property.bpmn.serviceTask.unsupportedActionType':
    '服务任务仅支持 Java 方法和 Bean 动作',

  'designer.validation.property.bpmn.scriptTask.missingScriptFormat':
    '请为脚本任务选择 scriptFormat',

  'designer.validation.property.bpmn.scriptTask.missingScript': '请输入脚本任务内容',

  'designer.validation.property.bpmn.gateway.minTwoOutgoing': '网关应有至少 2 条出边（分支）',

  'designer.validation.property.bpmn.gateway.invalidShape':
    '网关应为分流（1 条入边、至少 2 条出边）或汇聚（至少 2 条入边、1 条出边）；排他分流也允许多条入边。',

  'designer.validation.property.bpmn.node.inapplicableProperty':
    '属性「{{property}}」不适用于 BPMN 节点类型「{{nodeType}}」',

  'designer.validation.property.bpmn.gateway.defaultUnsupported': '并行网关不能配置默认流',

  'designer.validation.property.bpmn.gateway.parallelConditionUnsupported':
    '并行网关的出边不能配置条件',

  'designer.validation.property.bpmn.gateway.parallelJoinBranchMismatch':
    '并行汇聚网关「{{join}}」要求「{{fork}}」的每条分支恰好对应一条独立入边；请先合并排他分支再接入该并行汇聚网关。',

  'designer.validation.property.bpmn.gateway.nestedConcurrencyUnsupported':
    '嵌入式子流程内暂不支持并行或包容分流',

  'designer.validation.property.bpmn.gateway.joinConditionUnsupported':
    '汇聚网关的出边不能配置条件',

  'designer.validation.property.bpmn.gateway.invalidDefault':
    '默认流「{{connectionId}}」不是该网关的出边',

  'designer.validation.property.bpmn.gateway.defaultHasCondition':
    '默认流「{{connectionId}}」不能配置条件',

  'designer.validation.property.bpmn.gateway.branchMissingCondition':
    '非默认流「{{connectionId}}」必须配置 Java 条件',

  'designer.validation.property.bpmn.gateway.duplicateCondition': '排他网关的出边条件不能重复',

  'designer.validation.property.bpmn.node.requiresExplicitGateway':
    '只有网关可以创建分支，请先添加网关',

  'designer.validation.property.bpmn.node.conditionRequiresGateway':
    '条件只能配置在排他或包容分流网关的出边上',

  'designer.validation.property.bpmn.receiveTask.missingMessageRef': '请为接收任务选择 BPMN 消息',

  'designer.validation.property.bpmn.receiveTask.unknownMessageRef':
    'messageRef「{{messageRef}}」必须唯一指向一条 BPMN 消息',

  'designer.validation.property.bpmn.receiveTask.invalidEventName':
    'BPMN 消息「{{messageRef}}」的运行时事件名必须包含 1–512 个 Unicode 码点，且不能含首尾空白、控制字符或格式字符',

  'designer.validation.property.bpmn.message.missingId': '请输入 BPMN 消息 ID',

  'designer.validation.property.bpmn.message.duplicateId': 'BPMN 消息 ID「{{messageId}}」重复',

  'designer.validation.property.bpmn.message.idCollision':
    'BPMN 消息 ID「{{messageId}}」与节点或顺序流 ID 冲突',

  'designer.validation.property.bpmn.message.missingName':
    '请为 BPMN 消息「{{messageId}}」输入运行时事件名',

  'designer.validation.property.bpmn.invalidProcessCode':
    'BPMN 根流程编码 {{code}} 同时用作 process.id。请以英文字母开头，后续只用英文字母、数字、点、下划线或连字符，总长最多 128 字符。',

  'designer.validation.property.bpmn.invalidId':
    'BPMN ID {{id}} 必须是合法的 XML NCName。重命名时请同步检查连线、图形引用和外部触发方。',

  'designer.validation.property.bpmn.callActivity.invalidCalledElement':
    'calledElement 必须是本地 QName，且流程编码须以英文字母开头。',

  'designer.validation.property.bpmn.callActivity.missingCalledElement':
    '请为调用活动输入 calledElement',

  'designer.validation.property.bpmn.subProcess.unknownParent':
    '节点引用了不存在的子流程父级「{{parentId}}」',

  'designer.validation.property.bpmn.subProcess.invalidParent':
    '节点父级「{{parentId}}」不是嵌入式子流程',

  'designer.validation.property.bpmn.subProcess.parentCycle': '嵌入式子流程层级存在父级循环',

  'designer.validation.property.bpmn.subProcess.crossContainerTransition':
    '顺序流不能跨越嵌入式子流程边界',

  'designer.validation.property.bpmn.process.duplicateNodeId':
    '整个 BPMN 文档中的节点 ID 必须全局唯一',

  'designer.validation.property.bpmn.loop.unsupportedNode':
    '循环特征只能配置在服务任务、脚本任务、接收任务、调用活动或嵌入式子流程上',

  'designer.validation.property.bpmn.loop.invalid': '循环配置无效：{{message}}',

  'designer.validation.property.bpmn.loop.unknownCollection':
    '多实例集合「{{name}}」不是已声明的流程变量',

  'designer.validation.property.bpmn.loop.unknownOutputReference':
    '多实例输出「{{name}}」不是已声明的流程变量',

  'designer.validation.property.bpmn.loop.outputSourceNotInner': '多实例输出来源必须是内部流程变量',

  'designer.validation.property.bpmn.loop.variableShadowing':
    '多实例变量「{{name}}」不能遮蔽流程状态变量',

  'designer.validation.property.bpmn.invocationPolicy.unsupportedNode':
    '调用策略只能配置在服务任务或脚本任务上',

  'designer.validation.property.bpmn.invocationPolicy.invalid': '调用策略无效：{{message}}',

  'designer.validation.property.bpmn.mapping.incomplete': '变量映射缺少必填字段',

  'designer.validation.property.bpmn.mapping.duplicate': '变量映射名称「{{name}}」重复',

  'designer.validation.property.bpmn.mapping.missingOutputTarget': '输出映射必须声明 target 属性',

  'designer.validation.property.bpmn.mapping.unknownOutputTarget':
    '输出目标「{{target}}」不是已声明的流程变量',

  'designer.validation.property.bpmn.mapping.duplicateOutputTarget':
    '输出目标「{{target}}」被重复赋值',

  'designer.validation.property.bpmn.mapping.multipleOutputs': '一个动作最多只能声明一个输出映射',

  'designer.validation.property.tbbpm.mapping.incomplete': '变量映射缺少必填字段',

  'designer.validation.property.tbbpm.mapping.duplicate': '变量映射名称「{{name}}」重复',

  'designer.validation.property.tbbpm.mapping.missingOutputTarget':
    '子流程输出映射必须声明 target 属性',

  'designer.validation.property.tbbpm.mapping.unknownOutputTarget':
    '输出目标「{{target}}」不是已声明的流程变量',

  'designer.validation.property.tbbpm.mapping.duplicateOutputTarget':
    '输出目标「{{target}}」被重复赋值',

  'designer.validation.property.tbbpm.mapping.multipleOutputs': '一个动作最多只能声明一个输出映射',

  'designer.validation.property.process.duplicateNodeId': '节点 ID「{{nodeId}}」重复',

  'designer.validation.property.process.variable.missingName': '流程变量名不能为空',

  'designer.validation.property.process.variable.invalidName':
    '流程变量「{{name}}」必须是合法的 Java 标识符',

  'designer.validation.property.process.variable.reservedName':
    '流程变量「{{name}}」使用了 CompileFlow 保留前缀',

  'designer.validation.property.process.variable.duplicateName': '流程变量「{{name}}」重复',

  'designer.validation.property.process.variable.missingType':
    '流程变量「{{name}}」必须声明 Java 类型',

  'designer.validation.property.process.variable.invalidType':
    '流程变量「{{name}}」的类型首尾不能包含空白',

  'designer.validation.property.process.variable.invalidDirection':
    '流程变量「{{name}}」的方向必须是 param、return 或 inner',

  'designer.validation.summary.passed': '✓ 本地模型检查通过',

  'designer.validation.summary.failed': '✗ {{details}}',

  'designer.validation.summary.errors': '{{count}} 个错误',

  'designer.validation.summary.warnings': '{{count}} 个警告',

  'designer.validation.summary.infos': '{{count}} 条信息',

  'designer.validation.issue.multiStart.missing': '流程缺少开始节点',

  'designer.validation.issue.multiStart.missingSuggestion': '添加一个开始节点',

  'designer.validation.issue.multiStart.multiple': '流程有 {{count}} 个起点节点',

  'designer.validation.issue.multiStart.multipleSuggestion': '仅保留一个开始节点',

  'designer.validation.issue.noEnd.message': '流程缺少终点节点',

  'designer.validation.issue.noEnd.suggestion': '添加一个结束节点',

  'designer.validation.issue.multiEnd.message': '流程存在 {{count}} 个终点节点',

  'designer.validation.issue.multiEnd.suggestion': '仅保留一个结束节点',

  'designer.validation.issue.cycle.message': '检测到环路 #{{index}}：{{path}}',

  'designer.validation.issue.cycle.suggestion':
    '移除构成环路的连线；需要重复执行时，请使用循环节点或活动的循环配置。',

  'designer.validation.issue.isolated.message': '{{count}} 个节点没有任何连线',

  'designer.validation.issue.isolated.suggestion': '连接这些节点到流程中，或删除它们',

  'designer.validation.issue.unreachable.message': '{{count}} 个节点无法从开始节点到达',

  'designer.validation.issue.unreachable.suggestion': '添加从起点到这些节点的路径，或删除这些节点',

  'designer.validation.issue.orphanEdge.message': '{{count}} 条连线缺少源节点或目标节点',

  'designer.validation.issue.orphanEdge.suggestion': '删除这些孤立的连接线',

  'designer.validation.issue.deadlock.ambiguous':
    '并行网关「{{name}}」的连线结构无效（入度={{inDegree}}，出度={{outDegree}}）',

  'designer.validation.issue.deadlock.ambiguousSuggestion':
    '分流网关需要 1 条入边和多条出边；汇合网关需要多条入边和 1 条出边',

  'designer.validation.issue.deadlock.missingJoin': '并行分流网关「{{name}}」缺少对应的汇合网关',

  'designer.validation.issue.deadlock.missingJoinSuggestion': '在并行分支汇合处添加一个汇合网关',

  'designer.clipboard.nothingToCopy': '没有可复制的内容',

  'designer.clipboard.selectNodeFirst': '请先选择要复制的节点',

  'designer.clipboard.cannotCopyStartEnd': '不能复制开始/结束节点',

  'designer.clipboard.copied': '已复制 {{count}} 个节点',

  'designer.clipboard.copyFailed': '复制失败',

  'designer.clipboard.openProcessFirst': '请先打开一个流程',

  'designer.clipboard.empty': '剪贴板为空',

  'designer.clipboard.expired': '剪贴板数据已过期',

  'designer.clipboard.noNodes': '剪贴板中没有节点',

  'designer.clipboard.pasted': '已粘贴 {{count}} 个节点',

  'designer.clipboard.pasteFailed': '粘贴失败',

  'designer.clipboard.cleared': '剪贴板已清空',

  'designer.properties.panel.tbbpm': '属性',

  'designer.properties.panel.bpmn': 'BPMN 属性',

  'designer.properties.tab.note': '注释属性',

  'designer.properties.tab.task': '任务属性',

  'designer.properties.tab.script': '脚本属性',

  'designer.properties.tab.parallel': '并行属性',

  'designer.properties.tab.inclusive': '包容属性',

  'designer.properties.tab.subBpm': '内嵌 BPM',

  'designer.properties.tab.bpmCall': 'BPM 调用',

  'designer.properties.tab.wait': '等待属性',

  'designer.properties.tab.timer': '定时属性',

  'designer.properties.tab.loop': '循环属性',

  'designer.properties.tab.break': '中断属性',

  'designer.properties.tab.continue': '继续属性',

  'designer.properties.tab.service': '服务配置',

  'designer.properties.tab.receive': '消息配置',

  'designer.properties.tab.exclusive': 'XOR 网关',

  'designer.properties.tab.parallelGateway': 'AND 网关',

  'designer.properties.tab.inclusiveGateway': 'OR 网关',

  'designer.properties.tab.callActivity': '调用活动',

  'designer.properties.tab.subProcess': '嵌入式子流程',

  'designer.xmlEditor.generationFailed': 'XML 生成失败',

  'designer.scriptEditor.placeholder': '// 请输入脚本代码…',

  'designer.localSnapshots.title': '本地快照',

  'designer.localSnapshots.empty': '暂无快照，保存流程后会自动创建',

  'designer.localSnapshots.loadFailed': '加载本地快照失败',

  'designer.localSnapshots.restore': '恢复',

  'designer.localSnapshots.restored': '已恢复快照',

  'designer.localSnapshots.restoreFailed': '恢复失败：{{message}}',

  'designer.localSnapshots.snapshotSize': '{{chars}} 个字符',

  'designer.debug.sim.errorNoStart': '流程缺少起点节点',

  'designer.debug.sim.errorStepNotPaused': '只能在暂停状态下单步执行',

  'designer.debug.sim.errorContinueNotPaused': '只能在暂停状态下继续执行',

  'designer.debug.sim.errorNodeNotFound': '节点不存在：{{nodeId}}',

  'designer.debug.sim.errorConcurrentGatewayUnsupported':
    '浏览器模拟不支持并行或包容分支，请使用服务器执行进行验证。',

  'designer.debug.sim.errorNoBranchMatched': '网关 {{nodeId}} 没有匹配的出边',

  'designer.debug.sim.errorTriggerEntryUnsupported':
    '浏览器模拟不支持触发入口 {{nodeId}}，请使用服务器执行。',

  'designer.debug.sim.errorServiceActionUnsupported':
    '节点「{{nodeId}}」仅支持模拟 class 或 bean 动作。',
  'designer.debug.sim.errorTimerUnsupported':
    '浏览器模拟无法推进定时任务 {{nodeId}}，请使用 Durable Runtime 验证定时行为。',

  'designer.debug.sim.errorLoopUnsupported':
    '浏览器模拟不支持节点 {{nodeId}} 的循环，请使用服务器执行。',

  'designer.debug.sim.errorCalledProcessUnsupported':
    '浏览器模拟无法执行节点 {{nodeId}} 调用的流程，请使用服务器执行。',

  'designer.debug.sim.errorEmbeddedProcessUnsupported':
    '浏览器模拟不支持节点 {{nodeId}} 的内嵌子流程，请使用服务器执行。',

  'designer.debug.sim.errorExpressionEvaluationFailed':
    '浏览器预览无法安全求值 {{elementId}} 上的表达式',

  'designer.debug.sim.errorDeadEnd': '执行停在没有出边的非结束节点 {{nodeId}}',
  'designer.debug.sim.errorCycle': '模拟再次到达节点 {{nodeId}}，已停止。',
  'designer.debug.sim.errorStepLimit': '模拟在节点 {{nodeId}} 附近达到步数上限，已停止。',
  'designer.debug.sim.errorRunSuperseded': '已开始新的模拟，本次运行已停止。',

  'designer.node.bpmn.start': '开始',

  'designer.node.bpmn.end': '结束',

  'designer.node.bpmn.serviceTask': '服务任务',

  'designer.node.bpmn.scriptTask': '脚本任务',

  'designer.node.bpmn.receiveTask': '接收任务',

  'designer.node.bpmn.exclusiveGateway': '排他网关',

  'designer.node.bpmn.parallelGateway': '并行网关',

  'designer.node.bpmn.inclusiveGateway': '包容网关',

  'designer.node.bpmn.callActivity': '调用活动',

  'designer.node.bpmn.subProcess': '嵌入式子流程',

  'designer.palette.dndFailed': '画布拖放功能不可用',

  'designer.props.common.timeoutPlaceholder': 'PT0S（不超时）',

  'designer.props.common.invocationTimeoutPlaceholder': '例如 PT2M',

  'designer.props.common.attemptTimeoutPlaceholder': '例如 PT30S',

  'designer.props.ph.varName': '例如 order',

  'designer.props.ph.javaType': 'java.lang.String',

  'designer.props.ph.mappingReference': '选择流程变量',

  'designer.props.ph.defaultValue': '输入字面量',

  'designer.props.ph.description': '映射说明（可选）',

  'designer.props.ph.javaClass': 'com.example.OrderService',

  'designer.props.ph.condition': '例如 amount > 1000',

  'designer.props.ph.loopWhile': '例如 counter < 10 && !cancelled',

  'designer.props.ph.loopCollection': '例如 orderList',

  'designer.props.ph.loopElement': '例如 order',

  'designer.props.ph.loopElementClass': '例如 com.example.model.Order',

  'designer.props.ph.loopIteration': '例如 iteration',

  'designer.props.ph.loopIndex': '例如 index',

  'designer.props.ph.defaultProcess': 'Flow_default',

  'designer.props.ph.messageId': 'message_order_confirmed',

  'designer.props.ph.callActivity': 'order.approval.flow',

  'designer.props.ph.script': '// 脚本',

  'designer.props.ph.processCode': '例如 user.approval.flow',

  'designer.props.ph.eventName': '例如 approval.completed',

  'designer.props.ph.methodName': 'processOrder',

  'designer.props.ph.methodNotify': 'notify',

  'designer.props.ph.methodExecute': 'execute',

  'designer.props.ph.beanName': 'orderService',

  'designer.props.ph.beanNotify': 'notifyService',

  'designer.props.ph.scriptLanguage': 'java 或 qlexpress',

  'designer.props.ph.scriptSource': 'return value + 1;',

  'designer.props.section.scriptConfig': '脚本配置',

  'designer.props.section.messageConfig': '消息配置',

  'designer.props.section.callConfig': '调用配置',

  'designer.props.section.execConfig': '执行配置',

  'designer.props.section.whileConfig': '条件循环配置',

  'designer.props.section.foreachConfig': '集合遍历配置',

  'designer.props.section.loopBody': '循环体',

  'designer.props.section.edgeConditionNote': '出边条件说明',

  'designer.props.table.emptyActionVars': '暂无变量参数',

  'designer.props.node.parallelGateway.title': 'AND 网关（并行网关）',

  'designer.props.node.waitTask.triggerTip':
    'Durable 为每次到达此节点生成独立 WaitToken。调用 completeWait(token, payload) 恢复对应的等待。截止时间和结果映射需要 Durable。',

  'designer.props.node.loop.whileExampleTitle': '// 条件循环示例',

  'designer.props.node.loop.forEachExampleTitle': '// 集合遍历示例',

  'designer.props.node.loop.controlTitle': '循环控制',

  'designer.props.node.loop.controlSupported': '支持的控制语句：',

  'designer.props.node.loop.breakDesc': '— 立即退出循环',

  'designer.props.node.loop.continueDesc': '— 跳过当前迭代，继续下一次循环',

  'designer.props.node.loop.limitBehaviorHint': '达到迭代上限后条件若仍为 true，执行将失败',

  'designer.props.node.scriptTask.scriptFormat': '脚本格式（scriptFormat）',

  'designer.props.node.scriptTask.script': '脚本内容（script）',

  'designer.props.node.receiveTask.messageId': '消息 ID（messageRef）',

  'designer.props.node.receiveTask.messageHelp':
    'messageRef 引用顶层 BPMN 消息的 ID。输入新的 ID 时，Workbench 会创建对应的消息定义。',

  'designer.props.node.receiveTask.eventName': '运行时事件名',

  'designer.props.node.receiveTask.eventNameHelp':
    '对于符合条件的 ProcessEngine 触发入口，将 ProcessTrigger.on(nodeId, message.name) 和调用方传入的状态交给 trigger API。修改名称会影响引用此消息的所有任务。',

  'designer.props.node.receiveTask.eventNamePlaceholder': 'payment.received',

  'designer.props.node.callActivity.calledElement': '被调用元素（calledElement）',

  'designer.props.node.callActivity.calledElementHelp':
    '填写子流程的规范编码。首字符为英文字母，后续可用英文字母、数字、点、下划线和连字符。',

  'designer.props.processCall.targetType': '目标类型',

  'designer.props.processCall.targetType.classpath': 'Classpath',

  'designer.props.processCall.targetType.version': '精确版本',

  'designer.props.processCall.classpath': 'Classpath 路径',

  'designer.props.processCall.classpathPlaceholder': '例如 flows/payment.bpmn',

  'designer.props.processCall.version': '子流程固定版本',

  'designer.props.processCall.versionPlaceholder': '例如 2026.07.29-1',

  'designer.actions.selectNodeToCopy': '请先选择要复制的节点',

  'designer.actions.unsavedLeaveTitle': '未保存的更改',

  'designer.actions.unsavedLeaveContent': '当前更改尚未保存，是否离开？',

  'designer.actions.saveAndLeave': '保存并离开',

  'designer.actions.leaveWithoutSaving': '直接离开',

  'designer.actions.noProcessToExport': '没有可导出的流程',

  'designer.actions.exportXmlSuccess': 'XML 已导出',

  'designer.actions.exportXmlFailed': '导出 XML 失败',

  'designer.actions.importXmlSuccess': 'XML 已导入',

  'designer.actions.importXmlFailed': '导入失败：{{message}}',

  'designer.actions.importXmlInvalid': '请检查 XML 格式',

  'designer.actions.importXmlDraftChanged':
    '导入期间草稿发生了变化，已保留你的编辑。如需替换，请重新导入。',

  'designer.actions.canvasNotReady': '画布尚未就绪，请稍后重试',

  'designer.actions.duplicateSuccess': '流程已复制，可在流程列表中打开副本',

  'designer.actions.duplicateFailed': '创建副本失败',

  'designer.actions.duplicateSuffix': '（副本）',

  'designer.actions.deleteFailed': '删除失败',

  'designer.actions.deleteSuccess': '流程已删除',

  'designer.actions.xmlFormatError': 'XML 格式错误：{{message}}',

  'designer.actions.xmlParseFailed': '解析失败',

  'designer.actions.xmlEditorTitle': 'XML 源码编辑器 — {{name}}',

  'designer.actions.xmlEditorTitleDefault': 'XML 源码编辑器',

  'designer.actions.exportImageFailed': '导出图片失败',

  'designer.actions.exportImageSuccess': '已导出 PNG 和 SVG 图片',

  'designer.actions.duplicateOperateUnavailable': '从流程管理打开的流程不支持复制',

  'designer.flow.defaultName': '新建{{type}}流程',

  'designer.flow.importedName': '导入的流程',

  'designer.flow.exampleName': '示例流程',

  'designer.header.backToOperate': '返回流程管理',

  'designer.header.operate': '流程管理',

  'designer.warnings.title': '导入警告',

  'designer.xmlParse.warning.NODE_PARSE_WARNING': '无法解析节点（{{location}}）：{{message}}',

  'designer.xmlParse.warning.CONNECTION_PARSE_WARNING': '无法解析连线（{{location}}）：{{message}}',

  'designer.xmlParse.warning.INVALID_SOURCE_REF': '连线源节点无效（{{location}}）：{{message}}',

  'designer.xmlParse.warning.INVALID_TARGET_REF': '连线目标节点无效（{{location}}）：{{message}}',

  'designer.xmlParse.warning.SCHEMA_VALIDATION_WARNING':
    '结构校验警告（{{location}}）：{{message}}',

  'designer.warnings.dismiss': '关闭',

  'designer.split.canvasStaleHint': '画布有未保存的更改。请应用 XML 修改，或切换视图刷新预览。',

  'designer.properties.selectNode': '请选择一个节点',

  'designer.properties.selectNodeHint': '点击画布中的节点查看和编辑属性',

  'designer.properties.selectEdge': '请选择一个连接线',

  'designer.properties.selectEdgeHint': '点击画布中的连接线查看和编辑属性',

  'designer.properties.updateFailed': '更新属性失败',

  'designer.properties.generalTab': '通用',

  'designer.edge.title': '连接线属性',

  'designer.edge.name': '连接名称',

  'designer.edge.nameTooltip': '用于标识连线，如「同意」「拒绝」或「默认」',

  'designer.edge.namePlaceholder': '请输入连接名称',

  'designer.edge.condition': '条件表达式',

  'designer.edge.advancedEdit': '高级编辑',

  'designer.edge.expressionTooltip': '排他或包容分流网关的非默认出边必须配置条件。',

  'designer.edge.expressionHelp': '使用无副作用的 Java 布尔表达式，例如：amount > 1000',

  'designer.edge.expressionPlaceholder': '例如 amount > 1000',

  'designer.edge.sourceNode': '源节点',
  'designer.edge.conditionOrder': '条件求值顺序',
  'designer.edge.firstMatch': '排他网关选择第一个满足条件的分支。',
  'designer.edge.earlier': '提前求值',
  'designer.edge.later': '延后求值',

  'designer.edge.targetNode': '目标节点',

  'designer.connection.createTitle': '创建连接',

  'designer.connection.create': '创建',

  'designer.connection.createHint':
    '选择源节点和目标节点。此方式无需精确拖拽端口，也可使用键盘完成。',

  'designer.connection.source': '源节点',

  'designer.connection.target': '目标节点',

  'designer.connection.sourcePlaceholder': '搜索并选择源节点',

  'designer.connection.targetPlaceholder': '搜索并选择目标节点',

  'designer.connection.sourceRequired': '请选择源节点',

  'designer.connection.targetRequired': '请选择目标节点',

  'designer.connection.invalid': '请选择同一流程层级中允许连接且尚未重复连接的节点',

  'designer.variableManager.title': '流程变量',

  'designer.variableManager.add': '添加变量',

  'designer.variableManager.edit': '编辑变量',

  'designer.variableManager.empty': '暂无变量，点击「添加变量」创建',

  'designer.variableManager.tip':
    '填写 Java 类型声明，例如 int、java.lang.String 或 java.util.List&lt;java.lang.String&gt;。',

  'designer.variableManager.col.name': '变量名',

  'designer.variableManager.col.dataType': '数据类型',

  'designer.variableManager.col.direction': '方向',

  'designer.variableManager.col.defaultValue': '默认值',

  'designer.variableManager.col.description': '描述',

  'designer.variableManager.col.actions': '操作',

  'designer.variableManager.dir.param': '入参',

  'designer.variableManager.dir.return': '返回',

  'designer.variableManager.dir.inner': '内部',

  'designer.variableManager.deleted': '变量已删除',

  'designer.variableManager.updated': '变量已更新',

  'designer.variableManager.added': '变量已添加',

  'designer.variableManager.deleteConfirm': '删除该变量？',

  'designer.variableManager.field.name': '变量名',

  'designer.variableManager.field.nameRequired': '请输入变量名',

  'designer.variableManager.field.nameDuplicate': '变量名必须唯一',

  'designer.variableManager.field.nameInvalid': '请输入合法的 Java 标识符',

  'designer.variableManager.field.nameReserved': '该前缀由 CompileFlow 保留',

  'designer.variableManager.field.namePlaceholder': '例如 orderData',

  'designer.variableManager.field.dataType': '数据类型（Java 类型）',

  'designer.variableManager.field.dataTypeRequired': '请输入 Java 类型',

  'designer.variableManager.field.dataTypePlaceholder': '例如 int 或 java.lang.String',

  'designer.variableManager.field.direction': '方向',

  'designer.variableManager.field.description': '描述',

  'designer.variableManager.field.descriptionPlaceholder': '可选：变量描述',

  'designer.variableManager.field.defaultValue': '默认值',

  'designer.variableManager.field.defaultValuePlaceholder': '按声明数据类型解析的字面量',

  'designer.nodeSearch.title': '搜索节点',

  'designer.nodeSearch.total': '（共 {{count}} 个节点）',

  'designer.nodeSearch.placeholder': '按节点名称、ID 或类型搜索…',

  'designer.nodeSearch.noResults': '未找到匹配的节点',

  'designer.nodeSearch.startHint': '输入关键词',

  'designer.nodeSearch.startSubhint': '支持按节点名称、ID 或类型搜索',

  'designer.nodeSearch.position': '位置',

  'designer.nodeSearch.nodeId': 'ID',

  'designer.nodeSearch.tipsTitle': '搜索提示：',

  'designer.nodeSearch.tip1': '支持模糊搜索，不区分大小写',

  'designer.nodeSearch.tip2': '点击搜索结果可快速定位到节点',

  'designer.nodeSearch.tip3': '快捷键：Ctrl/Cmd + F 打开搜索',

  'designer.nodeSearch.tip4': '快捷键：Esc 关闭搜索',

  'designer.nodeSearch.type.start': '开始',

  'designer.nodeSearch.type.end': '结束',

  'designer.nodeSearch.type.autoTask': '自动任务',

  'designer.nodeSearch.type.scriptTask': '脚本任务',

  'designer.nodeSearch.type.exclusive': '排他网关',

  'designer.nodeSearch.type.parallel': '并行网关',

  'designer.nodeSearch.type.inclusive': '包容网关',

  'designer.nodeSearch.type.subBpm': '内嵌 BPM',

  'designer.nodeSearch.type.while': '条件循环',

  'designer.nodeSearch.type.foreach': '集合遍历',

  'designer.nodeSearch.type.bpmCall': 'BPM 调用',

  'designer.nodeSearch.type.waitTask': '等待任务',

  'designer.nodeSearch.type.timerTask': '定时任务',

  'designer.nodeSearch.type.break': '中断循环',

  'designer.nodeSearch.type.continue': '继续循环',

  'designer.nodeSearch.type.note': '注释',

  'designer.errorBoundary.title': '设计器出现错误',

  'designer.errorBoundary.unknown': '设计器遇到未预期错误',

  'designer.errorBoundary.devInfo': '技术详情',

  'designer.errorBoundary.retry': '重试',

  'designer.errorBoundary.reload': '刷新页面',

  'designer.loading.default': '加载中…',

  'designer.loading.suspense': '加载中…',

  'designer.loading.rightPanel': '加载面板中…',

  'designer.loading.monacoPlain': '可直接编辑文本，增强编辑器加载中…',
  'designer.loading.monacoReady': '增强编辑器已就绪，切换将重置编辑器撤销历史。',
  'designer.loading.monacoUnavailable': '增强编辑器暂不可用，可继续编辑文本。',
  'designer.loading.monacoSwitch': '切换到增强编辑器',

  'designer.flowInit.exampleMissingXml': '示例缺少可导入的流程 XML',

  'designer.flowInit.exampleLoaded': '已加载示例：{{name}}',

  'designer.flowInit.exampleLoadFailed': '加载示例失败：{{message}}',

  'designer.flowInit.exampleCheckData': '请检查示例数据',

  'designer.flowInit.flowNotFound': '流程不存在',

  'designer.flowInit.templateNotFound': '模板不存在：{{id}}',

  'designer.flowInit.templateCreated': '已从模板「{{name}}」创建流程',

  'designer.flowInit.templateFrom': '基于 {{name}}',

  'designer.flowInit.templateLoadFailed': '模板加载失败',

  'designer.flowInit.createFailed': '创建流程失败',

  'designer.flowInit.operateLoaded': '已加载流程：{{name}}',

  'designer.flowInit.operateLoadFailed': '加载流程失败：{{message}}',

  'designer.flowInit.operateLoadFailedGeneric': '流程加载失败',

  'designer.flowInit.errorTitle': '无法打开设计器',

  'designer.flowInit.invalidEntry': '设计器链接不完整或无效。',

  'designer.flowInit.errorGeneric': '流程加载失败，请重试或返回工作区。',

  'designer.flowInit.retry': '重试',

  'designer.flowInit.backToWorkspace': '返回工作区',

  'designer.condition.title': '条件表达式编辑器',

  'designer.condition.tab.editor': '编辑器',

  'designer.condition.tab.templates': '模板',

  'designer.condition.tab.help': '帮助',

  'designer.condition.content': '条件表达式',

  'designer.condition.variables': '可用变量',

  'designer.condition.operators': '运算符',

  'designer.condition.validation.directMutation':
    '条件必须无副作用；不允许直接修改状态的运算符“{{operator}}”',

  'designer.condition.help.syntaxTitle': '表达式语法',

  'designer.condition.help.syntax1': 'BPMN 条件使用 <code>Java 布尔表达式</code>',

  'designer.condition.help.syntax2': 'TBBPM 条件同样使用 <code>Java 布尔表达式</code>',

  'designer.condition.help.syntax3': '条件表达式不应产生副作用',

  'designer.condition.help.examplesTitle': '示例',

  'designer.condition.help.notesTitle': '注意事项',

  'designer.condition.help.note1': '使用 boolean 或 java.lang.Boolean；只有 true 才会选中分支',

  'designer.condition.help.note2': '变量名区分大小写',

  'designer.condition.help.note3':
    '字符串使用双引号；建议用 <code>"READY".equals(status)</code> 避免空值错误',

  'designer.condition.help.note4': '浏览器模拟仅支持部分语法，请使用服务器执行做最终验证',

  'designer.condition.tpl.compare': '数值比较',

  'designer.condition.tpl.compare.amountGt': '金额大于 1000',

  'designer.condition.tpl.compare.qtyRange': '数量在范围内',

  'designer.condition.tpl.compare.priceNotEmpty': '价格不为空',

  'designer.condition.tpl.string': '字符串判断',

  'designer.condition.tpl.string.statusPending': '状态等于待审核',

  'designer.condition.tpl.string.vipUser': '类型为 VIP 用户',

  'designer.condition.tpl.string.nameContains': '名称包含关键字',

  'designer.condition.tpl.logic': '布尔逻辑',

  'designer.condition.tpl.logic.approvedPaid': '已审核且已支付',

  'designer.condition.tpl.logic.urgentOrHigh': '紧急或高优先级',

  'designer.condition.tpl.logic.notCancelled': '未取消',

  'designer.condition.tpl.collection': '集合操作',

  'designer.condition.tpl.collection.itemsNotEmpty': '订单项不为空',

  'designer.condition.tpl.collection.listGt3': '列表长度大于 3',

  'designer.condition.tpl.collection.tagsContains': '包含指定元素',

  'designer.shortcuts.copyNode': '复制节点',

  'designer.shortcuts.pasteNode': '粘贴节点',

  'designer.shortcuts.deleteNode': '删除选中节点',

  'designer.shortcuts.searchNodes': '搜索节点',

  'designer.shortcuts.help': '快捷键帮助',

  'designer.loading.propertiesPanel': '加载属性面板…',

  'designer.clipboard.pasteSuffix': '_副本',

  'designer.expr.modeVisual': '可视化',

  'designer.expr.modeText': '文本',

  'designer.expr.insertVariable': '插入变量',

  'designer.expr.selectVariable': '选择变量…',

  'designer.expr.insertOperator': '插入运算符',

  'designer.expr.label': '表达式',

  'designer.expr.placeholder': '输入表达式，例如 variable > 100 && "active".equals(status)',

  'designer.expr.panelFunctions': 'Java 方法示例',

  'designer.expr.panelTemplates': '表达式模板',

  'designer.expr.apply': '应用',

  'designer.expr.syntaxHint': '语法提示',

  'designer.expr.syntaxTip1': '变量名使用字母、数字、下划线',

  'designer.expr.syntaxTip2': '字符串使用双引号，通过 "active".equals(status) 比较值',

  'designer.expr.syntaxTip3': '条件使用无副作用的 Java 表达式',

  'designer.expr.validation.rawJava': '请直接填写 Java 表达式，不使用 ${...} 或 #{...} 包装。',

  'designer.expr.validation.empty': '表达式不能为空',

  'designer.expr.validation.parens': '括号不匹配',

  'designer.expr.validation.illegal': '包含非法字符',

  'designer.expr.validation.ok': '基础检查通过，以服务端编译结果为准',

  'designer.expr.op.eq': '等于',

  'designer.expr.op.ne': '不等于',

  'designer.expr.op.gt': '大于',

  'designer.expr.op.lt': '小于',

  'designer.expr.op.gte': '大于等于',

  'designer.expr.op.lte': '小于等于',

  'designer.expr.op.and': '且',

  'designer.expr.op.or': '或',

  'designer.expr.op.not': '非',

  'designer.expr.op.contains': '包含',

  'designer.expr.op.startsWith': '以…开头',

  'designer.expr.op.endsWith': '以…结尾',

  'designer.expr.op.isNull': '为空',

  'designer.expr.op.isNotNull': '不为空',

  'designer.expr.cat.compare': '比较',

  'designer.expr.cat.logic': '逻辑',

  'designer.expr.cat.string': '字符串',

  'designer.expr.cat.null': '判空',

  'designer.expr.fn.isEmpty': '判断字符串是否为空',

  'designer.expr.fn.isNotEmpty': '判断字符串是否非空',

  'designer.expr.fn.contains': '判断是否包含子串',

  'designer.expr.fn.length': '获取字符串长度',

  'designer.expr.fn.toUpperCase': '转换为大写',

  'designer.expr.fn.toLowerCase': '转换为小写',

  'designer.expr.fn.parseInt': '转换为整数',

  'designer.expr.fn.parseDouble': '转换为浮点数',

  'designer.expr.tpl.strEq': '字符串相等',

  'designer.expr.tpl.strEqDesc': '判断字符串相等',

  'designer.expr.tpl.numCmp': '数值比较',

  'designer.expr.tpl.numCmpDesc': '判断数值大小',

  'designer.expr.tpl.range': '范围判断',

  'designer.expr.tpl.rangeDesc': '判断是否在范围内',

  'designer.expr.tpl.notEmpty': '非空判断',

  'designer.expr.tpl.notEmptyDesc': '判断非空且非空字符串',

  'designer.expr.tpl.contains': '包含判断',

  'designer.expr.tpl.containsDesc': '判断是否包含关键字',

  'designer.expr.tpl.multiOr': '匹配任意值',

  'designer.expr.tpl.multiOrDesc': '匹配多个值中的任意一个',

  'designer.shortcutsModal.title': '快捷键参考',

  'designer.shortcutsModal.searchPlaceholder': '搜索快捷键或操作…',

  'designer.shortcutsModal.col.category': '分类',

  'designer.shortcutsModal.col.shortcut': '快捷键',

  'designer.shortcutsModal.col.description': '说明',

  'designer.shortcutsModal.tipTitle': '提示：',

  'designer.shortcutsModal.tipMac': '在 Mac 上，使用 Cmd 代替 Ctrl',

  'designer.shortcutsModal.tipConflict': '某些快捷键可能与浏览器或操作系统快捷键冲突',

  'designer.shortcutsModal.tipF1': '按 F1 随时打开此帮助',

  'designer.shortcutsModal.tipHelp': '按 Ctrl+/ 随时打开此帮助',

  'designer.shortcuts.cat.file': '文件操作',

  'designer.shortcuts.cat.edit': '编辑操作',

  'designer.shortcuts.cat.canvas': '画布操作',

  'designer.shortcuts.cat.node': '节点操作',

  'designer.shortcuts.cat.nav': '查找导航',

  'designer.shortcuts.cat.debug': '验证调试',

  'designer.shortcuts.cat.other': '其他',

  'designer.shortcuts.item.save': '保存流程',

  'designer.shortcuts.item.import': '导入 XML 文件',

  'designer.shortcuts.item.export': '导出 XML 文件',

  'designer.shortcuts.item.undo': '撤销上一步操作',

  'designer.shortcuts.item.redo': '重做上一步操作',

  'designer.shortcuts.item.copy': '复制选中节点',

  'designer.shortcuts.item.paste': '粘贴节点',

  'designer.shortcuts.item.delete': '删除选中节点',

  'designer.shortcuts.item.selectAll': '全选所有节点',

  'designer.shortcuts.item.deselect': '取消选择',

  'designer.shortcuts.item.zoomIn': '放大画布',

  'designer.shortcuts.item.zoomOut': '缩小画布',

  'designer.shortcuts.item.zoomReset': '重置缩放',

  'designer.shortcuts.item.zoomFit': '适应画布',

  'designer.shortcuts.item.pan': '平移画布',

  'designer.shortcuts.item.rubberband': '框选节点',

  'designer.shortcuts.item.nodeProperties': '编辑节点属性',

  'designer.shortcuts.item.nodeConnect': '连接节点',

  'designer.shortcuts.item.nodeMove': '移动节点',

  'designer.shortcuts.item.search': '搜索节点',

  'designer.shortcuts.item.refresh': '刷新画布',

  'designer.shortcuts.item.validate': '验证流程',

  'designer.shortcuts.item.debug': '打开调试器',

  'designer.shortcuts.item.breakpoint': '在选中节点设置断点',

  'designer.shortcuts.item.help': '显示此帮助',

  'designer.shortcuts.item.fullscreen': '切换全屏',

  'designer.shortcuts.gesture.doubleClickNode': '双击节点',

  'designer.shortcuts.gesture.dragPort': '拖动连接点',

  'designer.shortcuts.gesture.dragNode': '拖动节点',

  'designer.help.title': '帮助',

  'designer.help.section.quickStart': '快速开始',

  'designer.help.section.nodeTypes': '节点类型',

  'designer.help.section.faq': '常见问题',

  'designer.help.section.bestPractices': '最佳实践',

  'designer.help.section.links': '相关链接',

  'designer.help.quickStart.step1.title': '第一步：创建流程',

  'designer.help.quickStart.step1.li1': '从左侧节点面板将「开始」节点拖到画布',

  'designer.help.quickStart.step1.li2': '添加流程所需的任务和网关',

  'designer.help.quickStart.step1.li3': '添加「结束」节点',

  'designer.help.quickStart.step2.title': '第二步：连接节点',

  'designer.help.quickStart.step2.li1': '从一个节点的连接点拖到另一个节点，创建连线',

  'designer.help.quickStart.step2.li2': '选中连线，在支持条件的连线上编辑条件表达式',

  'designer.help.quickStart.step3.title': '第三步：配置属性',

  'designer.help.quickStart.step3.li1': '点击节点，在右侧属性面板编辑节点属性',

  'designer.help.quickStart.step3.li2': '自动任务：配置 Java 方法或 Bean 动作',

  'designer.help.quickStart.step3.li3': '脚本任务：选择脚本语言并输入脚本',

  'designer.help.quickStart.step3.li4': '排他网关：在连接线上配置条件表达式',

  'designer.help.quickStart.step4.title': '第四步：验证和调试',

  'designer.help.quickStart.step4.li1': '点击工具栏的「验证」按钮检查流程错误',

  'designer.help.quickStart.step4.li2':
    '点击「调试」，在浏览器中模拟支持的节点；动作结果为模拟值，不会实际调用 Java 方法或执行脚本',

  'designer.help.quickStart.step4.li3': '设置断点，单步调试',

  'designer.help.quickStart.step5.title': '第五步：保存和导出',

  'designer.help.quickStart.step5.li1': '点击「保存」保存流程',

  'designer.help.quickStart.step5.li2': '导出 XML 流程定义',

  'designer.help.quickStart.step5.li3': '将流程图导出为 PNG 和 SVG 图片',

  'designer.help.nodeTypes.flowControl': '流程控制节点',

  'designer.help.nodeTypes.start': '开始 — 流程入口',

  'designer.help.nodeTypes.end': '结束 — 流程出口',

  'designer.help.nodeTypes.tasks': '任务节点',

  'designer.help.nodeTypes.autoTask': '自动任务 — 调用 Java 方法或 Bean',

  'designer.help.nodeTypes.waitTask':
    '等待任务 — 普通引擎的触发入口（可选事件名称），或 Durable 的持久化等待',

  'designer.help.nodeTypes.timerTask': '定时任务 — Durable 等待固定时长或指定时刻',

  'designer.help.nodeTypes.scriptTask': '脚本任务 — 执行内联代码',

  'designer.help.nodeTypes.gateways': '网关节点',

  'designer.help.nodeTypes.exclusive': '排他网关 — 根据条件选择一个分支（XOR）',

  'designer.help.nodeTypes.parallel': '并行网关 — 同时执行多个分支（AND）',

  'designer.help.nodeTypes.inclusive': '包容网关 — 执行满足条件的所有分支（OR）',

  'designer.help.nodeTypes.subprocess': '子流程节点',

  'designer.help.nodeTypes.subBpm': '内嵌 BPM — 在当前 BPM 中组织一组节点',

  'designer.help.nodeTypes.bpmCall': 'BPM 调用 — 调用另一个 BPM 定义',

  'designer.help.nodeTypes.while':
    'TBBPM While 循环 — Java 条件为 true 时重复执行，必须设置迭代上限',

  'designer.help.nodeTypes.foreach': 'Foreach 循环 — 顺序遍历集合或使用 Durable 并行模式',

  'designer.help.nodeTypes.loopControl': '循环控制节点',

  'designer.help.nodeTypes.continue': '继续循环 — 类似编程语言的 continue',

  'designer.help.nodeTypes.break': '中断循环 — 退出最近的外层循环，并行 foreach 不支持',

  'designer.help.nodeTypes.other': '其他节点',

  'designer.help.nodeTypes.note': '注释 — 添加说明文字，不影响流程执行',

  'designer.help.faq.branch.q': '如何创建条件分支？',

  'designer.help.faq.branch.a':
    '使用至少有两条出边的排他分流网关。为非默认出边配置条件；可选的默认出边不设置条件。',

  'designer.help.faq.branch.example': '示例：连接线1配置 amount > 1000，连接线2配置 amount <= 1000',

  'designer.help.faq.panel.q': '选中节点后，属性面板没有响应怎么办？',

  'designer.help.faq.panel.a': '请尝试：',

  'designer.help.faq.panel.li1': '刷新页面重新加载流程',

  'designer.help.faq.panel.li2': '检查浏览器控制台是否有错误信息',

  'designer.help.faq.panel.li3': '确保节点已成功添加到画布（查看状态栏节点数）',

  'designer.help.faq.variables.q': '如何引用流程变量？',

  'designer.help.faq.variables.a': '在表达式中直接使用变量名。',

  'designer.help.faq.variables.example': '示例：amount > 1000 && "active".equals(status)',

  'designer.help.faq.variables.tip': '请先在「流程变量」中定义要使用的变量',

  'designer.help.faq.validation.q': '如何修复验证问题？',

  'designer.help.faq.validation.a': '点击「验证」面板中的问题查看详情：',

  'designer.help.faq.validation.li1': '流程必须有开始和结束节点',

  'designer.help.faq.validation.li2': '自动任务必须配置完整的动作',

  'designer.help.faq.validation.li3':
    '排他分流网关至少需要两条出口。非默认出口须配置条件；可选的默认出口不得配置条件。',

  'designer.help.faq.validation.li4': '检查是否有孤立节点（未连接的节点）',

  'designer.help.faq.debug.q': '如何使用调试器？',

  'designer.help.faq.debug.a':
    '浏览器模拟仅支持部分节点和条件。验证真实动作和 Durable 行为时，请使用服务端执行。模拟步骤如下：',

  'designer.help.faq.debug.li1': '点击工具栏的「调试」按钮打开调试面板',

  'designer.help.faq.debug.li2': '在「初始变量」中输入 JSON 对象',

  'designer.help.faq.debug.li3': '（可选）在节点上设置断点',

  'designer.help.faq.debug.li4': '点击「开始」运行模拟',

  'designer.help.faq.debug.li5': '观察「变量」和「执行日志」面板',

  'designer.help.faq.rubberband.q': '如何框选多个节点？',

  'designer.help.faq.rubberband.a': '按住 Shift 键并在画布上拖动，即可框选多个节点。',

  'designer.help.faq.rubberband.tip': '框选后可以一起移动、复制或删除节点',

  'designer.help.practices.naming.title': '命名规范',

  'designer.help.practices.naming.li1': '节点名称：使用动词+名词，如「验证订单」、「发送邮件」',

  'designer.help.practices.naming.li2': '变量名称：使用驼峰命名法，如 orderAmount、userName',

  'designer.help.practices.naming.li3': '流程代码：使用小写字母+下划线，如 order_process',

  'designer.help.practices.design.title': '流程设计原则',

  'designer.help.practices.design.li1': '单一职责：一个流程只做一件事',

  'designer.help.practices.design.li2': '将较大的流程片段拆分为子流程，保持结构清晰',

  'designer.help.practices.design.li3': '为关键动作设计失败处理',

  'designer.help.practices.design.li4': '可读性：使用注释节点说明复杂逻辑',

  'designer.help.practices.performance.title': '性能优化',

  'designer.help.practices.performance.li1': '避免在循环中调用耗时操作',

  'designer.help.practices.performance.li2': '当多个分支可以并发执行时，使用并行网关',

  'designer.help.practices.performance.li3': '合理使用子流程，避免流程定义过大',

  'designer.help.practices.performance.li4': '脚本任务中避免复杂计算，优先使用 Java 方法',

  'designer.help.practices.security.title': '安全建议',

  'designer.help.practices.security.li1': '敏感信息不要硬编码在脚本中',

  'designer.help.practices.security.li2': '使用应用配置或密钥管理服务保存敏感数据',

  'designer.help.practices.security.li3': '不要用不可信输入拼接可执行代码',

  'designer.help.practices.security.li4': '在服务器执行前审查脚本和类方法动作',

  'designer.help.links.github': 'CompileFlow GitHub 仓库',

  'designer.help.links.githubDesc': '— 查看源代码和文档',

  'designer.help.links.docs': 'CompileFlow 中文文档',

  'designer.help.links.docsDesc': '— 使用指南与参考',

  'designer.help.links.nodeSupport': '节点支持列表',

  'designer.help.links.nodeSupportDesc': '— TBBPM 与 BPMN 执行支持',

  'designer.help.links.issues': '问题反馈',

  'designer.help.links.issuesDesc': '— 报告 Bug 或提出建议',

  // 工作台消息

  'workspace.exportSuccess': '导出成功',

  'workspace.exportFailed': '导出失败',

  'workspace.importSummary':
    '导入完成：成功 {{success}} 项，跳过 {{skipped}} 项，失败 {{failed}} 项。',

  'workspace.importFailed': '导入失败，请检查文件格式',
  'designer.validation.property.wait.deadline.invalid': '等待期限必须互斥且有效，时间精确到整毫秒',
  'designer.validation.property.wait.outcome.invalid':
    '等待结果须写入已声明且类型严格为 WaitOutcome 的流程变量',
  'designer.validation.property.bpmn.gateway.directionMismatch':
    '网关方向 {{direction}} 与连线推导出的方向 {{actual}} 不一致',
} as const

export default zhAuthoring
