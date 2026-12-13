import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import type { NewStoredProcess } from '@/authoring/designer/api/processStorageTypes'
import { loadProcess, setProcessConflict } from '@/authoring/designer/store/editorSlice'
import i18n from '@/shared/i18n'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { ProcessConflictAlert } from '../ProcessConflictAlert'

const mocks = vi.hoisted(() => ({
  create: vi.fn(),
  suggestName: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
  confirm: vi.fn(),
}))

vi.mock('antd', async (importOriginal) => {
  const original = await importOriginal<typeof import('antd')>()
  return {
    ...original,
    App: {
      ...original.App,
      useApp: () => ({
        message: { success: mocks.success, error: mocks.error },
        modal: { confirm: mocks.confirm },
      }),
    },
  }
})

vi.mock('@/authoring/designer/api/processStorage', () => ({
  processStorage: {
    createProcess: mocks.create,
    suggestAvailableProcessName: mocks.suggestName,
  },
}))

function loadConflictedDocument(id: string, requestId: string) {
  const flow: UnifiedProcessDefinition = {
    id,
    code: id,
    name: id,
    type: 'TBBPM',
    nodes: [],
    connections: [],
  }
  store.dispatch(loadProcess.pending(requestId, id))
  store.dispatch(loadProcess.fulfilled({ flow, revision: requestId, warnings: [] }, requestId, id))
  store.dispatch(
    setProcessConflict({
      documentRequestId: requestId,
      conflict: {
        source: 'local',
        code: 'LOCAL_PROCESS_CONFLICT',
        status: 409,
        currentRevision: 'changed-revision',
        reason: 'changed',
      },
    })
  )
}

function deferCopy() {
  let resolve!: () => void
  let reject!: (error: Error) => void
  const pending = new Promise<void>((complete, fail) => {
    resolve = complete
    reject = fail
  })
  mocks.create.mockImplementationOnce(async (draft: NewStoredProcess) => {
    await pending
    return { ...draft, revision: 'copy-revision' }
  })
  return {
    complete: async (outcome: 'success' | 'failure' = 'success') => {
      await act(async () => {
        if (outcome === 'success') resolve()
        else reject(new Error('Copy storage failed'))
        await pending.catch(() => {})
      })
    },
  }
}

function copyButton() {
  return screen.getByRole('button', {
    name: (name) => name.endsWith(i18n.t('designer.conflict.copy')),
  })
}

function reloadButton() {
  return screen.getByRole('button', { name: i18n.t('designer.conflict.reload') })
}

function renderConflict() {
  return render(
    <Provider store={store}>
      <ProcessConflictAlert xml={'<bpm code="a"/>'} applyXml={() => true} />
    </Provider>
  )
}

beforeEach(async () => {
  vi.resetAllMocks()
  await i18n.changeLanguage('en')
  mocks.suggestName.mockImplementation(async (name: string) => name)
  loadConflictedDocument('a', 'initial-document')
})

describe('conflict recovery copy ownership', () => {
  it.each(['success', 'failure'] as const)(
    'reports the current copy %s and makes recovery available again',
    async (outcome) => {
      const copy = deferCopy()
      renderConflict()
      fireEvent.click(copyButton())
      await waitFor(() => expect(mocks.create).toHaveBeenCalledOnce())
      expect(reloadButton()).toBeDisabled()
      const selected = store.getState().editor.present

      await copy.complete(outcome)

      expect(store.getState().editor.present).toEqual(selected)
      expect(reloadButton()).not.toBeDisabled()
      expect(mocks.success).toHaveBeenCalledTimes(outcome === 'success' ? 1 : 0)
      expect(mocks.error).toHaveBeenCalledTimes(outcome === 'failure' ? 1 : 0)
      if (outcome === 'success') {
        expect(mocks.success).toHaveBeenCalledWith(
          i18n.t('designer.conflict.copied', { name: mocks.create.mock.calls[0][0].name })
        )
      }
    }
  )

  it.each(['switch', 'same-id-reload'] as const)(
    'releases the new document controls after %s while the original copy still saves',
    async (transition) => {
      const copy = deferCopy()
      renderConflict()
      fireEvent.click(copyButton())
      await waitFor(() => expect(mocks.create).toHaveBeenCalledOnce())
      const copied = mocks.create.mock.calls[0][0] as NewStoredProcess

      act(() => loadConflictedDocument(transition === 'switch' ? 'b' : 'a', 'next-document'))

      try {
        expect(reloadButton()).not.toBeDisabled()
        expect(copyButton()).not.toHaveClass('ant-btn-loading')
        expect(copied.name).toBe('a' + i18n.t('designer.conflict.copySuffix'))
        expect(copied.definition).toContain('name="' + copied.name + '"')
      } finally {
        await copy.complete()
      }
    }
  )

  describe.each(['switch', 'same-id-reload', 'unmount'] as const)('after %s', (transition) => {
    it.each(['success', 'failure'] as const)('ignores obsolete copy %s', async (outcome) => {
      const copy = deferCopy()
      const view = renderConflict()
      fireEvent.click(copyButton())
      await waitFor(() => expect(mocks.create).toHaveBeenCalledOnce())
      if (transition === 'unmount') view.unmount()
      else act(() => loadConflictedDocument(transition === 'switch' ? 'b' : 'a', 'next-document'))
      const selected = store.getState().editor.present

      await copy.complete(outcome)

      expect(store.getState().editor.present).toEqual(selected)
      expect(mocks.success).not.toHaveBeenCalled()
      expect(mocks.error).not.toHaveBeenCalled()
    })
  })

  it.each(['success', 'failure'] as const)(
    'keeps the new document copy pending when an obsolete copy finishes with %s',
    async (outcome) => {
      const first = deferCopy()
      const second = deferCopy()
      renderConflict()
      fireEvent.click(copyButton())
      await waitFor(() => expect(mocks.create).toHaveBeenCalledOnce())
      act(() => loadConflictedDocument('b', 'next-document'))
      let secondStarted = false

      try {
        fireEvent.click(copyButton())
        await waitFor(() => expect(mocks.create).toHaveBeenCalledTimes(2))
        secondStarted = true
        await first.complete(outcome)
        expect(reloadButton()).toBeDisabled()
        expect(copyButton()).toHaveClass('ant-btn-loading')
        expect(mocks.success).not.toHaveBeenCalled()
        expect(mocks.error).not.toHaveBeenCalled()

        await second.complete()
        expect(reloadButton()).not.toBeDisabled()
        expect(mocks.success).toHaveBeenCalledOnce()
        expect(mocks.success).toHaveBeenCalledWith(
          i18n.t('designer.conflict.copied', { name: mocks.create.mock.calls[1][0].name })
        )
      } finally {
        if (!secondStarted) await first.complete()
        await second.complete()
      }
    }
  )
})
