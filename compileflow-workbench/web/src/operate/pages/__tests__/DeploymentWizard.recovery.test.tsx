import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { ConfigProvider } from 'antd'
import type { MessageInstance } from 'antd/es/message/interface'
import { Activity } from 'react'
import { MemoryRouter, useLocation } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { createDeployment, getDeploymentRoute } from '@/operate/api/deployments'
import DeploymentWizard from '@/operate/pages/DeploymentWizard'
import {
  createMockProcess,
  deleteMockProcess,
  listMockProcesses,
  listMockPublishedProcesses,
  listMockProcessVersions,
  publishMockProcess,
} from '@/shared/api/mockProcessData'
import { listPublishedProcesses, listProcessVersions } from '@/shared/api/processes'
import i18n from '@/shared/i18n'

vi.mock('@/operate/api/deployments', () => ({
  createDeployment: vi.fn(),
  getDeploymentRoute: vi.fn(),
}))

vi.mock('@/shared/api/processes', () => ({
  listPublishedProcesses: vi.fn(),
  listProcessVersions: vi.fn(),
}))

const message = { error: vi.fn() } as unknown as MessageInstance

vi.mock('antd', async (importOriginal) => {
  const actual = await importOriginal<typeof import('antd')>()
  return {
    ...actual,
    App: {
      ...actual.App,
      useApp: () => ({ message }),
    },
  }
})

const processes = listMockProcesses({ page: 1, pageSize: 20 })
const catalog = {
  codes: processes.data.map((process) => process.code),
  hasMore: false,
  nextCursor: null,
}

function renderWizard(initialEntry = '/operate/deploy-wizard') {
  function LocationProbe() {
    const location = useLocation()
    return <output data-testid="location">{`${location.pathname}${location.search}`}</output>
  }

  return render(
    <ConfigProvider theme={{ token: { motion: false } }}>
      <MemoryRouter initialEntries={[initialEntry]}>
        <DeploymentWizard />
        <LocationProbe />
      </MemoryRouter>
    </ConfigProvider>
  )
}

function wizardButton(key: string) {
  return screen.getByRole('button', {
    name: new RegExp(i18n.t(key).split('').join('\\s*')),
  })
}

function deploymentProblem(status: number, code: string): Error {
  return Object.assign(new Error('Deployment request failed'), {
    isAxiosError: true,
    response: {
      status,
      data: {
        type: 'urn:compileflow:deployment',
        title: 'Deployment request failed',
        detail: 'Deployment state changed',
        code,
      },
    },
  })
}

async function reachDeploymentConfirmation(renderPage = renderWizard, waitForRoute = true) {
  const process = processes.data[0]
  vi.mocked(listPublishedProcesses).mockResolvedValue(catalog)
  vi.mocked(listProcessVersions).mockResolvedValue({
    data: [
      {
        processCode: process.code,
        version: 'v2',
        modelType: process.type,
        createdAt: '2026-09-07T00:00:00Z',
        publishedBy: 'tester',
      },
    ],
    hasMore: false,
    nextCursor: null,
  })
  const rendered = renderPage(`/operate/deploy-wizard?processCode=${process.code}`)
  await waitFor(() => expect(listProcessVersions).toHaveBeenCalled())
  const version = screen.getByRole('combobox', { name: i18n.t('deployment.version') })
  fireEvent.keyDown(version, { key: 'ArrowDown', keyCode: 40 })
  await screen.findByRole('option', { name: 'v2' })
  fireEvent.keyDown(version, { key: 'Enter', keyCode: 13 })
  await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
  fireEvent.click(wizardButton('common.next'))
  fireEvent.change(await screen.findByRole('combobox', { name: i18n.t('deployment.alias') }), {
    target: { value: 'production' },
  })
  await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
  fireEvent.click(wizardButton('common.next'))
  if (waitForRoute) await waitFor(() => expect(wizardButton('deployment.deploy')).toBeEnabled())
  else await screen.findByText(i18n.t('deployment.wizard.confirmTitle'))
  return rendered
}

const initialRoute = {
  processCode: processes.data[0].code,
  alias: 'production',
  stableVersion: 'v1',
  revision: '1',
  updatedBy: 'tester',
  updatedAt: 0,
}

