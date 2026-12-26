import { createBrowserRouter, createHashRouter, type RouteObject } from 'react-router-dom'

import { lazyRoute } from '@/shared/components/lazyRoute'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { isSiteWorkbench } from '@/shared/config/siteEntry'
import { ROUTES } from '@/shared/navigation/routes'
import { SiteWorkspaceRedirect } from '@/shared/navigation/SiteWorkspaceRedirect'

import App from './App'

const ProductHome = lazyRoute(() => import('@/home/ProductHome'))
const LearnHome = lazyRoute(() => import('@/learn/pages/HomePage'))
const ExampleList = lazyRoute(() => import('@/learn/pages/ExampleList'))
const ExampleDetail = lazyRoute(() => import('@/learn/pages/ExampleDetail'))
const BuildWorkspace = lazyRoute(() => import('@/authoring/pages/Workspace'))
const UnifiedDesigner = lazyRoute(() => import('@/authoring/pages/UnifiedDesigner'))
const OperationsLayout = lazyRoute(() => import('@/operate/OperationsLayout'))
const OperateHome = lazyRoute(() => import('@/operate/pages/OperateHome'))
const ProcessManagement = lazyRoute(() => import('@/operate/pages/ProcessManagement'))
const ProcessExecutions = lazyRoute(() => import('@/operate/pages/ProcessExecutions'))
const DeploymentManagement = lazyRoute(() => import('@/operate/pages/DeploymentManagement'))
const DeploymentWizard = lazyRoute(() => import('@/operate/pages/DeploymentWizard'))
const Monitoring = lazyRoute(() => import('@/operate/pages/Monitoring'))
const DurableRuns = lazyRoute(() => import('@/operate/pages/DurableRuns'))
const Logs = lazyRoute(() => import('@/operate/pages/Logs'))
const DeploymentDetail = lazyRoute(() => import('@/operate/pages/DeploymentDetail'))
const Settings = lazyRoute(() => import('@/settings/pages/Settings'))

const NotFoundPage = lazyRoute(() => import('@/shared/pages/NotFoundPage'))
const ServerErrorPage = lazyRoute(() => import('@/shared/pages/ServerErrorPage'))

declare const __COMPILEFLOW_STANDALONE__: boolean

const standalone =
  typeof __COMPILEFLOW_STANDALONE__ === 'boolean' ? __COMPILEFLOW_STANDALONE__ : isStandaloneMode()

const operateRoutes: RouteObject[] = [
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

const routes: RouteObject[] = [
  {
    element: <App />,
    children: [
      {
        path: ROUTES.HOME,
        element: isSiteWorkbench() ? <SiteWorkspaceRedirect /> : <ProductHome />,
      },
      { path: ROUTES.LEARN, element: <LearnHome /> },
      { path: ROUTES.LEARN_EXAMPLES, element: <ExampleList /> },
      { path: ROUTES.LEARN_EXAMPLE_DETAIL, element: <ExampleDetail /> },
      { path: ROUTES.BUILD, element: <BuildWorkspace /> },
      {
        path: ROUTES.BUILD_DESIGNER,
        element: <UnifiedDesigner />,
      },
      { element: <OperationsLayout />, children: operateRoutes },
      { path: ROUTES.SETTINGS, element: <Settings /> },
      { path: ROUTES.SERVER_ERROR, element: <ServerErrorPage /> },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
]

export const router = standalone ? createHashRouter(routes) : createBrowserRouter(routes)
