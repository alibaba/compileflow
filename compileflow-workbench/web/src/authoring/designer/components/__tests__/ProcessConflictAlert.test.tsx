import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { Link, createMemoryRouter, RouterProvider, useLocation } from 'react-router-dom'
import { expect, it, vi } from 'vitest'

import { useAppSelector } from '@/app/hooks'
import { store, UndoActionCreators } from '@/app/store'
import { useUnsavedChangesGuard } from '@/authoring/designer/hooks/useUnsavedChangesGuard'
import { setProcessConflict, updateProcessInfo } from '@/authoring/designer/store/editorSlice'
import { useProcessInitialization } from '@/authoring/hooks/useProcessInitialization'
import { getProcessByCode } from '@/shared/api/processes'
import type { ProcessDefinition } from '@/shared/contracts'
import i18n from '@/shared/i18n'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { ProcessConflictAlert } from '../ProcessConflictAlert'

vi.mock('@/shared/api/processes', () => ({
  getProcessByCode: vi.fn(),
  updateProcess: vi.fn(),
}))

function remote(code: string): ProcessDefinition {
  return {
    code,
    name: code,
    type: 'TBBPM',
    revision: '00000000-0000-4000-8000-000000000001',
    xml: `<bpm code="${code}" name="${code}"/>`,
    createdAt: '2026-10-20T00:00:00Z',
    updatedAt: '2026-10-20T00:00:00Z',
    createdBy: 'test',
    tags: [],
  }
}

function DesignerHarness() {
  const location = useLocation()
  const code = location.pathname === '/b' ? 'b' : 'a'
  const initialization = useProcessInitialization({
    entryPayload: {
      source: 'operateProcessCode',
      modelType: 'tbbpm',
      processCode: code,
      processId: null,
      exampleId: null,
      templateId: null,
    },
  })
  const current = useAppSelector((state) => state.editor.present.currentProcess)
  const modified = useAppSelector((state) => state.editor.present.isModified)
  const { dialog } = useUnsavedChangesGuard(modified, async () => false)
  return (
    <>
      <Link to="/b">Navigate to B</Link>
      <span data-testid="ready">
        {initialization.status}:{current?.code}
      </span>
      <button onClick={() => store.dispatch(updateProcessInfo({ name: 'B edited' }))}>
        Edit B
      </button>
      <ProcessConflictAlert xml="" applyXml={() => true} />
      {dialog}
    </>
  )
}

it('preserves the new document history when a cancelled conflict reload completes after navigation', async () => {
  await i18n.changeLanguage('en')
  let resolveReload!: (value: ProcessDefinition) => void
  const pendingReload = new Promise<ProcessDefinition>((resolve) => {
    resolveReload = resolve
  })
  let aReads = 0
  vi.mocked(getProcessByCode).mockImplementation(async (code) => {
    if (code === 'b') return remote('b')
    if (++aReads === 1) return remote('a')
    return pendingReload
  })
  render(
    <Provider store={store}>
      <App>
        <RouterProvider
          router={createMemoryRouter([{ path: '*', element: <DesignerHarness /> }], {
            initialEntries: ['/a'],
          })}
        />
      </App>
    </Provider>
  )
  await waitFor(() => expect(screen.getByTestId('ready')).toHaveTextContent('ready:a'))
  act(() => {
    store.dispatch(updateProcessInfo({ name: 'A unsaved edits' }))
    store.dispatch(
      setProcessConflict({
        documentRequestId: store.getState().editor.present.documentRequestId,
        conflict: {
          source: 'remote',
          code: 'CONFLICT',
          status: 409,
          currentRevision: 'different',
          reason: 'changed',
        },
      })
    )
  })
  const reloadText = i18n.t('designer.conflict.reload')
  fireEvent.click(screen.getByRole('button', { name: reloadText }))
  const dialog = await screen.findByRole('dialog')
  fireEvent.click(within(dialog).getByRole('button', { name: reloadText }))
  await waitFor(() => expect(aReads).toBe(2))
  const cancel = within(dialog).getByRole('button', { name: 'Cancel' })
  expect(cancel).not.toBeDisabled()
  fireEvent.click(cancel)
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  fireEvent.click(screen.getByRole('link', { name: 'Navigate to B' }))
  const leave = await screen.findByRole('button', {
    name: i18n.t('designer.actions.leaveWithoutSaving'),
  })
  await waitFor(() => expect(leave).not.toBeDisabled())
  fireEvent.click(leave)
  await waitFor(() => expect(screen.getByTestId('ready')).toHaveTextContent('ready:b'))
  fireEvent.click(screen.getByRole('button', { name: 'Edit B' }))
  expect(store.getState().editor.past.length).toBe(1)
  await act(async () => {
    resolveReload(remote('a'))
    await pendingReload
    await new Promise((resolve) => setTimeout(resolve, 0))
  })
  expect(store.getState().editor.past).toHaveLength(1)
  expect(store.getState().editor.present.currentProcess?.code).toBe('b')
  expect(store.getState().editor.present.currentProcess?.name).toBe('B edited')
  act(() => {
    store.dispatch(UndoActionCreators.undo())
  })
  expect(store.getState().editor.present.currentProcess?.name).toBe('b')
})