describe('DeploymentWizard recovery', () => {
  beforeEach(() => {
    vi.resetAllMocks()
  })

  it('settles a route read completed while the confirmation view is hidden', async () => {
    let finishRoute!: (route: typeof initialRoute) => void
    const pendingRoute = new Promise<typeof initialRoute>((resolve) => {
      finishRoute = resolve
    })
    vi.mocked(getDeploymentRoute).mockReturnValue(pendingRoute)
    const page = (mode: 'visible' | 'hidden') => (
      <ConfigProvider theme={{ token: { motion: false } }}>
        <MemoryRouter
          initialEntries={[`/operate/deploy-wizard?processCode=${processes.data[0].code}`]}
        >
          <Activity mode={mode}>
            <DeploymentWizard />
          </Activity>
        </MemoryRouter>
      </ConfigProvider>
    )
    const { rerender } = await reachDeploymentConfirmation(() => render(page('visible')), false)
    await waitFor(() => expect(getDeploymentRoute).toHaveBeenCalledTimes(1))
    expect(wizardButton('deployment.deploy')).toBeDisabled()
    rerender(page('hidden'))
    await act(async () => {
      finishRoute(initialRoute)
      await pendingRoute
    })
    rerender(page('visible'))
    await waitFor(() => expect(wizardButton('deployment.deploy')).toBeEnabled())
    expect(
      screen.getByText(i18n.t('deployment.wizard.refreshedRouteRevision', { revision: '1' }))
    ).toBeVisible()
    expect(createDeployment).not.toHaveBeenCalled()
    expect(getDeploymentRoute).toHaveBeenCalledTimes(1)
  })

  it('shows the route baseline before submitting and uses that exact revision', async () => {
    vi.mocked(getDeploymentRoute).mockResolvedValue(initialRoute)
    vi.mocked(createDeployment).mockRejectedValue(new Error('response lost'))
    await reachDeploymentConfirmation()
    expect(getDeploymentRoute).toHaveBeenCalledTimes(1)
    expect(createDeployment).not.toHaveBeenCalled()
    expect(
      screen.getByText(i18n.t('deployment.wizard.refreshedRouteRevision', { revision: '1' }))
    ).toBeVisible()
    expect(screen.getByText('v1')).toBeVisible()
    expect(screen.getByText(i18n.t('deployment.wizard.targetStableVersion'))).toBeVisible()
    fireEvent.click(wizardButton('deployment.deploy'))
    await waitFor(() =>
      expect(createDeployment).toHaveBeenCalledWith(
        expect.objectContaining({ expectedRouteRevision: '1' })
      )
    )
    expect(getDeploymentRoute).toHaveBeenCalledTimes(1)
  })

  it('keeps deployment blocked until an initial route read can be reviewed', async () => {
    vi.mocked(getDeploymentRoute)
      .mockRejectedValueOnce(new Error('route offline'))
      .mockResolvedValue(initialRoute)
    const process = processes.data[0]
    vi.mocked(listPublishedProcesses).mockResolvedValue(catalog)
    vi.mocked(listProcessVersions).mockResolvedValue({
      data: [
        {
          processCode: process.code,
          version: 'v2',
          modelType: process.type,
          createdAt: '2026-09-07T00:00:00Z',
          publishedBy: 'tester',
        },
      ],
      hasMore: false,
      nextCursor: null,
    })
    renderWizard(`/operate/deploy-wizard?processCode=${process.code}`)
    const version = screen.getByRole('combobox', { name: i18n.t('deployment.version') })
    await waitFor(() => expect(listProcessVersions).toHaveBeenCalled())
    fireEvent.keyDown(version, { key: 'ArrowDown', keyCode: 40 })
    await screen.findByRole('option', { name: 'v2' })
    fireEvent.keyDown(version, { key: 'Enter', keyCode: 13 })
    await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
    fireEvent.click(wizardButton('common.next'))
    fireEvent.change(await screen.findByRole('combobox', { name: i18n.t('deployment.alias') }), {
      target: { value: 'production' },
    })
    await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
    fireEvent.click(wizardButton('common.next'))
    expect(await screen.findByText(i18n.t('deployment.wizard.initialRouteFailed'))).toBeVisible()
    expect(wizardButton('deployment.deploy')).toBeDisabled()
    expect(createDeployment).not.toHaveBeenCalled()
    fireEvent.click(wizardButton('deployment.wizard.reloadRoute'))
    await waitFor(() => expect(wizardButton('deployment.deploy')).toBeEnabled())
    expect(screen.getByText('v1')).toBeVisible()
    expect(createDeployment).not.toHaveBeenCalled()
  })

  it('loads and selects the 101st process and version using catalog cursors', async () => {
    const codes = Array.from(
      { length: 101 },
      (_, index) => `flow-${String(index).padStart(3, '0')}`
    )
    vi.mocked(listPublishedProcesses).mockImplementation(async (params) =>
      params?.cursor
        ? { codes: [codes[100]], hasMore: false, nextCursor: null }
        : params?.codePrefix
          ? { codes: [codes[100]], hasMore: false, nextCursor: null }
          : { codes: codes.slice(0, 100), hasMore: true, nextCursor: 'process-page-2' }
    )
    const versions = Array.from({ length: 101 }, (_, index) => ({
      processCode: codes[100],
      version: `v${String(index).padStart(3, '0')}`,
      modelType: 'TBBPM' as const,
      createdAt: '2026-09-07T00:00:00Z',
      publishedBy: 'tester',
    }))
    vi.mocked(listProcessVersions).mockImplementation(async (_code, params) =>
      params?.cursor
        ? { data: [versions[100]], hasMore: false, nextCursor: null }
        : { data: versions.slice(0, 100), hasMore: true, nextCursor: 'version-page-2' }
    )
    renderWizard()
    const process = screen.getByRole('combobox', {
      name: i18n.t('deployment.wizard.selectProcessLabel'),
    })
    await waitFor(() => expect(listPublishedProcesses).toHaveBeenCalled())
    fireEvent.mouseDown(process)
    fireEvent.click(await screen.findByRole('button', { name: i18n.t('executions.moreChoices') }))
    await waitFor(() =>
      expect(listPublishedProcesses).toHaveBeenCalledWith(
        expect.objectContaining({ cursor: 'process-page-2' })
      )
    )
    await waitFor(() =>
      expect(
        screen.queryByRole('button', { name: i18n.t('executions.moreChoices') })
      ).not.toBeInTheDocument()
    )
    fireEvent.keyDown(process, { key: 'ArrowUp', keyCode: 38 })
    await screen.findByRole('option', { name: codes[100] })
    fireEvent.keyDown(process, { key: 'Enter', keyCode: 13 })
    await waitFor(() =>
      expect(listProcessVersions).toHaveBeenCalledWith(codes[100], expect.any(Object))
    )
    const version = screen.getByRole('combobox', { name: i18n.t('deployment.version') })
    fireEvent.mouseDown(version)
    fireEvent.click(await screen.findByRole('button', { name: i18n.t('executions.moreChoices') }))
    await waitFor(() =>
      expect(listProcessVersions).toHaveBeenCalledWith(
        codes[100],
        expect.objectContaining({ cursor: 'version-page-2' })
      )
    )
    await waitFor(() =>
      expect(
        screen.queryByRole('button', { name: i18n.t('executions.moreChoices') })
      ).not.toBeInTheDocument()
    )
    fireEvent.keyDown(version, { key: 'ArrowUp', keyCode: 38 })
    await screen.findByRole('option', { name: 'v100' })
    fireEvent.keyDown(version, { key: 'Enter', keyCode: 13 })
    await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
  })

  it('keeps a visible version selectable during search and selected after results replace it', async () => {
    const process = processes.data[0]
    const published = {
      processCode: process.code,
      version: 'v1',
      modelType: process.type,
      createdAt: '2026-09-07T00:00:00Z',
      publishedBy: 'tester',
    }
    type VersionPage = Awaited<ReturnType<typeof listProcessVersions>>
    let finishSearch!: (page: VersionPage) => void
    const pendingSearch = new Promise<VersionPage>((resolve) => {
      finishSearch = resolve
    })
    vi.mocked(listPublishedProcesses).mockResolvedValue(catalog)
    vi.mocked(listProcessVersions).mockImplementation(async (_code, params) =>
      params?.versionPrefix === 'v2'
        ? pendingSearch
        : { data: [published], hasMore: true, nextCursor: 'initial-page-2' }
    )
    renderWizard(`/operate/deploy-wizard?processCode=${process.code}`)
    await waitFor(() => expect(listProcessVersions).toHaveBeenCalled())
    const selector = screen.getByRole('combobox', { name: i18n.t('deployment.version') })
    fireEvent.keyDown(selector, { key: 'ArrowDown', keyCode: 40 })
    const visibleOption = await screen.findByText('v1', {
      selector: '.ant-select-item-option-content',
    })
    await waitFor(() => expect(visibleOption).toBeVisible())
    expect(screen.getByRole('button', { name: i18n.t('executions.moreChoices') })).toBeVisible()

    fireEvent.change(selector, { target: { value: 'v2' } })
    expect(
      screen.queryByRole('button', { name: i18n.t('executions.moreChoices') })
    ).not.toBeInTheDocument()
    await waitFor(() =>
      expect(listProcessVersions).toHaveBeenCalledWith(
        process.code,
        expect.objectContaining({ versionPrefix: 'v2', cursor: undefined })
      )
    )
    expect(visibleOption).toBeVisible()
    fireEvent.click(visibleOption)
    await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())

    await act(async () => {
      finishSearch({
        data: [{ ...published, version: 'v2' }],
        hasMore: false,
        nextCursor: null,
      })
      await pendingSearch
    })
    expect(wizardButton('common.next')).toBeEnabled()
    expect(selector.closest('.ant-select')).toHaveTextContent('v1')
    fireEvent.keyDown(selector, { key: 'ArrowDown', keyCode: 40 })
    await waitFor(() =>
      expect(screen.getByText('v2', { selector: '.ant-select-item-option-content' })).toBeVisible()
    )
    expect(
      screen.queryByText('v1', { selector: '.ant-select-item-option-content' })
    ).not.toBeInTheDocument()
    fireEvent.keyDown(selector, { key: 'Escape', keyCode: 27 })
    fireEvent.click(wizardButton('common.next'))
    fireEvent.change(await screen.findByRole('combobox', { name: i18n.t('deployment.alias') }), {
      target: { value: 'production' },
    })
    await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
    fireEvent.click(wizardButton('common.next'))
    await waitFor(() => expect(wizardButton('deployment.deploy')).toBeEnabled())
    expect(
      screen.getByText(i18n.t('deployment.wizard.processType')).nextElementSibling
    ).toHaveTextContent(published.modelType)

    fireEvent.click(wizardButton('common.previous'))
    fireEvent.click(wizardButton('common.previous'))
    const restoredSelector = screen.getByRole('combobox', { name: i18n.t('deployment.version') })
    expect(restoredSelector.closest('.ant-select')).toHaveTextContent('v1')
    await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
    fireEvent.keyDown(restoredSelector, { key: 'ArrowDown', keyCode: 40 })
    expect(
      screen.queryByText('v1', { selector: '.ant-select-item-option-content' })
    ).not.toBeInTheDocument()
    fireEvent.keyDown(restoredSelector, { key: 'Escape', keyCode: 27 })
    fireEvent.click(wizardButton('common.next'))
    await screen.findByRole('combobox', { name: i18n.t('deployment.alias') })
    await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
    fireEvent.click(wizardButton('common.next'))
    await waitFor(() => expect(wizardButton('deployment.deploy')).toBeEnabled())
    expect(
      screen.getByText(i18n.t('deployment.wizard.processType')).nextElementSibling
    ).toHaveTextContent(published.modelType)
  })

  it('isolates selected metadata for the same version in another process and after reset', async () => {
    const first = processes.data[0]
    const second = processes.data[1]
    vi.mocked(listPublishedProcesses).mockResolvedValue(catalog)
    vi.mocked(listProcessVersions).mockImplementation(async (code) => ({
      data: [
        {
          processCode: code,
          version: 'v1',
          modelType: code === first.code ? 'TBBPM' : 'BPMN',
          createdAt: '2026-09-07T00:00:00Z',
          publishedBy: 'tester',
        },
      ],
      hasMore: false,
      nextCursor: null,
    }))
    vi.mocked(createDeployment).mockResolvedValue({
      id: 'selected-version-deployment',
      processCode: second.code,
      version: 'v1',
      alias: 'production',
      operation: 'deploy',
      status: 'completed',
      strategy: 'all_at_once',
      revision: '1',
      baseRouteRevision: '0',
      routeRevision: '1',
      createdAt: '2026-09-07T00:00:00Z',
      createdBy: 'tester',
    })
    renderWizard(`/operate/deploy-wizard?processCode=${first.code}`)
    const selectVersion = async () => {
      const input = screen.getByRole('combobox', { name: i18n.t('deployment.version') })
      fireEvent.keyDown(input, { key: 'ArrowDown', keyCode: 40 })
      const option = await screen.findByText('v1', { selector: '.ant-select-item-option-content' })
      await waitFor(() => expect(option).toBeVisible())
      fireEvent.click(option)
      await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
    }
    const confirmSelection = async (modelType: string) => {
      fireEvent.click(wizardButton('common.next'))
      fireEvent.change(await screen.findByRole('combobox', { name: i18n.t('deployment.alias') }), {
        target: { value: 'production' },
      })
      await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
      fireEvent.click(wizardButton('common.next'))
      await waitFor(() => expect(wizardButton('deployment.deploy')).toBeEnabled())
      expect(
        screen.getByText(i18n.t('deployment.wizard.processType')).nextElementSibling
      ).toHaveTextContent(modelType)
    }
    const selectProcess = async (code: string) => {
      fireEvent.keyDown(
        screen.getByRole('combobox', { name: i18n.t('deployment.wizard.selectProcessLabel') }),
        { key: 'ArrowDown', keyCode: 40 }
      )
      const option = await screen.findByText(code, { selector: '.ant-select-item-option-content' })
      await waitFor(() => expect(option).toBeVisible())
      fireEvent.click(option)
      await waitFor(() =>
        expect(listProcessVersions).toHaveBeenCalledWith(code, expect.any(Object))
      )
      expect(wizardButton('common.next')).toBeDisabled()
      expect(
        screen.getByRole('combobox', { name: i18n.t('deployment.version') }).closest('.ant-select')
      ).not.toHaveTextContent('v1')
    }

    await selectVersion()
    await confirmSelection('TBBPM')
    fireEvent.click(wizardButton('common.previous'))
    fireEvent.click(wizardButton('common.previous'))
    await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
    await selectProcess(second.code)
    await selectVersion()
    await confirmSelection('BPMN')
    fireEvent.click(wizardButton('deployment.deploy'))
    await waitFor(() => expect(wizardButton('deployment.wizard.continueDeploy')).toBeVisible())
    fireEvent.click(wizardButton('deployment.wizard.continueDeploy'))
    expect(wizardButton('common.next')).toBeDisabled()
    expect(screen.getByRole('combobox', { name: i18n.t('deployment.version') })).toBeDisabled()
    await selectProcess(first.code)
    await selectVersion()
    await confirmSelection('TBBPM')
  })

  it('uses only the searched cursor and retains it when a later page needs retry', async () => {
    const process = processes.data[0]
    const published = {
      processCode: process.code,
      version: 'v1',
      modelType: process.type,
      createdAt: '2026-09-07T00:00:00Z',
      publishedBy: 'tester',
    }
    type VersionPage = Awaited<ReturnType<typeof listProcessVersions>>
    let finishSearch!: (page: VersionPage) => void
    const pendingSearch = new Promise<VersionPage>((resolve) => {
      finishSearch = resolve
    })
    let pageAttempts = 0
    vi.mocked(listPublishedProcesses).mockResolvedValue(catalog)
    vi.mocked(listProcessVersions).mockImplementation(async (_code, params) => {
      if (!params?.versionPrefix) {
        return { data: [published], hasMore: true, nextCursor: 'initial-page-2' }
      }
      if (!params.cursor) return pendingSearch
      pageAttempts += 1
      if (pageAttempts === 1) throw new Error('page temporarily unavailable')
      return {
        data: [{ ...published, version: 'v2.1' }],
        hasMore: false,
        nextCursor: null,
      }
    })
    renderWizard(`/operate/deploy-wizard?processCode=${process.code}`)
    await waitFor(() => expect(listProcessVersions).toHaveBeenCalled())
    const selector = screen.getByRole('combobox', { name: i18n.t('deployment.version') })
    fireEvent.keyDown(selector, { key: 'ArrowDown', keyCode: 40 })
    await screen.findByText('v1', { selector: '.ant-select-item-option-content' })
    fireEvent.change(selector, { target: { value: 'v2' } })
    await waitFor(() =>
      expect(listProcessVersions).toHaveBeenCalledWith(
        process.code,
        expect.objectContaining({ versionPrefix: 'v2', cursor: undefined })
      )
    )
    expect(
      screen.queryByRole('button', { name: i18n.t('executions.moreChoices') })
    ).not.toBeInTheDocument()
    await act(async () => {
      finishSearch({
        data: [{ ...published, version: 'v2' }],
        hasMore: true,
        nextCursor: 'searched-page-2',
      })
      await pendingSearch
    })

    fireEvent.click(screen.getByRole('button', { name: i18n.t('executions.moreChoices') }))
    const failure = await screen.findByText(/加载失败/i)
    expect(screen.getByText('v2', { selector: '.ant-select-item-option-content' })).toBeVisible()
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/i }))
    await waitFor(() => expect(failure).not.toBeInTheDocument())
    const pageRequests = vi
      .mocked(listProcessVersions)
      .mock.calls.filter(([, params]) => params?.cursor)
    expect(pageRequests).toEqual([
      [process.code, { limit: 100, versionPrefix: 'v2', cursor: 'searched-page-2' }],
      [process.code, { limit: 100, versionPrefix: 'v2', cursor: 'searched-page-2' }],
    ])
    expect(screen.getByText('v2', { selector: '.ant-select-item-option-content' })).toBeVisible()
    expect(screen.getByText('v2.1', { selector: '.ant-select-item-option-content' })).toBeVisible()
  })

  it('isolates another process immediately and ignores the previous search response', async () => {
    const first = processes.data[0]
    const second = processes.data[1]
    const published = {
      processCode: first.code,
      version: 'first-version',
      modelType: first.type,
      createdAt: '2026-09-07T00:00:00Z',
      publishedBy: 'tester',
    }
    type VersionPage = Awaited<ReturnType<typeof listProcessVersions>>
    let finishFirst!: (page: VersionPage) => void
    let finishSecond!: (page: VersionPage) => void
    const firstSearch = new Promise<VersionPage>((resolve) => {
      finishFirst = resolve
    })
    const secondSearch = new Promise<VersionPage>((resolve) => {
      finishSecond = resolve
    })
    vi.mocked(listPublishedProcesses).mockResolvedValue(catalog)
    vi.mocked(listProcessVersions).mockImplementation(async (code, params) => {
      if (code === second.code) return secondSearch
      if (params?.versionPrefix) return firstSearch
      return { data: [published], hasMore: false, nextCursor: null }
    })
    renderWizard(`/operate/deploy-wizard?processCode=${first.code}`)
    await waitFor(() => expect(listProcessVersions).toHaveBeenCalled())
    const selector = screen.getByRole('combobox', { name: i18n.t('deployment.version') })
    fireEvent.keyDown(selector, { key: 'ArrowDown', keyCode: 40 })
    await screen.findByText('first-version', { selector: '.ant-select-item-option-content' })
    fireEvent.change(selector, { target: { value: 'pending' } })
    await waitFor(() =>
      expect(listProcessVersions).toHaveBeenCalledWith(
        first.code,
        expect.objectContaining({ versionPrefix: 'pending' })
      )
    )
    fireEvent.keyDown(
      screen.getByRole('combobox', { name: i18n.t('deployment.wizard.selectProcessLabel') }),
      { key: 'ArrowDown', keyCode: 40 }
    )
    const otherProcess = await screen.findByText(second.code, {
      selector: '.ant-select-item-option-content',
    })
    await waitFor(() => expect(otherProcess).toBeVisible())
    fireEvent.click(otherProcess)
    await waitFor(() =>
      expect(listProcessVersions).toHaveBeenCalledWith(second.code, expect.any(Object))
    )
    fireEvent.keyDown(selector, { key: 'ArrowDown', keyCode: 40 })
    expect(
      screen.queryByText('first-version', { selector: '.ant-select-item-option-content' })
    ).not.toBeInTheDocument()
    expect(wizardButton('common.next')).toBeDisabled()

    await act(async () => {
      finishFirst({ data: [published], hasMore: false, nextCursor: null })
      await firstSearch
    })
    expect(
      screen.queryByText('first-version', { selector: '.ant-select-item-option-content' })
    ).not.toBeInTheDocument()
    await act(async () => {
      finishSecond({
        data: [{ ...published, processCode: second.code, version: 'second-version' }],
        hasMore: false,
        nextCursor: null,
      })
      await secondSearch
    })
    expect(
      await screen.findByText('second-version', { selector: '.ant-select-item-option-content' })
    ).toBeVisible()
    expect(
      screen.queryByText('first-version', { selector: '.ant-select-item-option-content' })
    ).not.toBeInTheDocument()
  })

  it('submits the reviewed revision even when the route changes before confirmation', async () => {
    let authority = { ...initialRoute, revision: '9007199254740993' }
    vi.mocked(getDeploymentRoute).mockImplementation(async () => authority)
    vi.mocked(createDeployment).mockRejectedValue(deploymentProblem(409, 'CONCURRENT_MODIFICATION'))
    await reachDeploymentConfirmation()
    expect(screen.getByText('v1')).toBeVisible()
    expect(
      screen.getByText(
        i18n.t('deployment.wizard.refreshedRouteRevision', { revision: authority.revision })
      )
    ).toBeVisible()
    authority = { ...initialRoute, stableVersion: 'v3', revision: '9007199254740994' }
    fireEvent.click(wizardButton('deployment.deploy'))
    await screen.findByText(i18n.t('deployment.wizard.routeConflict'))
    expect(getDeploymentRoute).toHaveBeenCalledOnce()
    expect(createDeployment).toHaveBeenCalledWith(
      expect.objectContaining({
        expectedRouteRevision: '9007199254740993',
        version: 'v2',
      })
    )
  })

  it('blocks deployment until an initial route read succeeds and preserves retirement revisions', async () => {
    vi.mocked(getDeploymentRoute)
      .mockRejectedValueOnce(new Error('unavailable'))
      .mockResolvedValueOnce({ ...initialRoute, stableVersion: undefined, revision: '4' })
    vi.mocked(createDeployment).mockRejectedValue(deploymentProblem(409, 'CONCURRENT_MODIFICATION'))
    await reachDeploymentConfirmation(renderWizard, false)
    await screen.findByText(i18n.t('deployment.wizard.initialRouteFailed'))
    expect(wizardButton('deployment.deploy')).toBeDisabled()
    expect(createDeployment).not.toHaveBeenCalled()
    fireEvent.click(wizardButton('deployment.wizard.reloadRoute'))
    await screen.findByText(i18n.t('deployment.retiredAlias'))
    fireEvent.click(wizardButton('deployment.deploy'))
    await screen.findByText(i18n.t('deployment.wizard.routeConflict'))
    expect(createDeployment).toHaveBeenCalledWith(
      expect.objectContaining({ expectedRouteRevision: '4' })
    )
  })

  it('displays the active candidate and weight and refuses to replace it', async () => {
    vi.mocked(getDeploymentRoute).mockResolvedValue({
      ...initialRoute,
      candidateVersion: 'v4',
      candidateWeightBps: 1250,
    })
    await reachDeploymentConfirmation(renderWizard, false)
    await screen.findByText(i18n.t('deployment.activeCanary'))
    expect(screen.getByText('v4')).toBeVisible()
    expect(screen.getByText(/1250 bps/)).toBeVisible()
    expect(wizardButton('deployment.deploy')).toBeDisabled()
    expect(createDeployment).not.toHaveBeenCalled()
  })

  it('offers the same receipt when local preparation failed after a commit', async () => {
    vi.mocked(getDeploymentRoute).mockResolvedValue(initialRoute)
    vi.mocked(createDeployment).mockRejectedValue({
      isAxiosError: true,
      response: {
        status: 503,
        data: {
          title: 'Convergence',
          detail: 'Runtime not ready',
          code: 'CONVERGENCE_FAILED',
          commitOutcome: 'COMMITTED',
        },
      },
    })
    await reachDeploymentConfirmation()
    fireEvent.click(wizardButton('deployment.deploy'))
    await screen.findByText(i18n.t('deployment.commitPending'))
    expect(message.error).not.toHaveBeenCalled()
    fireEvent.click(wizardButton('deployment.wizard.retryReceipt'))
    await waitFor(() => expect(createDeployment).toHaveBeenCalledTimes(2))
    const [first, retry] = vi.mocked(createDeployment).mock.calls
    expect(retry).toEqual(first)
    expect(getDeploymentRoute).toHaveBeenCalledOnce()
  })

  it('advances only one step when Next is clicked twice during validation', async () => {
    const process = processes.data[0]
    vi.mocked(listPublishedProcesses).mockResolvedValue(catalog)
    vi.mocked(listProcessVersions).mockResolvedValue({
      data: [
        {
          processCode: process.code,
          version: 'v2',
          modelType: process.type,
          createdAt: '2026-09-07T00:00:00Z',
          publishedBy: 'tester',
        },
      ],
      hasMore: false,
      nextCursor: null,
    })
    renderWizard(`/operate/deploy-wizard?processCode=${process.code}`)
    await waitFor(() => expect(listProcessVersions).toHaveBeenCalled())
    const version = screen.getByRole('combobox', { name: i18n.t('deployment.version') })
    fireEvent.keyDown(version, { key: 'ArrowDown', keyCode: 40 })
    await screen.findByRole('option', { name: 'v2' })
    fireEvent.keyDown(version, { key: 'Enter', keyCode: 13 })
    const next = screen.getByRole('button', {
      name: new RegExp(i18n.t('common.next').split('').join('\\s*')),
    })
    await waitFor(() => expect(next).toBeEnabled())
    fireEvent.click(next)
    fireEvent.click(next)
    expect(await screen.findByRole('combobox', { name: i18n.t('deployment.alias') })).toBeVisible()
    expect(createDeployment).not.toHaveBeenCalled()
  })

  it.each(['retry', 'edit'] as const)(
    'preserves deployment intent identity for %s after an uncertain response',
    async (nextAction) => {
      const process = processes.data[0]
      vi.mocked(listPublishedProcesses).mockResolvedValue(catalog)
      vi.mocked(listProcessVersions).mockResolvedValue({
        data: [
          {
            processCode: process.code,
            version: 'v2',
            modelType: process.type,
            createdAt: '2026-09-07T00:00:00Z',
            publishedBy: 'tester',
          },
        ],
        hasMore: false,
        nextCursor: null,
      })
      const route = {
        processCode: process.code,
        alias: 'production',
        stableVersion: 'v1',
        revision: '1',
        updatedBy: 'tester',
        updatedAt: 0,
      }
      vi.mocked(getDeploymentRoute)
        .mockResolvedValueOnce(route)
        .mockResolvedValueOnce({ ...route, revision: '2' })
      vi.mocked(createDeployment).mockRejectedValue(new Error('response lost'))
      renderWizard(`/operate/deploy-wizard?processCode=${process.code}`)
      await waitFor(() => expect(listProcessVersions).toHaveBeenCalled())
      const versionInput = screen.getByRole('combobox', { name: i18n.t('deployment.version') })
      fireEvent.keyDown(versionInput, { key: 'ArrowDown', keyCode: 40 })
      await screen.findByRole('option', { name: 'v2' })
      fireEvent.keyDown(versionInput, { key: 'Enter', keyCode: 13 })
      const button = (key: string) =>
        screen.getByRole('button', { name: new RegExp(i18n.t(key).split('').join('\\s*')) })
      await waitFor(() => expect(button('common.next')).toBeEnabled())
      fireEvent.click(button('common.next'))
      fireEvent.change(await screen.findByRole('combobox', { name: i18n.t('deployment.alias') }), {
        target: { value: 'production' },
      })
      await waitFor(() => expect(button('common.next')).toBeEnabled())
      fireEvent.click(button('common.next'))
      await waitFor(() => expect(button('deployment.deploy')).toBeEnabled())
      fireEvent.click(button('deployment.deploy'))
      await waitFor(() => expect(message.error).toHaveBeenCalledTimes(1))
      if (nextAction === 'edit') {
        fireEvent.click(button('common.previous'))
        fireEvent.change(
          await screen.findByRole('combobox', { name: i18n.t('deployment.alias') }),
          { target: { value: 'staging' } }
        )
        await waitFor(() => expect(button('common.next')).toBeEnabled())
        fireEvent.click(button('common.next'))
        await waitFor(() => expect(button('deployment.deploy')).toBeEnabled())
      }
      fireEvent.click(button('deployment.deploy'))
      await waitFor(() => expect(createDeployment).toHaveBeenCalledTimes(2))
      const [first, second] = vi.mocked(createDeployment).mock.calls.map(([request]) => request)
      if (nextAction === 'retry') expect(second).toEqual(first)
      else {
        expect(second.alias).toBe('staging')
        expect(second.idempotencyKey).not.toBe(first.idempotencyKey)
      }
    }
  )

  it.each(['changed', 'absent'] as const)(
    'requires explicit route re-read after a definitive route conflict (%s)',
    async (routeState) => {
      const latest =
        routeState === 'changed'
          ? { ...initialRoute, stableVersion: 'v3', revision: '2' }
          : undefined
      vi.mocked(getDeploymentRoute)
        .mockResolvedValueOnce(initialRoute)
        .mockResolvedValueOnce(latest)
      vi.mocked(createDeployment).mockRejectedValue(
        deploymentProblem(409, 'CONCURRENT_MODIFICATION')
      )
      await reachDeploymentConfirmation()
      fireEvent.click(wizardButton('deployment.deploy'))
      await waitFor(() => expect(message.error).toHaveBeenCalledTimes(1))
      expect(message.error).toHaveBeenCalledWith(i18n.t('deployment.wizard.routeConflict'))
      expect(getDeploymentRoute).toHaveBeenCalledTimes(1)
      expect(createDeployment).toHaveBeenCalledTimes(1)

      // Returning through Review without changing fields must not silently rebase the intent.
      fireEvent.click(wizardButton('common.previous'))
      await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
      fireEvent.click(wizardButton('common.next'))
      await screen.findByText(i18n.t('deployment.wizard.confirmTitle'))
      const reload = wizardButton('deployment.wizard.reloadRoute')
      expect(wizardButton('deployment.deploy')).toBeDisabled()
      expect(getDeploymentRoute).toHaveBeenCalledTimes(1)
      fireEvent.click(reload)

      await screen.findByText(
        i18n.t('deployment.wizard.refreshedRouteRevision', { revision: latest?.revision ?? '0' })
      )
      if (latest) {
        expect(screen.getByText('v3')).toBeVisible()
        const candidates = screen.getAllByText(i18n.t('deployment.wizard.noCandidate'))
        expect(candidates).toHaveLength(2)
        for (const candidate of candidates) expect(candidate).toBeVisible()
      } else {
        expect(screen.getByText(i18n.t('deployment.wizard.routeAbsent'))).toBeVisible()
      }
      expect(getDeploymentRoute).toHaveBeenCalledTimes(2)
      expect(createDeployment).toHaveBeenCalledTimes(1)
      expect(wizardButton('deployment.deploy')).toBeEnabled()

      fireEvent.click(wizardButton('deployment.deploy'))
      await waitFor(() => expect(createDeployment).toHaveBeenCalledTimes(2))
      const [first, second] = vi.mocked(createDeployment).mock.calls.map(([request]) => request)
      expect(second).toEqual({
        ...first,
        expectedRouteRevision: latest?.revision ?? '0',
        idempotencyKey: expect.any(String),
      })
      expect(second.idempotencyKey).not.toBe(first.idempotencyKey)
      expect(getDeploymentRoute).toHaveBeenCalledTimes(2)
    }
  )

  it('keeps a route conflict blocked when its explicit re-read fails', async () => {
    vi.mocked(getDeploymentRoute)
      .mockResolvedValueOnce(initialRoute)
      .mockRejectedValueOnce(new Error('Route lookup unavailable'))
      .mockResolvedValueOnce({ ...initialRoute, stableVersion: 'v3', revision: '2' })
    vi.mocked(createDeployment).mockRejectedValue(deploymentProblem(409, 'CONCURRENT_MODIFICATION'))
    await reachDeploymentConfirmation()
    fireEvent.click(wizardButton('deployment.deploy'))
    await waitFor(() => expect(message.error).toHaveBeenCalledTimes(1))
    fireEvent.click(wizardButton('deployment.wizard.reloadRoute'))
    await screen.findByText(i18n.t('deployment.wizard.routeReloadFailed'))
    expect(wizardButton('deployment.deploy')).toBeDisabled()
    expect(createDeployment).toHaveBeenCalledTimes(1)

    fireEvent.click(wizardButton('deployment.wizard.reloadRoute'))
    await screen.findByText(i18n.t('deployment.wizard.refreshedRouteRevision', { revision: '2' }))
    expect(createDeployment).toHaveBeenCalledTimes(1)
    fireEvent.click(wizardButton('deployment.deploy'))
    await waitFor(() => expect(createDeployment).toHaveBeenCalledTimes(2))
    const [first, second] = vi.mocked(createDeployment).mock.calls.map(([request]) => request)
    expect(second.expectedRouteRevision).toBe('2')
    expect(second.idempotencyKey).not.toBe(first.idempotencyKey)
  })

  it('keeps a refreshed intent after an uncertain submission without a not-submitted notice', async () => {
    vi.mocked(getDeploymentRoute)
      .mockResolvedValueOnce(initialRoute)
      .mockResolvedValueOnce({ ...initialRoute, stableVersion: 'v3', revision: '2' })
    vi.mocked(createDeployment)
      .mockRejectedValueOnce(deploymentProblem(409, 'CONCURRENT_MODIFICATION'))
      .mockRejectedValue(deploymentProblem(503, 'UNAVAILABLE'))
    await reachDeploymentConfirmation()
    fireEvent.click(wizardButton('deployment.deploy'))
    await waitFor(() => expect(message.error).toHaveBeenCalledTimes(1))
    fireEvent.click(wizardButton('deployment.wizard.reloadRoute'))
    await screen.findByText(i18n.t('deployment.wizard.refreshedRouteRevision', { revision: '2' }))
    expect(createDeployment).toHaveBeenCalledTimes(1)

    fireEvent.click(wizardButton('deployment.deploy'))
    await waitFor(() => expect(message.error).toHaveBeenCalledTimes(2))
    expect(
      screen.queryByText(i18n.t('deployment.wizard.reviewRefreshedRoute'))
    ).not.toBeInTheDocument()
    fireEvent.click(wizardButton('deployment.deploy'))
    await waitFor(() => expect(createDeployment).toHaveBeenCalledTimes(3))
    const [, second, third] = vi.mocked(createDeployment).mock.calls.map(([request]) => request)
    expect(third).toEqual(second)
    expect(getDeploymentRoute).toHaveBeenCalledTimes(2)
  })

  it.each([
    [409, 'IDEMPOTENCY_CONFLICT'],
    [412, 'PRECONDITION_FAILED'],
    [503, 'CONCURRENT_MODIFICATION'],
  ])('preserves the original intent for HTTP %s / %s', async (status, code) => {
    vi.mocked(getDeploymentRoute).mockResolvedValue(initialRoute)
    vi.mocked(createDeployment).mockRejectedValue(deploymentProblem(status, code))
    await reachDeploymentConfirmation()
    fireEvent.click(wizardButton('deployment.deploy'))
    await waitFor(() => expect(message.error).toHaveBeenCalledTimes(1))
    expect(message.error).toHaveBeenCalledWith(
      i18n.t(status === 503 ? 'deployment.wizard.deployFailed' : 'deployment.wizard.notCommitted')
    )
    expect(
      screen.queryByRole('button', { name: i18n.t('deployment.wizard.reloadRoute') })
    ).not.toBeInTheDocument()
    fireEvent.click(wizardButton('deployment.deploy'))
    await waitFor(() => expect(createDeployment).toHaveBeenCalledTimes(2))
    const [first, second] = vi.mocked(createDeployment).mock.calls.map(([request]) => request)
    expect(second).toEqual(first)
    expect(getDeploymentRoute).toHaveBeenCalledTimes(1)
  })

  it('keeps process-source failures visible until retry succeeds', async () => {
    vi.mocked(listPublishedProcesses)
      .mockRejectedValueOnce(new Error('unavailable'))
      .mockResolvedValueOnce(catalog)

    renderWizard()
    const error = await screen.findByText(/加载失败/i)
    const alert = error.closest('[role="alert"]')
    expect(alert).not.toBeNull()
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/i }))

    await waitFor(() => expect(alert).not.toBeInTheDocument())
    expect(listPublishedProcesses).toHaveBeenCalledTimes(2)
  })

  it('keeps version-source failures visible until retry succeeds', async () => {
    const process = processes.data[0]
    vi.mocked(listPublishedProcesses).mockResolvedValue(catalog)
    vi.mocked(listProcessVersions)
      .mockRejectedValueOnce(new Error('unavailable'))
      .mockResolvedValueOnce({ data: [], hasMore: false, nextCursor: null })

    renderWizard(`/operate/deploy-wizard?processCode=${process.code}`)
    const error = await screen.findByText(/加载失败/i)
    const alert = error.closest('[role="alert"]')
    expect(alert).not.toBeNull()
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/i }))

    await waitFor(() => expect(alert).not.toBeInTheDocument())
    expect(listProcessVersions).toHaveBeenCalledTimes(2)
  })

  it('keeps a published process selectable after its editable draft is deleted', async () => {
    const draft = createMockProcess({
      code: 'deleted-draft.published',
      name: 'Deleted draft',
      type: 'TBBPM',
      xml: '<bpm/>',
    })
    const version = publishMockProcess(draft.code, draft.revision, 'publish-before-delete')
    deleteMockProcess(draft.code, draft.revision)
    vi.mocked(listPublishedProcesses).mockImplementation(async (params) =>
      listMockPublishedProcesses(params)
    )
    vi.mocked(listProcessVersions).mockImplementation(async (code, params) =>
      listMockProcessVersions(code, params)
    )
    renderWizard(`/operate/deploy-wizard?processCode=${draft.code}`)
    await waitFor(() =>
      expect(listProcessVersions).toHaveBeenCalledWith(draft.code, expect.any(Object))
    )
    const selector = screen.getByRole('combobox', { name: i18n.t('deployment.version') })
    fireEvent.mouseDown(selector)
    expect(await screen.findByRole('option', { name: version.version })).toBeInTheDocument()
    expect(screen.getByTestId('location')).toHaveTextContent(`processCode=${draft.code}`)
  })

  it('removes a missing process deep link and keeps the process picker usable', async () => {
    vi.mocked(listProcessVersions).mockResolvedValue({
      data: [],
      hasMore: false,
      nextCursor: null,
    })
    vi.mocked(listPublishedProcesses).mockImplementation(async (params) =>
      params?.codePrefix === 'missing-process'
        ? { codes: [], hasMore: false, nextCursor: null }
        : catalog
    )

    renderWizard('/operate/deploy-wizard?processCode=missing-process&source=shared')

    const processInput = screen.getByRole('combobox', {
      name: i18n.t('deployment.wizard.selectProcessLabel'),
    })
    await waitFor(() => expect(processInput).toHaveValue(''))
    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent(
        '/operate/deploy-wizard?source=shared'
      )
    )
    expect(screen.queryByText(/加载失败/i)).not.toBeInTheDocument()
    expect(processInput).toBeEnabled()
  })
})
