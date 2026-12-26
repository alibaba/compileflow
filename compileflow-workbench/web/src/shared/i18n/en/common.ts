declare const __COMPILEFLOW_STANDALONE__: boolean

const enCommon = {
  // Standalone-only text is not needed in the connected production bundle.
  ...(typeof __COMPILEFLOW_STANDALONE__ !== 'boolean' || __COMPILEFLOW_STANDALONE__
    ? {
        'standalone.exploreOperations': 'Explore operations',
        'standalone.execution': 'Process executions',
        'standalone.runs': 'Durable runs',
        'standalone.runsDesc': 'Inspect pending work, simulate callbacks, and resume runs.',
        'standalone.scenarios': 'Guided scenarios',
        'standalone.canary': 'Roll out a payment update',
        'standalone.canaryHint':
          'Check candidate health, change the traffic split or abort the canary.',
        'standalone.agent': 'Resume an AI research workflow',
        'standalone.agentHint':
          'Inspect a paused run, simulate approval and follow the resumed work.',
        'standalone.timeout': 'Retry a timed-out order',
        'standalone.timeoutHint': 'Simulate a timeout, retry in the ledger and verify the logs.',
        'standalone.demoIntro':
          'Publish workflow versions, split traffic and trace each execution.',
        'standalone.sandbox': 'Operations sandbox',
        'standalone.sandboxDetail': 'Simulated data resets on reload.',
        'standalone.reset': 'Reset demo',
        'standalone.resetConfirm': 'Restore the sample data?',
        'standalone.resetDetail':
          'This clears changes in the sandbox. Saved workspace drafts are kept.',
        'standalone.title': 'Design and simulate Java workflows',
        'standalone.subtitle':
          'Define business tasks and control flow in BPMN or TBBPM. Design, validate, and simulate supported paths in your browser without deploying a Server.',
        'standalone.features': 'From examples to definitions',
        'standalone.featuresDesc':
          'Read real workflow definitions, explore modeling patterns, and keep reusable drafts in your browser without a Server.',
        'standalone.buildDescription':
          'Work with a visual canvas and XML, validate definitions, and simulate supported execution paths.',
        'standalone.workbenchMode': 'Workbench mode',
        'standalone.localData':
          'Drafts are saved in this browser. Export backups regularly. Operations use simulated data.',
        'standalone.simulationTitle': 'Browser simulation',
        'standalone.tryRouting': 'Try browser simulation',
        'standalone.simulationDescription':
          'Open the example in the designer and select Debug. Browser simulation does not execute mapped scripts or parallel branches. Try BPMN Branch Selection for a complete local walkthrough.',
      }
    : {}),

  'common.loading': 'Loading…',
  'common.skipToContent': 'Skip to main content',

  'common.languageLoadFailed':
    'Could not load the selected language. Your current language is unchanged.',
  'common.retry': 'Retry',

  'common.back': 'Back',

  'common.next': 'Next',

  'common.prev': 'Previous',

  'common.previousPage': 'Previous page',

  'common.nextPage': 'Next page',

  'common.confirm': 'Confirm',

  'common.cancel': 'Cancel',

  'common.save': 'Save',

  'common.delete': 'Delete',

  'common.edit': 'Edit',

  'common.view': 'View',

  'common.refresh': 'Refresh',

  'common.loadMore': 'Load more',

  'common.search': 'Search',

  'common.filter': 'Filter',

  'filters.processType': 'Process type',

  'common.clear': 'Clear',

  'common.total': 'Total',

  'common.examples': 'examples',

  'common.getStarted': 'Get started',

  'common.open': 'Open',

  'common.close': 'Close',

  'common.breadcrumb': 'Breadcrumb',

  'nav.home': 'Home',

  'nav.learn': 'Learn',

  'nav.learn.examples': 'Examples',

  'nav.learn.tutorials': 'Tutorials',

  'nav.workspace': 'Build',

  'nav.workspace.designer': 'Designer',

  'nav.workspace.editor': 'Editor',

  'nav.workspace.debugger': 'Debugger',

  'nav.ops': 'Operate',

  'nav.build': 'Build',

  'nav.operate': 'Operate',

  'nav.ops.processes': 'Processes',

  'nav.ops.deployment': 'Deployments',

  'nav.ops.monitoring': 'Monitoring',

  'nav.ops.logs': 'Logs',

  'nav.learn.exampleDetail': 'Example',

  'nav.ops.deploymentDetail': 'Deployment',

  // Page titles (appended with " | CompileFlow Workbench")

  'pageTitle.home': 'Home',
  'pageTitle.learnHome': 'Learn',

  'pageTitle.learn': 'Process Examples',

  'pageTitle.build': 'Design & Compile',

  'pageTitle.build.workspace': 'Design & Compile',

  'pageTitle.operate': 'Deploy & Operate',

  'pageTitle.operate.processes': 'Processes',

  'pageTitle.operate.deployments': 'Deployments',

  'pageTitle.operate.monitoring': 'Runtime Monitoring',

  'pageTitle.operate.logs': 'Execution Logs',

  'pageTitle.settings': 'Settings',

  'pageTitle.learn.detail': 'Example details',

  'pageTitle.operate.deployWizard': 'New deployment',

  'pageTitle.operate.deploymentDetail': 'Deployment details',

  'pageTitle.notFound': 'Page not found',

  'pageTitle.serverError': 'Server error',

  // Application shell

  'navigation.main': 'Main navigation',
  'studio.overview': 'Overview',
  'studio.workspaceTitle': 'Design workflows for execution',
  'studio.localLibrary': 'Local workflow library',
  'studio.resume': 'Resume editing',
  'studio.libraryPending': 'Reading the local workflow library, or storage is unavailable.',
  'studio.workspaceEmpty':
    'Create a BPMN or TBBPM definition, or start from a template. Drafts stay in this browser.',
  'studio.runIdentityHelp': 'Run identity and read semantics',
  'studio.execution': 'Runs & execution',
  'studio.runtime': 'Execution environment',
  'studio.local': 'Local',
  'studio.process': 'Process',
  'studio.durable': 'Durable',
  'studio.unknown': 'Unavailable',
  'studio.connecting': 'Connecting',
  'studio.preview': 'Preview environment',
  'studio.production': 'Execution host',
  'studio.localDescription': 'Browser workspace',
  'studio.connectionDescription': 'Discovering server capabilities',
  'studio.refreshConnection': 'Refresh connection details',

  'navigation.mainMenu': 'Main menu',

  'navigation.home': 'Go home',

  'navigation.workspace': 'Back to workspace',

  'navigation.website': 'Website',

  'navigation.github': 'GitHub',

  'navigation.toggleToEnglish': 'Switch to English',

  'navigation.toggleToChinese': 'Switch to Chinese',

  'navigation.openMenu': 'Open menu',

  'navigation.drawerTitle': 'CompileFlow Workbench',

  'navigation.expandSidebar': 'Expand sidebar',

  'navigation.collapseSidebar': 'Collapse sidebar',

  'navigation.openSidebar': 'Open section navigation',

  'navigation.closeSidebar': 'Close section navigation',

  'sidebar.exampleCategories': 'Categories',

  'sidebar.category.basics': 'Getting started',

  'sidebar.category.business': 'Business scenarios',

  'sidebar.category.advanced': 'Advanced',

  'sidebar.tutorials': 'Tutorials',

  // Application menu and settings

  'appMenu.label': 'App menu',

  'appMenu.settings': 'Settings',

  'appMenu.documentation': 'Docs',

  'appMenu.language': 'Language',

  'settings.title': 'Settings',

  'settings.subtitle':
    'Manage language and theme preferences, and inspect the Workbench version, build mode, and runtime mode.',

  'settings.eyebrow': 'Preferences',

  'settings.preferences': 'Preferences',

  'settings.language': 'Language',

  'settings.theme': 'Theme',

  'settings.theme.light': 'Light',

  'settings.theme.dark': 'Dark',

  'settings.build': 'Build info',

  'settings.operateMode': 'Operate mode',

  'settings.buildMode': 'Build mode',

  'settings.appVersion': 'App version',

  'settings.resources': 'Resources',

  // Home Page

  'landing.title': 'Workflows that evolve with your business',
  'landing.engineLabel': 'High-performance Java workflow engine',
  'landing.subtitle': 'From real-time transactions to AI agents that run for days.',
  'landing.openStudio': 'Start designing',
  'landing.openLearn': 'Explore examples',
  'landing.openOperate': 'Releases & execution',
  'landing.showcase': 'Flow preview',
  'landing.modelSwitch': 'Choose a flow format',
  'landing.viewSwitch': 'Choose a preview view',
  'landing.diagramView': 'Diagram',
  'landing.sourceView': 'XML source',
  'landing.parallel': 'Parallel split and join',
  'landing.branch': 'Conditional routing',
  'landing.definitionPreview': 'Definition preview · not a run',
  'landing.bundledPreview': 'Server example unavailable · showing the built-in definition',
  'landing.inspectExample': 'Inspect example',
  'landing.inspectNodeHint': 'Select a node to inspect it',
  'landing.clearNode': 'Clear node selection',
  'landing.pause': 'Pause flow animation',
  'landing.animate': 'Play flow animation',
  'landing.editExample': 'Edit example',
  'landing.editNode': 'Edit this node',
  'landing.incoming': 'Incoming',
  'landing.outgoing': 'Outgoing',
  'landing.engineTitle': 'Engine capabilities',
  'landing.engineDescription': 'From in-process calls to long-running workflows across systems',
  'landing.processTitle': 'In-process execution',
  'landing.processDescription':
    'Compile workflows to reusable Java code or interpret them directly in your application.',
  'landing.deployTitle': 'Independent releases',
  'landing.deployDescription':
    'Release workflows independently of your application. Roll out changes gradually or revert to an earlier version.',
  'landing.durableTitle': 'Durable execution',
  'landing.durableDescription':
    'Persist progress while waiting for approval or an AI agent’s response. Resume after a restart.',
  'landing.localBoundary':
    'Drafts stay in this browser. Operations use simulated data. Connect to Workbench Server for live releases and execution.',
  'landing.connectedBoundary':
    'Connected mode. Available execution, release, and operational actions depend on server configuration and access permissions.',

  'home.eyebrow': 'Workflow orchestration',

  'home.title': 'Design, run, and manage workflows',

  'home.subtitle': 'Design BPMN or TBBPM workflows, release versions, and inspect execution.',

  'home.start': 'Create your first process',

  'home.docs': 'Explore examples',

  'home.starterEyebrow': 'Getting started',

  'home.starterTitle': 'Start with a workflow',

  'home.starterDescription':
    'Start with a greeting flow to see how a task receives input and returns a result. Then try conditional branches and parallel flows.',

  'home.starterAction': 'Edit greeting flow',

  'home.starterPreviewNote': 'Select a node to see how the greeting takes shape.',
  'home.starterInput': 'The workflow accepts a name. Its default value is World.',
  'home.starterScript': 'The script joins “Hello, ” and name, then writes the greeting to message.',
  'home.starterOutput':
    'The workflow returns message. With the default input, that’s “Hello, World”.',

  'home.starterPreviewKind': 'Input / output mapping',

  'home.status': 'Status',

  'home.modules': 'Modules',

  'home.version': 'v{{version}} · {{status}}',

  'home.features': 'Examples and tools',

  // Features

  'feature.learn.title': 'Execution patterns',

  'feature.learn.desc':
    'Read actual definitions to understand variable mappings, conditional routing, and parallel branches.',

  'feature.learn.action': 'Explore examples',

  'feature.workspace.title': 'Design and build',

  'feature.workspace.desc':
    'Edit the canvas and XML, configure tasks and variables, validate definitions, and verify behavior when preview execution is enabled.',

  'feature.workspace.action': 'Open workspace',

  'feature.ops.title': 'Release and operate',

  'feature.ops.desc':
    'Publish immutable versions, manage alias and canary routing, and inspect invocations or durable runs according to host capabilities.',

  'feature.ops.action': 'Open run console',

  // Example List

  'theme.light': 'Switch to light mode',

  'theme.dark': 'Switch to dark mode',

  // Process Types

  'error.loadFailed': 'Could not load',

  'error.exampleNotFound': 'Example not found',

  'error.networkError': 'Could not load examples. Try again.',

  'error.deleteFailed': 'Could not delete',

  'error.duplicateFailed': 'Could not duplicate',

  'error.deployFailed': 'Could not deploy',

  'error.rollbackFailed': 'Could not roll back',

  'error.abortFailed': 'Could not abort',

  'error.requestFailed': 'Request failed',

  'error.requestTimeout':
    'The request timed out. Check whether any changes took effect before retrying.',

  'error.networkConnection':
    'The connection failed. Check your connection and whether any changes took effect before retrying.',

  'error.unknown': 'Something went wrong',

  'error.operationFailed': 'Operation failed',

  'error.pageRenderTitle': 'This page could not be displayed',

  'error.pageRenderDescription': 'Refresh the page and try again.',

  'error.application': 'The application encountered an error. Refresh the page and try again.',

  'errorBoundary.title': 'Something went wrong',

  'errorBoundary.description': 'Try again, or go back home.',

  'errorBoundary.retry': 'Try again',

  'errorBoundary.home': 'Go home',

  'errorBoundary.details': 'Error details (dev only)',

  'errorBoundary.errorLabel': 'Error:',

  'errorBoundary.componentStackLabel': 'Component stack:',

  // Empty states

  'empty.search.title': 'No matches',

  'empty.search.description': 'Adjust or clear filters to see more.',

  'empty.data.title': 'No data yet',

  'empty.data.description': 'Create your first process to get started.',

  'empty.error.title': 'Could not load',

  'empty.error.description': 'Try again in a moment.',

  // Mock mode

  'mockBanner.prefix': 'Demo mode displays local sample data rather than engine output. Set',

  'mockBanner.suffix':
    'before building or starting the web app, and connect to a backend through the same-origin gateway.',

  'mockBanner.dismiss': 'Dismiss',

  // Status pages

  'notFound.message': 'The page you requested could not be found.',

  'notFound.home': 'Go home',

  'serverError.message': 'The server encountered an error.',

  'serverError.reload': 'Reload',

  'serverError.home': 'Go home',

  // Operate Module - Process Management

  'common.actions': 'Actions',

  'common.detail': 'View details',

  'common.totalItems': '{{total}} items',

  'common.yes': 'Yes',

  'common.no': 'No',

  'common.previous': 'Previous',

  'common.duplicate': 'Duplicate',

  'common.more': 'More',

  // Filters

  'error.exportFailed': 'Could not export',

  // Process extras

  'feedback.helpfulQuestion': 'Was this example helpful?',

  'feedback.quickActions': 'Actions',

  'feedback.helpful': 'Helpful',

  'feedback.notHelpful': 'Not helpful',

  'feedback.bookmark': 'Bookmark',

  'feedback.share': 'Share',

  'feedback.likeSuccess': 'Marked as helpful',

  'feedback.likeCancelled': 'Helpful vote removed',

  'feedback.dislikeSuccess': 'Marked as not helpful',

  'feedback.dislikeCancelled': 'Not-helpful vote removed',

  'feedback.bookmarkAdded': 'Bookmarked',

  'feedback.bookmarkRemoved': 'Bookmark removed',

  'feedback.linkCopied': 'Link copied',

  'feedback.copyFailed': 'Could not copy link',

  'feedback.shareSuccess': 'Shared',

  'common.download': 'Download',

  // Footer

  'footer.copyright': 'Copyright 2026 Alibaba CompileFlow contributors.',

  'footer.subtitle': 'Learn, design, publish, and operate processes with CompileFlow Workbench.',

  // Workspace Page

  'search.trigger': 'Search…',

  'search.placeholder': 'Search examples and local processes…',

  'search.inputLabel': 'Search examples and local processes',

  'search.dialogTitle': 'Global search',

  'search.enterHint': 'Press Enter',
  'search.loading': 'Opening global search…',
  'search.indexing': 'Building search index…',
  'search.sourcesUnavailable': 'Some search sources are temporarily unavailable. Try again later.',

  'search.matchedExamples': 'Examples',

  'search.matchedProcesses': 'Local processes',

  'search.noMatch': 'No matches. Try a quick link instead.',

  'search.quickNav': 'Quick links',

  'search.submit': 'Search',

  'search.close': 'Close',

  'search.openShortcut': 'Open global search (Ctrl+K or ⌘K)',

  'search.quickLink.examplesDesc': 'Browse process examples',

  'search.quickLink.processesDesc': 'Manage process definitions',

  'search.quickLink.monitoringDesc': 'Live runtime metrics',

  'search.quickLink.logsDesc': 'Search execution logs',
  'search.quickLink.executionDesc': 'Inspect or execute published workflows',

  // Workspace messages
} as const

export default enCommon
