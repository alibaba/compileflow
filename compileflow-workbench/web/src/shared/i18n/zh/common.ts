declare const __COMPILEFLOW_STANDALONE__: boolean

const zhCommon = {
  // Standalone-only text is not needed in the connected production bundle.
  ...(typeof __COMPILEFLOW_STANDALONE__ !== 'boolean' || __COMPILEFLOW_STANDALONE__
    ? {
        'standalone.exploreOperations': '体验运维',
        'standalone.execution': '即时执行',
        'standalone.runs': '持久化运行',
        'standalone.runsDesc': '查看等待中的任务，模拟回调与恢复。',
        'standalone.scenarios': '场景演练',
        'standalone.canary': '支付流程灰度发布',
        'standalone.canaryHint': '检查候选版本的健康状态，调整流量或中止灰度。',
        'standalone.agent': 'AI 研究简报跨日审批',
        'standalone.agentHint': '查看暂停的任务，模拟审批回调，追踪恢复后的执行。',
        'standalone.timeout': '订单审批超时重试',
        'standalone.timeoutHint': '模拟首次执行超时，在调用账本重试并核对日志。',
        'standalone.demoIntro': '发布流程版本，分配线上流量，追踪每一次执行。',
        'standalone.sandbox': '运维沙盒',
        'standalone.sandboxDetail': '模拟数据仅在当前页面有效，刷新后复原。',
        'standalone.reset': '重置演示',
        'standalone.resetConfirm': '恢复初始模拟数据？',
        'standalone.resetDetail': '本次演示的所有运维更改将丢失。设计工作空间里的草稿会保留。',
        'standalone.title': '设计与模拟 Java 流程',
        'standalone.subtitle':
          '以 BPMN 或 TBBPM 定义业务任务与控制流。在浏览器中设计、校验并模拟支持的流程路径，无需部署 Server。',
        'standalone.features': '从示例到流程定义',
        'standalone.featuresDesc':
          '无需连接 Server，即可阅读真实定义、验证建模方式，并将可复用的流程草稿保存在浏览器。',
        'standalone.buildDescription':
          '在可视化画布与 XML 之间切换，校验流程定义，模拟受支持的执行路径。',
        'standalone.workbenchMode': '工作台模式',
        'standalone.localData': '设计草稿保存在当前浏览器，请定期导出备份。运维沙盒使用模拟数据。',
        'standalone.javaTab': '本地 Java',
        'standalone.designerJava.title': '用本地 Java 运行当前流程',
        'standalone.designerJava.valid': '设计器校验通过',
        'standalone.designerJava.warnings': '设计器校验有 {{total}} 条警告',
        'standalone.designerJava.browser':
          '浏览器模拟不会执行 Java。下载当前画布的 XML，命令会使用上方的文档编码。',
        'standalone.designerJava.download': '下载当前 XML',
        'standalone.designerJava.downloadFailed': '未能发起下载，请允许浏览器下载文件后重试。',
        'standalone.designerJava.path':
          '请在下载目录核对文件名。名称或路径有变化时，两条命令都要修改。',
        'standalone.designerJava.runHint':
          '两项检查通过后再运行。流程动作使用本机 Java 进程的权限，请只运行可信流程。遇到等待节点时，命令会停止且不保存进度。',
        'standalone.designerJava.manualCopy': '当前页面无法使用剪贴板，请选中命令手动复制。',
        'standalone.designerJava.inputs': '输入参数（可选 JSON）',
        'standalone.designerJava.history':
          '留空使用默认值。剪贴板和终端历史可能保留命令，请勿输入敏感信息。',
        'standalone.designerJava.invalidInput':
          '请输入键名唯一的 JSON 对象，顶层只能使用上方列出的参数名。',
        'standalone.designerJava.diagnostic': '根据预检错误定位节点',
        'standalone.designerJava.diagnosticHint':
          '粘贴本次下载对应的 node=节点 ID 或预检失败行。这里只匹配节点 ID。',
        'standalone.designerJava.missingNode': '当前画布未找到对应节点，请核对节点 ID 和文件版本。',
        'standalone.designerJava.invalidCode':
          '流程编码应为 1 至 128 位，以英文字母或数字开头，仅含英文字母、数字、点、短横线或下划线。',
        'standalone.designerJava.invalidProcess': '请先修复流程错误，再生成 Java 命令。',
        'standalone.designerJava.validate': '查看校验结果',
        'standalone.designerJava.invalidXml': '无法生成当前画布的 XML，请先修复 XML 错误。',
        'standalone.designerJava.tooLarge': '当前 XML 的 UTF-8 大小超过 ./cf 的 4 MiB 上限。',
        'standalone.designerJava.pendingXml': '当前画布与 XML 草稿不同，请先应用或放弃 XML 修改。',
        'standalone.designerJava.pendingFields': '请先完成正在编辑的字段，再下载当前流程。',
        'standalone.designerJava.changed':
          '文档已变更或暂不可用，请处理冲突后重新打开“本地 Java”。',
        'standalone.javaGuide': 'Java 运行指南',
        'standalone.javaSource': '获取源码',
        'standalone.javaSetup':
          '安装完整的 JDK 17、21 或 25，在 CompileFlow 源码根目录（含 ./cf）打开 Bash。',
        'standalone.javaDownload':
          '点击上方的“下载”保存 XML。如果文件名或保存位置不同，请修改两条命令中的路径。',
        'standalone.javaCheck': '1. 预检流程',
        'standalone.javaTrust':
          '只预检可信流程。预检会检查依赖，不执行业务动作。确认终端显示 LINT PASS 和 RUNTIME_CHECK PASS。',
        'standalone.copyCheck': '复制预检命令',
        'standalone.javaRun': '2. 在本机运行',
        'standalone.javaRunHint':
          '两项检查通过后，用默认输入运行流程。流程动作会使用本机 Java 进程的权限。',
        'standalone.copyRun': '复制运行命令',
        'standalone.javaExpected': '预期输出',
        'standalone.javaNoReturns':
          '这个流程没有返回变量。要查看实际选择的分支，请打开“浏览器模拟”。',
        'standalone.javaSimulationLimit':
          '浏览器无法模拟并行分支。请在“本地 Java”中查看运行步骤和预期输出。',
        'standalone.simulationTitle': '浏览器模拟',
        'standalone.tryRouting': '体验浏览器模拟',
        'standalone.simulationDescription':
          '在设计器中打开调试。可以从默认值开始模拟，再更改初始变量，对照路径和输出。',
      }
    : {}),

  'common.loading': '加载中…',
  'common.skipToContent': '跳转到主要内容',

  'common.languageLoadFailed': '无法加载所选语言，已保留当前语言。',
  'common.retry': '重试',

  'common.back': '返回',

  'common.next': '下一步',

  'common.prev': '上一步',

  'common.previousPage': '上一页',

  'common.nextPage': '下一页',

  'common.confirm': '确认',

  'common.cancel': '取消',

  'common.save': '保存',

  'common.delete': '删除',

  'common.edit': '编辑',

  'common.view': '查看',

  'common.refresh': '刷新',

  'common.loadMore': '加载更多',

  'common.search': '搜索',

  'common.filter': '筛选',

  'filters.processType': '流程类型',

  'common.clear': '清除',

  'common.total': '共',

  'common.examples': '个示例',

  'common.getStarted': '开始使用',

  'common.open': '打开',

  'common.close': '关闭',

  'common.breadcrumb': '面包屑导航',

  'nav.home': '首页',

  'nav.learn': '学习',

  'nav.learn.examples': '示例库',

  'nav.learn.tutorials': '教程',

  'nav.workspace': '构建',

  'nav.workspace.designer': '流程设计器',

  'nav.workspace.editor': '代码编辑器',

  'nav.workspace.debugger': '调试器',

  'nav.ops': '运维',

  'nav.build': '构建',

  'nav.operate': '运维',

  'nav.ops.processes': '流程管理',

  'nav.ops.deployment': '部署',

  'nav.ops.monitoring': '监控',

  'nav.ops.logs': '日志',

  'nav.learn.exampleDetail': '示例详情',

  'nav.ops.deploymentDetail': '部署详情',

  // 页面标题（追加 “｜CompileFlow Workbench”）

  'pageTitle.home': '首页',
  'pageTitle.learnHome': '学习',

  'pageTitle.learn': '流程示例库',

  'pageTitle.build': '设计与编译',

  'pageTitle.build.workspace': '设计与编译',

  'pageTitle.operate': '发布与运维',

  'pageTitle.operate.processes': '流程管理',

  'pageTitle.operate.deployments': '部署',

  'pageTitle.operate.monitoring': '运行监控',

  'pageTitle.operate.logs': '执行日志',

  'pageTitle.settings': '设置',

  'pageTitle.learn.detail': '示例详情',

  'pageTitle.operate.deployWizard': '新建部署',

  'pageTitle.operate.deploymentDetail': '部署详情',

  'pageTitle.notFound': '页面不存在',

  'pageTitle.serverError': '服务器错误',

  // 应用壳层

  'navigation.main': '主导航',
  'studio.overview': '运行概览',
  'studio.workspaceTitle': '设计可编译的流程定义',
  'studio.localLibrary': '本地流程库',
  'studio.resume': '继续编辑',
  'studio.libraryPending': '正在读取本地流程库，或暂时无法访问。',
  'studio.workspaceEmpty': '创建 BPMN 或 TBBPM 定义，或从模板开始。草稿保存在当前浏览器。',
  'studio.runIdentityHelp': '运行身份与读取说明',
  'studio.execution': '执行与运行',
  'studio.runtime': '执行环境',
  'studio.local': '本地',
  'studio.process': 'Process',
  'studio.durable': 'Durable',
  'studio.unknown': '连接不可用',
  'studio.connecting': '连接中',
  'studio.preview': '预览环境',
  'studio.production': '执行主机',
  'studio.localDescription': '浏览器工作空间',
  'studio.connectionDescription': '读取执行能力',
  'studio.refreshConnection': '刷新连接信息',

  'navigation.mainMenu': '主菜单',

  'navigation.home': '返回首页',

  'navigation.workspace': '返回工作区',

  'navigation.website': '官网',

  'navigation.github': 'GitHub 仓库',

  'navigation.toggleToEnglish': '切换到英文',

  'navigation.toggleToChinese': '切换到中文',

  'navigation.openMenu': '打开导航菜单',

  'navigation.drawerTitle': 'CompileFlow 工作台',

  'navigation.expandSidebar': '展开侧边栏',

  'navigation.collapseSidebar': '收起侧边栏',

  'navigation.openSidebar': '打开当前模块导航',

  'navigation.closeSidebar': '关闭当前模块导航',

  'sidebar.exampleCategories': '示例分类',

  'sidebar.category.basics': '入门',

  'sidebar.category.business': '业务场景',

  'sidebar.category.advanced': '进阶',

  'sidebar.tutorials': '教程',

  // 应用菜单与设置

  'appMenu.label': '应用菜单',

  'appMenu.settings': '设置',

  'appMenu.documentation': '文档',

  'appMenu.language': '语言',

  'settings.title': '设置',

  'settings.subtitle': '管理语言与主题，查看工作台版本、构建模式和运行模式。',

  'settings.eyebrow': '偏好设置',

  'settings.preferences': '偏好设置',

  'settings.language': '语言',

  'settings.theme': '主题',

  'settings.theme.light': '浅色',

  'settings.theme.dark': '深色',

  'settings.build': '构建信息',

  'settings.operateMode': '运维模式',

  'settings.buildMode': '构建模式',

  'settings.appVersion': '应用版本',

  'settings.resources': '资源',

  // 首页

  'landing.title': '流程随业务而变',
  'landing.engineLabel': '高性能 Java 流程引擎',
  'landing.subtitle': '从实时交易到跨天运行的 AI Agent',
  'landing.openStudio': '开始设计',
  'landing.openLearn': '浏览示例',
  'landing.openOperate': '发布与运行',
  'landing.showcase': '流程预览',
  'landing.modelSwitch': '切换流程类型',
  'landing.viewSwitch': '切换预览方式',
  'landing.diagramView': '流程图',
  'landing.sourceView': 'XML 源码',
  'landing.parallel': '并行分支与汇聚',
  'landing.branch': '条件路由与分支选择',
  'landing.definitionPreview': '流程定义 · 非运行记录',
  'landing.bundledPreview': '服务器示例暂不可用，显示内置定义',
  'landing.inspectExample': '查看示例',
  'landing.inspectNodeHint': '点选节点查看连线',
  'landing.clearNode': '取消选中节点',
  'landing.pause': '暂停流向演示',
  'landing.animate': '播放流向演示',
  'landing.editExample': '编辑示例',
  'landing.editNode': '编辑此节点',
  'landing.incoming': '入边',
  'landing.outgoing': '出边',
  'landing.engineTitle': '核心能力',
  'landing.engineDescription': '从应用内调用到跨系统长流程',
  'landing.processTitle': '应用内执行',
  'landing.processDescription':
    '将流程编译为可复用的 Java 代码，直接在应用内执行，也可按需解释执行。',
  'landing.deployTitle': '独立发布',
  'landing.deployDescription': '流程版本独立于应用发布，支持灰度放量与版本回滚。',
  'landing.durableTitle': '持久化执行',
  'landing.durableDescription':
    '持久化保存执行进度。等待人工审批或 AI Agent 返回结果时，服务重启后仍可恢复执行。',
  'landing.localBoundary':
    '设计草稿保存在当前浏览器。运维沙盒使用模拟数据，真实发布与执行需连接 Workbench Server。',
  'landing.connectedBoundary':
    '当前为连接版。可用的执行、发布和运维操作取决于服务器配置与访问权限。',

  'home.eyebrow': '流程编排与执行',

  'home.title': '设计、执行和管理流程',

  'home.subtitle': '设计 BPMN 或 TBBPM 流程，发布版本并查看运行状态。',

  'home.start': '创建第一个流程',

  'home.docs': '浏览示例',

  'home.starterEyebrow': '入门示例',

  'home.starterTitle': '从一个流程开始',

  'home.starterDescription':
    '从问候流程入手，了解任务如何接收参数并返回结果。然后尝试条件分支和并行编排。',

  'home.starterAction': '编辑问候流程',

  'home.starterPreviewNote': '点选节点，看看问候语是怎么生成的。',
  'home.starterInput': '流程接收输入变量 name，默认值为 World。',
  'home.starterScript': '脚本把 “Hello, ” 和 name 拼成问候语，写入 message。',
  'home.starterOutput': '流程结束时返回 message。使用默认输入时，结果为 “Hello, World”。',

  'home.starterPreviewKind': '输入 / 输出映射',

  'home.status': '状态',

  'home.modules': '模块',

  'home.version': 'v{{version}} · {{status}}',

  'home.features': '更多示例与工具',

  // 功能模块

  'feature.learn.title': '执行语义与示例',

  'feature.learn.desc': '从变量映射、条件路由到并行分支，结合源码理解每个节点的执行语义。',

  'feature.learn.action': '浏览示例',

  'feature.workspace.title': '设计与构建',

  'feature.workspace.desc':
    '双向编辑画布与 XML，配置任务和变量，校验流程定义，并在启用预览执行时验证运行行为。',

  'feature.workspace.action': '打开工作区',

  'feature.ops.title': '发布与运行',

  'feature.ops.desc': '发布不可变版本，管理 Alias 与灰度路由，按主机能力查看调用记录或持久化运行。',

  'feature.ops.action': '打开运行控制台',

  // 示例列表

  'theme.light': '切换到浅色模式',

  'theme.dark': '切换到深色模式',

  // 流程类型

  'error.loadFailed': '加载失败',

  'error.exampleNotFound': '找不到此示例',

  'error.networkError': '无法加载示例，请重试。',

  'error.deleteFailed': '删除失败',

  'error.duplicateFailed': '复制失败',

  'error.deployFailed': '部署失败',

  'error.rollbackFailed': '回滚失败',

  'error.abortFailed': '中止失败',

  'error.requestFailed': '请求失败',

  'error.requestTimeout': '请求超时。重试前请先确认相关变更是否已生效。',

  'error.networkConnection': '连接失败。重试前请检查网络，并确认相关变更是否已生效。',

  'error.unknown': '未知错误',

  'error.operationFailed': '操作失败',

  'error.pageRenderTitle': '无法显示此页面',

  'error.pageRenderDescription': '刷新页面后重试。',

  'error.application': '页面发生错误。请刷新后重试。',

  'errorBoundary.title': '页面无法显示',

  'errorBoundary.description': '重试或返回首页。',

  'errorBoundary.routeLoadDescription':
    '页面资源加载失败。请检查网络后重试。如果仍然失败，可以刷新当前页面。刷新可能丢失未保存的更改。',

  'errorBoundary.reloadPage': '刷新当前页面',

  'errorBoundary.retry': '重试',

  'errorBoundary.home': '返回首页',

  'errorBoundary.details': '错误详情（仅开发环境）',

  'errorBoundary.errorLabel': '错误：',

  'errorBoundary.componentStackLabel': '组件调用栈：',

  // 空状态

  'empty.search.title': '未找到相关内容',

  'empty.search.description': '试试其他关键词或清除筛选条件。',

  'empty.data.title': '暂无内容',

  'empty.data.description': '创建第一个流程后即可开始使用。',

  'empty.error.title': '加载失败',

  'empty.error.description': '请稍后重试。',

  // Mock 模式

  'mockBanner.message': '演示模式 · 当前显示模拟数据，不代表引擎实际输出。',
  'mockBanner.connection': '连接说明',
  'mockBanner.prefix': '设置',

  'mockBanner.suffix': '，然后重新构建或启动 Web 应用，并通过同源网关连接后端服务。',

  'mockBanner.dismiss': '关闭提示',

  // 状态页

  'notFound.message': '找不到此页面。',

  'notFound.home': '返回首页',

  'serverError.message': '服务器发生错误。',

  'serverError.reload': '刷新页面',

  'serverError.home': '返回首页',

  // Operate模块 - 流程管理

  'common.actions': '操作',

  'common.detail': '查看详情',

  'common.totalItems': '共 {{total}} 条',

  'common.yes': '是',

  'common.no': '否',

  'common.previous': '上一步',

  'common.duplicate': '复制',

  'common.more': '更多',

  // 筛选器

  'error.exportFailed': '导出失败',

  'feedback.helpfulQuestion': '这个示例有帮助吗？',

  'feedback.helpful': '有帮助',

  'feedback.notHelpful': '没有帮助',

  'feedback.likeSuccess': '已标记为有帮助',

  'feedback.likeCancelled': '已取消“有帮助”反馈',

  'feedback.dislikeSuccess': '已标记为没有帮助',

  'feedback.dislikeCancelled': '已取消“没有帮助”反馈',

  'common.download': '下载',

  // 页脚

  'footer.copyright': 'Copyright 2026 Alibaba CompileFlow contributors.',

  'footer.subtitle': 'CompileFlow 的可视化设计与运行工具。',

  // 工作台

  'search.trigger': '搜索…',

  'search.placeholder': '搜索示例和本地流程…',

  'search.inputLabel': '搜索示例和本地流程',

  'search.dialogTitle': '全局搜索',

  'search.enterHint': '按 Enter 搜索',
  'search.loading': '正在打开搜索…',
  'search.indexing': '正在读取示例和流程…',
  'search.sourcesUnavailable': '部分搜索结果未能加载，请重试。',

  'search.matchedExamples': '匹配的示例',

  'search.matchedProcesses': '匹配的本地流程',

  'search.noMatch': '没有匹配结果。也可直接打开下方页面。',

  'search.quickNav': '快速导航',

  'search.submit': '搜索',

  'search.close': '关闭',

  'search.openShortcut': '打开全局搜索（Ctrl+K 或 ⌘K）',

  'search.quickLink.examplesDesc': '浏览流程示例',

  'search.quickLink.processesDesc': '管理流程定义',

  'search.quickLink.monitoringDesc': '查看运行指标',

  'search.quickLink.logsDesc': '搜索执行日志',
  'search.quickLink.executionDesc': '查看或执行已发布流程',

  // 流程管理提示
} as const

export default zhCommon
