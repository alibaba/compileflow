import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { ConfigProvider } from 'antd'
import type { MessageInstance } from 'antd/es/message/interface'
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

async function reachDeploymentConfirmation() {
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
  await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
  fireEvent.click(wizardButton('common.next'))
  fireEvent.change(await screen.findByRole('combobox', { name: i18n.t('deployment.alias') }), {
    target: { value: 'production' },
  })
  await waitFor(() => expect(wizardButton('common.next')).toBeEnabled())
  fireEvent.click(wizardButton('common.next'))
  await waitFor(() => expect(wizardButton('deployment.deploy')).toBeEnabled())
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
          ? { ...initialRoute, stableVersion: 'v3', candidateVersion: 'v4', revision: '2' }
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
        expect(screen.getByText('v4')).toBeVisible()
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
