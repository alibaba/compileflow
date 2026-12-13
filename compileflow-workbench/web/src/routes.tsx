import { lazy } from 'react'
import {
  createBrowserRouter,
  createHashRouter,
  type RouteObject,
  useSearchParams,
} from 'react-router-dom'

import { isStandaloneMode } from '@/shared/config/buildConfig'
import { ROUTES } from '@/shared/navigation/routes'

import App from './App'

const ProductHome = lazy(() => import('@/home/ProductHome'))
const LearnHome = lazy(() => import('@/learn/pages/HomePage'))
const ExampleList = lazy(() => import('@/learn/pages/ExampleList'))
const ExampleDetail = lazy(() => import('@/learn/pages/ExampleDetail'))
const BuildWorkspace = lazy(() => import('@/authoring/pages/Workspace'))
const UnifiedDesigner = lazy(() => import('@/authoring/pages/UnifiedDesigner'))
const OperateHome = /* @__PURE__ */ lazy(() => import('@/operate/pages/OperateHome'))
const ProcessManagement = /* @__PURE__ */ lazy(() => import('@/operate/pages/ProcessManagement'))
const ProcessExecutions = /* @__PURE__ */ lazy(() => import('@/operate/pages/ProcessExecutions'))
const DeploymentManagement = /* @__PURE__ */ lazy(
  () => import('@/operate/pages/DeploymentManagement')
)
const DeploymentWizard = /* @__PURE__ */ lazy(() => import('@/operate/pages/DeploymentWizard'))
const Monitoring = /* @__PURE__ */ lazy(() => import('@/operate/pages/Monitoring'))
const DurableRuns = /* @__PURE__ */ lazy(() => import('@/operate/pages/DurableRuns'))
const Logs = /* @__PURE__ */ lazy(() => import('@/operate/pages/Logs'))
const DeploymentDetail = /* @__PURE__ */ lazy(() => import('@/operate/pages/DeploymentDetail'))
const Settings = lazy(() => import('@/settings/pages/Settings'))

const NotFoundPage = lazy(() => import('@/shared/pages/NotFoundPage'))
const ServerErrorPage = lazy(() => import('@/shared/pages/ServerErrorPage'))

const ServerRequiredPage = /* @__PURE__ */ lazy(() => import('@/shared/pages/ServerRequiredPage'))

declare const __COMPILEFLOW_STANDALONE__: boolean

const standalone =
  typeof __COMPILEFLOW_STANDALONE__ === 'boolean' ? __COMPILEFLOW_STANDALONE__ : isStandaloneMode()

const operateRoutes: RouteObject[] = standalone
  ? [{ path: '/operate/*', element: <ServerRequiredPage /> }]
  : [
      { path: ROUTES.OPERATE, element: <OperateHome /> },
      { path: ROUTES.OPERATE_PROCESSES, element: <ProcessManagement /> },
      { path: ROUTES.OPERATE_EXECUTIONS, element: <ProcessExecutions /> },
      { path: ROUTES.OPERATE_DEPLOYMENTS, element: <DeploymentManagement /> },
      { path: ROUTES.OPERATE_DEPLOYMENT_DETAIL, element: <DeploymentDetail /> },
      { path: ROUTES.OPERATE_DEPLOY_WIZARD, element: <DeploymentWizard /> },
      { path: ROUTES.OPERATE_MONITORING, element: <Monitoring /> },
      { path: ROUTES.OPERATE_DURABLE_RUNS, element: <DurableRuns /> },
      { path: ROUTES.OPERATE_LOGS, element: <Logs /> },
    ]

function StandaloneDesignerRoute() {
  const [searchParams] = useSearchParams()
  if (searchParams.get('source') === 'operateProcessCode') {
    return <ServerRequiredPage />
  }
  return <UnifiedDesigner />
}

const routes: RouteObject[] = [
  {
    element: <App />,
    children: [
      {
        path: ROUTES.HOME,
        element: <ProductHome />,
      },
      { path: ROUTES.LEARN, element: <LearnHome /> },
      { path: ROUTES.LEARN_EXAMPLES, element: <ExampleList /> },
      { path: ROUTES.LEARN_EXAMPLE_DETAIL, element: <ExampleDetail /> },
      { path: ROUTES.BUILD, element: <BuildWorkspace /> },
      {
        path: ROUTES.BUILD_DESIGNER,
        element: standalone ? <StandaloneDesignerRoute /> : <UnifiedDesigner />,
      },
      ...operateRoutes,
      { path: ROUTES.SETTINGS, element: <Settings /> },
      { path: ROUTES.SERVER_ERROR, element: <ServerErrorPage /> },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
]

export const router = standalone ? createHashRouter(routes) : createBrowserRouter(routes)
