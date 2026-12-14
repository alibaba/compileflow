import { matchesRoute, ROUTES } from '@/shared/navigation/routes'

export interface BreadcrumbItem {
  /** Translation key resolved when the breadcrumb is rendered. */
  labelKey: string
  path: string
}

type BreadcrumbTrail = BreadcrumbItem[]

const STATIC_TRAILS: Record<string, BreadcrumbTrail> = {
  [ROUTES.LEARN]: [{ labelKey: 'nav.learn', path: ROUTES.LEARN }],
  [ROUTES.LEARN_EXAMPLES]: [
    { labelKey: 'nav.learn', path: ROUTES.LEARN },
    { labelKey: 'nav.learn.examples', path: ROUTES.LEARN_EXAMPLES },
  ],
  [ROUTES.BUILD]: [{ labelKey: 'nav.workspace', path: ROUTES.BUILD }],
  [ROUTES.BUILD_DESIGNER]: [
    { labelKey: 'nav.workspace', path: ROUTES.BUILD },
    { labelKey: 'nav.workspace.designer', path: ROUTES.BUILD_DESIGNER },
  ],
  [ROUTES.OPERATE]: [{ labelKey: 'nav.ops', path: ROUTES.OPERATE }],
  [ROUTES.OPERATE_PROCESSES]: [
    { labelKey: 'nav.ops', path: ROUTES.OPERATE },
    { labelKey: 'nav.ops.processes', path: ROUTES.OPERATE_PROCESSES },
  ],
  [ROUTES.OPERATE_EXECUTIONS]: [
    { labelKey: 'nav.ops', path: ROUTES.OPERATE },
    { labelKey: 'executions.title', path: ROUTES.OPERATE_EXECUTIONS },
  ],
  [ROUTES.OPERATE_DEPLOYMENTS]: [
    { labelKey: 'nav.ops', path: ROUTES.OPERATE },
    { labelKey: 'nav.ops.deployment', path: ROUTES.OPERATE_DEPLOYMENTS },
  ],
  [ROUTES.OPERATE_DEPLOY_WIZARD]: [
    { labelKey: 'nav.ops', path: ROUTES.OPERATE },
    { labelKey: 'deployment.wizard.title', path: ROUTES.OPERATE_DEPLOY_WIZARD },
  ],
  [ROUTES.OPERATE_MONITORING]: [
    { labelKey: 'nav.ops', path: ROUTES.OPERATE },
    { labelKey: 'nav.ops.monitoring', path: ROUTES.OPERATE_MONITORING },
  ],
  [ROUTES.OPERATE_DURABLE_RUNS]: [
    { labelKey: 'nav.ops', path: ROUTES.OPERATE },
    { labelKey: 'durable.title', path: ROUTES.OPERATE_DURABLE_RUNS },
  ],
  [ROUTES.OPERATE_LOGS]: [
    { labelKey: 'nav.ops', path: ROUTES.OPERATE },
    { labelKey: 'nav.ops.logs', path: ROUTES.OPERATE_LOGS },
  ],
  [ROUTES.SETTINGS]: [{ labelKey: 'settings.title', path: ROUTES.SETTINGS }],
}

export function getBreadcrumbsForPath(pathname: string): BreadcrumbTrail {
  if (matchesRoute(pathname, ROUTES.LEARN_EXAMPLE_DETAIL)) {
    return [
      { labelKey: 'nav.learn', path: ROUTES.LEARN },
      { labelKey: 'nav.learn.examples', path: ROUTES.LEARN_EXAMPLES },
      { labelKey: 'nav.learn.exampleDetail', path: pathname },
    ]
  }

  if (matchesRoute(pathname, ROUTES.OPERATE_DEPLOYMENT_DETAIL)) {
    return [
      { labelKey: 'nav.ops', path: ROUTES.OPERATE },
      { labelKey: 'nav.ops.deployment', path: ROUTES.OPERATE_DEPLOYMENTS },
      { labelKey: 'nav.ops.deploymentDetail', path: pathname },
    ]
  }

  const route = Object.keys(STATIC_TRAILS).find((pattern) => matchesRoute(pathname, pattern))
  return route ? STATIC_TRAILS[route] : []
}
