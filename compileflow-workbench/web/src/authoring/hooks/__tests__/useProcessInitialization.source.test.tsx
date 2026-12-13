import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { createMemoryRouter, RouterProvider, useNavigate, useSearchParams } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { useAppSelector } from '@/app/hooks'
import { store } from '@/app/store'
import { db } from '@/authoring/designer/api/processDatabase'
import { importData, processStorage } from '@/authoring/designer/api/processStorage'
import {
  saveProcess,
  selectCurrentProcess,
  updateProcessInfo,
} from '@/authoring/designer/store/editorSlice'
import Workspace from '@/authoring/pages/Workspace'
import { getProcessByCode, updateProcess } from '@/shared/api/processes'
import type { ProcessDefinition } from '@/shared/contracts'
import { parseDesignerEntryDescriptor } from '@/shared/navigation/designerNavigation'
import { buildDesignerRoute, ROUTES } from '@/shared/navigation/routes'
import { TBBPM_STARTER_XML } from '@/shared/processes/tbbpmTemplates'

import { useProcessInitialization } from '../useProcessInitialization'

vi.mock('@/shared/api/processes', () => ({
  getProcessByCode: vi.fn(),
  updateProcess: vi.fn(),
}))
vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) => key,
    i18n: { language: 'en', resolvedLanguage: 'en' },
  }),
}))

const remote: ProcessDefinition = {
  code: 'source-scope',
  name: 'Remote owned draft',
  type: 'TBBPM',
  revision: '00000000-0000-4000-8000-000000000001',
  xml: TBBPM_STARTER_XML,
  createdAt: '2026-11-18T00:00:00Z',
  updatedAt: '2026-11-18T00:00:00Z',
  createdBy: 'test',
  tags: [],
}

// Use the production initialization and Redux document owner without mounting the graph canvas.
function EditorEntry() {
  const [searchParams] = useSearchParams()
  const initialization = useProcessInitialization({
    entryPayload: parseDesignerEntryDescriptor(searchParams),
  })
  const current = useAppSelector(selectCurrentProcess)
  const navigate = useNavigate()
  return (
    <>
      <output data-testid="editor-status">{initialization.status}</output>
      <output data-testid="editor-name">{current?.name}</output>
      <button type="button" onClick={() => void navigate(ROUTES.BUILD)}>
        Open workspace
      </button>
    </>
  )
}

beforeEach(async () => {
  vi.clearAllMocks()
  await db.transaction('rw', db.processes, db.snapshots, db.templates, async () => {
    await db.processes.clear()
    await db.snapshots.clear()
    await db.templates.clear()
  })
  vi.mocked(getProcessByCode).mockResolvedValue(remote)
  vi.mocked(updateProcess).mockImplementation(async (_code, request) => ({
    ...remote,
    ...request,
    revision: '00000000-0000-4000-8000-000000000002',
  }))
})

afterEach(cleanup)

describe('designer persistence source ownership', () => {
  it.each([
    ['same textual ID in local and remote stores', 'operate:source-scope'],
    ['distinct local ID', 'local-source-scope'],
  ])('opens and saves the imported local draft with %s', async (_scenario, localId) => {
    const local = {
      id: localId,
      code: 'local-copy',
      name: 'Imported local draft',
      type: 'TBBPM' as const,
      definition: TBBPM_STARTER_XML,
      createdAt: 1,
      updatedAt: 1,
    }
    await expect(
      importData({
        formatVersion: 1,
        exportedAt: 1,
        workbenchVersion: 'test',
        processes: [local],
        snapshots: [],
        templates: [],
      })
    ).resolves.toEqual({ success: 1, skipped: 0, failed: 0 })
    const imported = await processStorage.loadProcess(localId)
    expect(imported).toMatchObject(local)

    const route = buildDesignerRoute({
      source: 'operateProcessCode',
      modelType: 'tbbpm',
      processCode: remote.code,
    })
    const router = createMemoryRouter(
      [
        { path: ROUTES.BUILD, element: <Workspace /> },
        { path: new URL(route, 'http://localhost').pathname, element: <EditorEntry /> },
      ],
      { initialEntries: [route] }
    )
    render(
      <Provider store={store}>
        <App>
          <RouterProvider router={router} />
        </App>
      </Provider>
    )
    await waitFor(() => expect(screen.getByTestId('editor-status')).toHaveTextContent('ready'))
    expect(store.getState().editor.present.operateBinding?.processCode).toBe(remote.code)
    fireEvent.click(screen.getByRole('button', { name: 'Open workspace' }))

    // The recent-work shortcut also displays this name. Select the library row by its action.
    const localRow = await screen.findByRole('button', { name: `workspace.open ${local.name}` })
    expect(localRow.closest('li')).not.toBeNull()
    fireEvent.click(localRow)
    await waitFor(() => expect(screen.getByTestId('editor-status')).toHaveTextContent('ready'))
    const selected = store.getState().editor.present

    await act(async () => {
      store.dispatch(updateProcessInfo({ name: 'Saved local edit' }))
      await store.dispatch(saveProcess({ createSnapshot: false })).unwrap()
    })

    expect({
      selectedName: selected.currentProcess?.name,
      selectedBinding: selected.operateBinding,
      selectedLocalRevision: selected.localRevision,
      storedLocalName: (await processStorage.loadProcess(localId))?.name,
      remoteWriteCount: vi.mocked(updateProcess).mock.calls.length,
    }).toEqual({
      selectedName: local.name,
      selectedBinding: null,
      selectedLocalRevision: imported!.revision,
      storedLocalName: 'Saved local edit',
      remoteWriteCount: 0,
    })
    expect(store.getState().editor.present.currentProcess?.id).toBe(localId)
  })
})
