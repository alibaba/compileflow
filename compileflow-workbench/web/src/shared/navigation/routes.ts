import { matchPath } from 'react-router-dom'

export const ROUTES = {
  HOME: '/',
  LEARN: '/learn',
  LEARN_EXAMPLES: '/learn/examples',
  LEARN_EXAMPLE_DETAIL: '/learn/examples/:id',
  BUILD: '/build',
  BUILD_DESIGNER: '/build/designer',
  OPERATE: '/operate',
  OPERATE_PROCESSES: '/operate/processes',
  OPERATE_EXECUTIONS: '/operate/executions',
  OPERATE_DEPLOYMENTS: '/operate/deployments',
  OPERATE_DEPLOYMENT_DETAIL: '/operate/deployments/:id',
  OPERATE_DEPLOY_WIZARD: '/operate/deploy-wizard',
  OPERATE_MONITORING: '/operate/monitoring',
  OPERATE_DURABLE_RUNS: '/operate/durable-runs',
  OPERATE_LOGS: '/operate/logs',
  SETTINGS: '/settings',
  SERVER_ERROR: '/500',
} as const

/** Use the same matching rules as the router, including trailing slashes and case. */
export function matchesRoute(pathname: string, pattern: string): boolean {
  return matchPath(pattern, pathname) !== null
}

export function isRouteWithin(pathname: string, root: string): boolean {
  return matchPath({ path: root, end: false }, pathname) !== null
}

// 'system' key covers the /settings route; uses a neutral color since settings is not a primary module.
export const MODULE_META = {
  learn: { labelKey: 'nav.learn', color: 'var(--color-learn)' },
  build: { labelKey: 'nav.workspace', color: 'var(--color-build)' },
  operate: { labelKey: 'nav.ops', color: 'var(--color-operate)' },
  system: { labelKey: 'settings.title', color: 'var(--color-text-secondary)' },
} as const

function appendQuery(path: string, params: Record<string, string | undefined>): string {
  const searchParams = new URLSearchParams()

  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== '') {
      searchParams.set(key, value)
    }
  })

  const query = searchParams.toString()
  return query ? `${path}?${query}` : path
}

export function createLearnExamplesPath(
  params: {
    bookmarked?: '1'
    category?: string
    level?: string
    modelType?: string
    search?: string
    sortBy?: string
  } = {}
): string {
  return appendQuery(ROUTES.LEARN_EXAMPLES, params)
}

export function createLearnExampleDetailPath(exampleId: string): string {
  return `${ROUTES.LEARN_EXAMPLES}/${encodeURIComponent(exampleId)}`
}

export function buildDeploymentDetailPath(id: string): string {
  return `${ROUTES.OPERATE_DEPLOYMENTS}/${encodeURIComponent(id)}`
}

export function createOperateProcessPath(processCode: string): string {
  return appendQuery(ROUTES.OPERATE_PROCESSES, { keyword: processCode })
}

export function createOperateDeployWizardPath(
  params: {
    processCode?: string
    version?: string
    source?: string
  } = {}
): string {
  return appendQuery(ROUTES.OPERATE_DEPLOY_WIZARD, params)
}

export const MONITORING_SECTIONS = {
  queues: 'monitoring-queues',
  invocations: 'monitoring-invocations',
  runtime: 'monitoring-runtime',
  trends: 'monitoring-trends',
} as const

export function createOperateMonitoringPath(section: keyof typeof MONITORING_SECTIONS): string {
  return `${ROUTES.OPERATE_MONITORING}#${MONITORING_SECTIONS[section]}`
}

export function createOperateExecutionPath(
  params: { processCode?: string; version?: string; alias?: string; invocationId?: string } = {}
): string {
  return appendQuery(ROUTES.OPERATE_EXECUTIONS, params)
}

export function createDurableRunPath(
  params: { runId?: string; code?: string; version?: string } = {}
): string {
  return appendQuery(ROUTES.OPERATE_DURABLE_RUNS, params)
}

export type DesignerRouteProcessType = 'bpmn' | 'tbbpm'
export type DesignerRouteSource =
  'new' | 'workspaceProcess' | 'template' | 'example' | 'operateProcessCode'

export function normalizeDesignerRouteProcessType(raw?: string | null): DesignerRouteProcessType {
  if (raw == null || raw.trim() === '') return 'tbbpm'
  const normalized = raw.trim().toLowerCase()
  if (normalized === 'bpmn' || normalized === 'tbbpm') return normalized
  throw new Error(`Unsupported designer process type: ${raw}`)
}

export function buildDesignerRoute(
  options: {
    modelType?: string | null
    processId?: string | null
    templateId?: string | null
    exampleId?: string | null
    processCode?: string | null
    source?: DesignerRouteSource | null
  } = {}
): string {
  const path = ROUTES.BUILD_DESIGNER
  const params = new URLSearchParams()
  params.set('modelType', normalizeDesignerRouteProcessType(options.modelType))
  if (options.processId) params.set('processId', options.processId)
  if (options.templateId) params.set('templateId', options.templateId)
  if (options.exampleId) params.set('exampleId', options.exampleId)
  if (options.processCode) params.set('processCode', options.processCode)
  if (options.source) params.set('source', options.source)
  return `${path}?${params.toString()}`
}
