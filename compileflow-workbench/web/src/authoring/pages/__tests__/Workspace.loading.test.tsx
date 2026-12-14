import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { createMemoryRouter, MemoryRouter, RouterProvider } from 'react-router-dom'
import { afterEach, beforeEach, vi } from 'vitest'

import * as site from '@/shared/config/siteEntry'
import i18n from '@/shared/i18n'
import { ROUTES } from '@/shared/navigation/routes'
import { TBBPM_STARTER_XML } from '@/shared/processes/tbbpmTemplates'
import { renderWithApp } from '@/test/renderWithApp'

import { importData } from '../../designer/api/processStorage'
import Workspace from '../Workspace'

const listProcessesMock = vi.fn()
const ensureBuiltInTemplatesMock = vi.fn()

vi.mock('../../designer/api/builtInTemplates', () => ({
  BUILT_IN_TEMPLATES: [],
  ensureBuiltInTemplates: () => ensureBuiltInTemplatesMock(),
}))

vi.mock('../../designer/api/processStorage', () => ({
  exportAllData: vi.fn(),
  importData: vi.fn(),
  processStorage: {
    listProcesses: () => listProcessesMock(),
  },
}))

describe('Workspace loading state', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    listProcessesMock.mockResolvedValue([])
    ensureBuiltInTemplatesMock.mockResolvedValue([])
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  function renderSiteWorkspace() {
    vi.spyOn(site, 'isSiteWorkbench').mockReturnValue(true)
    const router = createMemoryRouter([
      { path: '/', element: <Workspace /> },
      { path: ROUTES.BUILD_DESIGNER, element: <div /> },
    ])
    render(renderWithApp(<RouterProvider router={router} />))
    return router
  }

  test('opens an editable example from an empty site workspace without a model choice', async () => {
    const router = renderSiteWorkspace()
    const example = await screen.findByRole('button', {
      name: new RegExp(i18n.t('landing.editExample')),
    })
    expect(example).toHaveTextContent(i18n.t('landing.parallel'))
    for (const key of [
      'workspace.newTbbpm',
      'workspace.newBpmn',
      'workspace.browseExamplesAction',
    ]) {
      expect(screen.getByText(i18n.t(key))).toBeVisible()
    }
    fireEvent.click(example)
    await waitFor(() => expect(router.state.location.pathname).toBe(ROUTES.BUILD_DESIGNER))
    expect(Object.fromEntries(new URLSearchParams(router.state.location.search))).toEqual({
      source: 'example',
      exampleId: 'learn.tbbpm.parallel',
      modelType: 'tbbpm',
    })
  })

  test('offers the latest draft instead of the example when returning to the site', async () => {
    const draft = { type: 'TBBPM', definition: TBBPM_STARTER_XML }
    listProcessesMock.mockResolvedValue([
      { ...draft, id: 'older', name: 'First flow', updatedAt: 1 },
      { ...draft, id: 'latest', name: 'Latest flow', updatedAt: 2 },
    ])
    const router = renderSiteWorkspace()
    const resume = await screen.findByRole('button', { name: new RegExp(i18n.t('studio.resume')) })
    expect(resume).toHaveTextContent('Latest flow')
    expect(screen.queryByText(i18n.t('landing.editExample'))).not.toBeInTheDocument()
    fireEvent.click(resume)
    await waitFor(() => expect(router.state.location.pathname).toBe(ROUTES.BUILD_DESIGNER))
    expect(Object.fromEntries(new URLSearchParams(router.state.location.search))).toEqual({
      source: 'workspaceProcess',
      processId: 'latest',
      modelType: 'tbbpm',
    })
  })

  test('does not present empty workspace data before storage finishes loading', async () => {
    let finishLoading: (processes: []) => void = () => undefined
    listProcessesMock.mockReturnValue(
      new Promise<[]>((resolve) => {
        finishLoading = resolve
      })
    )
    ensureBuiltInTemplatesMock.mockResolvedValue([])

    render(renderWithApp(<MemoryRouter>{<Workspace />}</MemoryRouter>))

    expect(screen.getByText(i18n.t('common.loading'))).toBeVisible()
    expect(screen.queryByText(i18n.t('workspace.noRecentProjects'))).not.toBeInTheDocument()

    finishLoading([])

    await waitFor(() => {
      expect(screen.queryByText(i18n.t('common.loading'))).not.toBeInTheDocument()
    })
    expect(screen.getByText(i18n.t('workspace.noRecentProjects'))).toBeVisible()
    expect(screen.queryByText(i18n.t('landing.editExample'))).not.toBeInTheDocument()
  })

  test('shows recovery without presenting failed storage as an empty workspace', async () => {
    listProcessesMock.mockRejectedValue(new Error('storage unavailable'))
    ensureBuiltInTemplatesMock.mockResolvedValue([])

    renderSiteWorkspace()

    expect(await screen.findByText(i18n.t('error.loadFailed'))).toBeVisible()
    expect(screen.queryByText(i18n.t('landing.editExample'))).not.toBeInTheDocument()
    expect(screen.queryByText(i18n.t('workspace.noRecentProjects'))).not.toBeInTheDocument()
    const retryName = new RegExp([...i18n.t('common.retry')].join('\\s*'))
    expect(screen.getByRole('button', { name: retryName })).toBeVisible()
  })

  test.each([
    [{ success: 3, skipped: 0, failed: 0 }, 'success', 2],
    [{ success: 1, skipped: 3, failed: 0, skippedAtCapacity: 2 }, 'warning', 2],
    [{ success: 0, skipped: 2, failed: 0 }, 'info', 1],
    [{ success: 2, skipped: 1, failed: 1 }, 'warning', 2],
    [{ success: 0, skipped: 0, failed: 2 }, 'error', 1],
  ] as const)(
    'reports import result %j as %s and reloads only when storage changed',
    async (result, severity, expectedLoadCount) => {
      vi.mocked(importData).mockResolvedValue(result)
      render(renderWithApp(<MemoryRouter>{<Workspace />}</MemoryRouter>))
      await screen.findByText(i18n.t('workspace.noRecentProjects'))

      const file = new File(['{}'], 'backup.json', { type: 'application/json' })
      Object.defineProperty(file, 'arrayBuffer', {
        value: vi.fn().mockResolvedValue(new TextEncoder().encode('{}').buffer),
      })
      fireEvent.change(screen.getByLabelText(i18n.t('workspace.importFileLabel')), {
        target: { files: [file] },
      })

      const key =
        'skippedAtCapacity' in result ? 'workspace.importHistoryFull' : 'workspace.importSummary'
      const summary = await screen.findByText(i18n.t(key, result))
      expect(summary.closest('.ant-message-notice')).toHaveClass(`ant-message-notice-${severity}`)
      await waitFor(() => expect(listProcessesMock).toHaveBeenCalledTimes(expectedLoadCount))
    }
  )
})
