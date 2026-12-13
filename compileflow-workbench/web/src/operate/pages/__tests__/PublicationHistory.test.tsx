import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { App } from 'antd'
import { createMemoryRouter, RouterProvider } from 'react-router-dom'
import { beforeEach, expect, it, vi } from 'vitest'

import { listMockProcessVersions } from '@/shared/api/mockProcessData'
import i18n from '@/shared/i18n'
import {
  createOperateDeployWizardPath,
  createOperateProcessPath,
  ROUTES,
} from '@/shared/navigation/routes'
import { renderWithAntd } from '@/test/renderWithAntd'

import DeploymentDetail from '../DeploymentDetail'
import DeploymentWizard from '../DeploymentWizard'
import ProcessManagement from '../ProcessManagement'

vi.mock('@/shared/config/buildConfig', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/shared/config/buildConfig')>()),
  isStandaloneMode: () => true,
  isOperateMockMode: () => true,
}))
vi.mock('@/shared/api/client', () => ({ default: {} }))

beforeEach(async () => {
  await i18n.changeLanguage('en')
})

function renderRoute(initial: string) {
  const router = createMemoryRouter(
    [
      { path: ROUTES.OPERATE_DEPLOYMENTS + '/:id', element: <DeploymentDetail /> },
      { path: ROUTES.OPERATE_EXECUTIONS, element: <div /> },
      { path: ROUTES.OPERATE_PROCESSES, element: <ProcessManagement /> },
      { path: ROUTES.OPERATE_DEPLOY_WIZARD, element: <DeploymentWizard /> },
    ],
    { initialEntries: [initial] }
  )
  renderWithAntd(
    <App>
      <RouterProvider router={router} />
    </App>
  )
  return router
}

it('publishes an unpublished process and carries the exact snapshot to the deployment wizard', async () => {
  const processCode = 'product-launch-bpmn'
  const router = renderRoute(createOperateProcessPath(processCode))
  fireEvent.click(
    await screen.findByRole('button', { name: i18n.t('process.history') + ' · ' + processCode })
  )
  const first = within(await screen.findByRole('dialog'))
  expect(first.getByText(i18n.t('process.publishFirst'))).toBeInTheDocument()
  fireEvent.click(first.getByRole('button', { name: i18n.t('process.publishDraft') }))
  const xml = await screen.findByText(/<bpmn:definitions/)
  expect(xml.textContent).toContain(processCode)
  const version = listMockProcessVersions(processCode).data[0].version
  fireEvent.click(
    within(screen.getByRole('dialog')).getByRole('button', { name: i18n.t('deployment.deploy') })
  )
  await waitFor(() => expect(router.state.location.search).toContain('version=' + version))
  await waitFor(() =>
    expect(screen.getByRole('button', { name: i18n.t('common.next') })).toBeEnabled()
  )
  expect(screen.getByText(version)).toBeInTheDocument()
})

it('blocks replacing an active canary but allows another alias', async () => {
  renderRoute(
    createOperateDeployWizardPath({ processCode: 'payment-process-tbbpm', version: '2.0.0' })
  )
  const next = () => screen.getByRole('button', { name: i18n.t('common.next') })
  await waitFor(() => expect(next()).toBeEnabled())
  fireEvent.click(next())
  const alias = await screen.findByRole('combobox', { name: i18n.t('deployment.alias') })
  fireEvent.change(alias, { target: { value: 'production' } })
  expect(await screen.findByText(i18n.t('deployment.activeCanary'))).toBeInTheDocument()
  expect(next()).toBeDisabled()
  fireEvent.change(alias, { target: { value: 'staging' } })
  await waitFor(() => expect(next()).toBeEnabled())
})

it('starts a fresh wizard when a same-page link changes process or version', async () => {
  const processCode = 'order-approval-bpmn'
  const router = renderRoute(createOperateDeployWizardPath({ processCode, version: '1.2.0' }))
  const next = () => screen.getByRole('button', { name: i18n.t('common.next') })
  await waitFor(() => expect(next()).toBeEnabled())
  fireEvent.click(next())
  const alias = await screen.findByRole('combobox', { name: i18n.t('deployment.alias') })
  fireEvent.change(alias, { target: { value: 'staging' } })
  await waitFor(() => expect(next()).toBeEnabled())
  fireEvent.click(next())
  expect(await screen.findByRole('button', { name: i18n.t('deployment.deploy') })).toBeEnabled()
  await act(() => router.navigate(createOperateDeployWizardPath({ processCode, version: '1.3.0' })))
  expect(await screen.findByText('1.3.0')).toBeInTheDocument()
  expect(next()).toBeEnabled()
  fireEvent.click(next())
  expect(await screen.findByRole('combobox', { name: i18n.t('deployment.alias') })).toHaveValue('')
  await act(() =>
    router.navigate(
      createOperateDeployWizardPath({ processCode: 'payment-process-tbbpm', version: '2.0.1' })
    )
  )
  expect(await screen.findByText('2.0.1')).toBeInTheDocument()
  expect(screen.queryByText('1.3.0')).not.toBeInTheDocument()
})

it.each([
  ['executions.byAlias', 'alias', 'production'],
  ['executions.byVersion', 'version', '2.0.1'],
])(
  'opens only the chosen execution target from a live canary using %s',
  async (label, key, value) => {
    const router = renderRoute(ROUTES.OPERATE_DEPLOYMENTS + '/deploy-002')
    const byAlias = await screen.findByRole('button', { name: i18n.t('executions.byAlias') })
    expect(byAlias).toHaveClass('ant-btn-primary')
    fireEvent.click(screen.getByRole('button', { name: i18n.t(label) }))
    await waitFor(() => expect(router.state.location.pathname).toBe(ROUTES.OPERATE_EXECUTIONS))
    expect(Object.fromEntries(new URLSearchParams(router.state.location.search))).toEqual({
      processCode: 'payment-process-tbbpm',
      [key]: value,
    })
  }
)