async function startPendingConflictReload() {
  await i18n.changeLanguage('en')
  let resolveReload!: (value: ProcessDefinition) => void
  const pendingReload = new Promise<ProcessDefinition>((resolve) => {
    resolveReload = resolve
  })
  let reads = 0
  let reloadSignal: AbortSignal | undefined
  vi.mocked(getProcessByCode).mockImplementation(async (_code, signal) => {
    if (++reads === 1) return remote('a')
    reloadSignal = signal
    return pendingReload
  })
  const router = createMemoryRouter(
    [
      { path: '/a', element: <DesignerHarness /> },
      { path: '/workspace', element: <p>Workspace page</p> },
    ],
    { initialEntries: ['/a'] }
  )
  render(
    <Provider store={store}>
      <App>
        <RouterProvider router={router} />
      </App>
    </Provider>
  )
  await waitFor(() => expect(screen.getByTestId('ready')).toHaveTextContent('ready:a'))
  const documentRequestId = store.getState().editor.present.documentRequestId
  act(() => {
    store.dispatch(updateProcessInfo({ name: 'A unsaved edits' }))
    store.dispatch(
      setProcessConflict({
        documentRequestId,
        conflict: {
          source: 'remote',
          code: 'CONFLICT',
          status: 409,
          currentRevision: 'different',
          reason: 'changed',
        },
      })
    )
  })
  const reloadText = i18n.t('designer.conflict.reload')
  fireEvent.click(screen.getByRole('button', { name: reloadText }))
  const dialog = await screen.findByRole('dialog')
  fireEvent.click(within(dialog).getByRole('button', { name: reloadText }))
  await waitFor(() => expect(reads).toBe(2))
  return {
    router,
    dialog,
    documentRequestId,
    reloadSignal,
    completeReload: () =>
      act(async () => {
        resolveReload(remote('a'))
        await pendingReload
        await new Promise((resolve) => setTimeout(resolve, 0))
      }),
  }
}

it('preserves edits in the same document after cancelling an in-flight conflict reload', async () => {
  const { dialog, documentRequestId, reloadSignal, completeReload } =
    await startPendingConflictReload()
  fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  await waitFor(() => expect(store.getState().editor.present.isLoading).toBe(false))
  expect(reloadSignal?.aborted).toBe(true)
  fireEvent.click(screen.getByRole('button', { name: 'Edit B' }))
  const edited = store.getState().editor

  await completeReload()

  expect(store.getState().editor.present.currentProcess?.name).toBe('B edited')
  expect(store.getState().editor.present.documentRequestId).toBe(documentRequestId)
  expect(store.getState().editor.present.conflict).toEqual(edited.present.conflict)
  expect(store.getState().editor.present.isModified).toBe(true)
  expect(store.getState().editor.past).toEqual(edited.past)
  expect(screen.queryByText(i18n.t('designer.conflict.reloadFailed'))).not.toBeInTheDocument()
})

it('aborts an in-flight conflict reload when the designer route unmounts', async () => {
  const { router, reloadSignal, completeReload } = await startPendingConflictReload()
  act(() => {
    void router.navigate('/workspace')
  })
  const leave = await screen.findByRole('button', {
    name: i18n.t('designer.actions.leaveWithoutSaving'),
  })
  await waitFor(() => expect(leave).not.toBeDisabled())
  fireEvent.click(leave)
  await waitFor(() => expect(screen.getByText('Workspace page')).toBeVisible())
  await waitFor(() => expect(store.getState().editor.present.isLoading).toBe(false))
  expect(reloadSignal?.aborted).toBe(true)
  const retained = store.getState().editor

  await completeReload()

  expect(store.getState().editor).toEqual(retained)
  expect(screen.queryByText(i18n.t('designer.conflict.reloadFailed'))).not.toBeInTheDocument()
})

