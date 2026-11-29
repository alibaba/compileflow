import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import type { ProcessSnapshot } from '@/authoring/designer/api/processStorageTypes'
import { loadProcess } from '@/authoring/designer/store/editorSlice'
import i18n from '@/shared/i18n'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import LocalSnapshotsModal from '../LocalSnapshotsModal'

const getProcessSnapshots = vi.hoisted(() => vi.fn())
vi.mock('@/authoring/designer/api/processStorage', () => ({
  processStorage: { getProcessSnapshots },
}))

function load(id: string, requestId: string) {
  store.dispatch(loadProcess.pending(requestId, id))
  store.dispatch(
    loadProcess.fulfilled(
      {
        flow: { id, code: id, name: 'Draft', type: 'TBBPM', nodes: [], connections: [] },
        revision: requestId,
        warnings: [],
      },
      requestId,
      id
    )
  )
}

function snapshot(processId: string, id: string): ProcessSnapshot {
  return {
    id,
    processId,
    definition: '<bpm code="draft" name="Draft"/>',
    createdAt: 1,
  }
}

it('reloads snapshots when the same process is loaded into a new document', async () => {
  await i18n.changeLanguage('en')
  let resolveNew!: (items: ProcessSnapshot[]) => void
  const pending = new Promise<ProcessSnapshot[]>((resolve) => {
    resolveNew = resolve
  })
  getProcessSnapshots.mockReset()
  getProcessSnapshots.mockResolvedValueOnce([snapshot('draft', 'old')]).mockReturnValueOnce(pending)
  load('draft', 'first')
  const onClose = vi.fn()
  const replace = vi.fn((apply: () => void) => {
    apply()
    return true
  })
  render(
    <Provider store={store}>
      <App>
        <LocalSnapshotsModal open onClose={onClose} beginXmlReplacement={() => replace} />
      </App>
    </Provider>
  )
  const restore = { name: i18n.t('designer.localSnapshots.restore') }
  await screen.findByRole('button', restore)
  act(() => {
    load('draft', 'second')
  })
  await waitFor(() => expect(getProcessSnapshots).toHaveBeenCalledTimes(2))
  expect(screen.queryByRole('button', restore)).not.toBeInTheDocument()
  await act(async () => {
    resolveNew([snapshot('draft', 'new')])
    await pending
  })
  fireEvent.click(await screen.findByRole('button', restore))
  expect(replace).toHaveBeenCalledTimes(1)
  expect(store.getState().editor.present.documentRequestId).toBe('second')
  expect(store.getState().editor.present.isModified).toBe(true)
  expect(onClose).toHaveBeenCalledTimes(1)
})

it('does not offer a snapshot belonging to another process', async () => {
  await i18n.changeLanguage('en')
  getProcessSnapshots.mockReset()
  getProcessSnapshots.mockResolvedValue([snapshot('other', 'foreign')])
  load('draft', 'foreign-check')
  render(
    <Provider store={store}>
      <App>
        <LocalSnapshotsModal open onClose={vi.fn()} beginXmlReplacement={() => vi.fn()} />
      </App>
    </Provider>
  )
  await waitFor(() => expect(getProcessSnapshots).toHaveBeenCalledTimes(1))
  await screen.findByText(i18n.t('designer.localSnapshots.empty'))
  expect(
    screen.queryByRole('button', { name: i18n.t('designer.localSnapshots.restore') })
  ).not.toBeInTheDocument()
})