it('accepts a completed conflict reload without aborting it during document cleanup', async () => {
  const { documentRequestId, reloadSignal, completeReload } = await startPendingConflictReload()

  await completeReload()

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  expect(reloadSignal?.aborted).toBe(false)
  expect(store.getState().editor.present.documentRequestId).not.toBe(documentRequestId)
  expect(store.getState().editor.present.currentProcess?.name).toBe('a')
  expect(store.getState().editor.present.isModified).toBe(false)
  expect(store.getState().editor.present.conflict).toBeNull()
  expect(store.getState().editor.present.isLoading).toBe(false)
  expect(store.getState().editor.past).toHaveLength(0)
  expect(screen.queryByText(i18n.t('designer.conflict.reloadFailed'))).not.toBeInTheDocument()
})

it('keeps the pending navigation request when an old conflict modal is confirmed', async () => {
  await i18n.changeLanguage('en')
  let resolveB!: (value: ProcessDefinition) => void
  const pendingB = new Promise<ProcessDefinition>((resolve) => {
    resolveB = resolve
  })
  let aReads = 0
  vi.mocked(getProcessByCode).mockImplementation(async (code) => {
    if (code === 'b') return pendingB
    aReads += 1
    return remote('a')
  })
  const router = createMemoryRouter([{ path: '*', element: <DesignerHarness /> }], {
    initialEntries: ['/a'],
  })
  render(
    <Provider store={store}>
      <App>
        <RouterProvider router={router} />
      </App>
    </Provider>
  )
  await waitFor(() => expect(screen.getByTestId('ready')).toHaveTextContent('ready:a'))
  const documentRequestId = store.getState().editor.present.documentRequestId
  act(() => {
    store.dispatch(
      setProcessConflict({
        documentRequestId,
        conflict: {
          source: 'remote',
          code: 'CONFLICT',
          status: 409,
          currentRevision: 'different',
          reason: 'changed',
        },
      })
    )
  })
  const reloadText = i18n.t('designer.conflict.reload')
  fireEvent.click(screen.getByRole('button', { name: reloadText }))
  const dialog = await screen.findByRole('dialog')
  await act(async () => {
    await router.navigate('/b')
  })
  await waitFor(() => expect(store.getState().editor.present.isLoading).toBe(true))
  const bRequestId = store.getState().editor.present.activeContentRequestId
  expect(bRequestId).not.toBeNull()
  expect(store.getState().editor.present.documentRequestId).toBe(documentRequestId)
  fireEvent.click(within(dialog).getByRole('button', { name: reloadText }))
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  const requestAfterConfirmation = store.getState().editor.present.activeContentRequestId
  const readsAfterConfirmation = aReads

  await act(async () => {
    resolveB(remote('b'))
    await pendingB
  })

  expect(readsAfterConfirmation).toBe(1)
  expect(requestAfterConfirmation).toBe(bRequestId)
  await waitFor(() => expect(screen.getByTestId('ready')).toHaveTextContent('ready:b'))
  expect(store.getState().editor.present.currentProcess?.code).toBe('b')
  expect(store.getState().editor.present.documentRequestId).toBe(bRequestId)
})

it('dismisses its conflict confirmation when the designer route unmounts', async () => {
  await i18n.changeLanguage('en')
  let aReads = 0
  vi.mocked(getProcessByCode).mockImplementation(async () => {
    aReads += 1
    return remote('a')
  })
  const router = createMemoryRouter(
    [
      { path: '/a', element: <DesignerHarness /> },
      { path: '/workspace', element: <p>Workspace page</p> },
    ],
    { initialEntries: ['/a'] }
  )
  render(
    <Provider store={store}>
      <App>
        <RouterProvider router={router} />
      </App>
    </Provider>
  )
  await waitFor(() => expect(screen.getByTestId('ready')).toHaveTextContent('ready:a'))
  act(() => {
    store.dispatch(
      setProcessConflict({
        documentRequestId: store.getState().editor.present.documentRequestId,
        conflict: {
          source: 'remote',
          code: 'CONFLICT',
          status: 409,
          currentRevision: 'different',
          reason: 'changed',
        },
      })
    )
  })
  const reloadText = i18n.t('designer.conflict.reload')
  fireEvent.click(screen.getByRole('button', { name: reloadText }))
  const dialog = await screen.findByRole('dialog')
  const confirmReload = within(dialog).getByRole('button', { name: reloadText })
  const selected = store.getState().editor.present

  await act(async () => {
    await router.navigate('/workspace')
  })
  expect(screen.getByText('Workspace page')).toBeInTheDocument()
  await act(async () => {
    fireEvent.click(confirmReload)
  })

  expect(aReads).toBe(1)
  expect(store.getState().editor.present).toEqual(selected)
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
})
