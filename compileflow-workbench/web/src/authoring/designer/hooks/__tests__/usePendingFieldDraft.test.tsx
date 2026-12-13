import { act, renderHook } from '@testing-library/react'
import type { ReactNode } from 'react'
import { Provider } from 'react-redux'
import { beforeEach, expect, it } from 'vitest'

import { store } from '@/app/store'

import { loadOperateProcess } from '../../store/editorSlice'
import { selectHasPendingFieldDrafts, setPendingFieldDraft } from '../../store/uiSlice'
import { usePendingFieldDraft } from '../usePendingFieldDraft'

function load(documentRequestId: string) {
  store.dispatch(loadOperateProcess.pending(documentRequestId, 'draft'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: {
          id: 'draft',
          code: 'draft',
          name: 'Draft',
          type: 'TBBPM',
          nodes: [],
          connections: [],
        },
        operateProcessCode: 'draft',
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      documentRequestId,
      'draft'
    )
  )
}

const wrapper = ({ children }: { children: ReactNode }) => (
  <Provider store={store}>{children}</Provider>
)

beforeEach(() => load('initial-document'))

it('protects independent pending fields without adding history and releases them on unmount', () => {
  const history = store.getState().editor.past
  const { rerender, unmount } = renderHook(
    ({ first, second }) => {
      usePendingFieldDraft('initial-document', first)
      usePendingFieldDraft('initial-document', second)
    },
    { wrapper, initialProps: { first: true, second: true } }
  )
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(true)
  expect(store.getState().editor.present.isModified).toBe(false)
  expect(store.getState().editor.past).toBe(history)

  rerender({ first: false, second: true })
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(true)
  expect(Object.keys(store.getState().ui.pendingFieldDrafts)).toHaveLength(1)
  unmount()
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(false)
  expect(store.getState().ui.pendingFieldDrafts).toEqual({})
})

it('ignores an obsolete document buffer and rejects its late cleanup after a new registration', () => {
  const { rerender, unmount } = renderHook(
    ({ documentId }) => usePendingFieldDraft(documentId, true),
    { wrapper, initialProps: { documentId: 'initial-document' } }
  )
  const ownerId = Object.keys(store.getState().ui.pendingFieldDrafts)[0]
  act(() => load('replacement-document'))
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(false)

  rerender({ documentId: 'replacement-document' })
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(true)
  act(() => {
    store.dispatch(
      setPendingFieldDraft({
        ownerId,
        documentRequestId: 'initial-document',
        pending: false,
      })
    )
  })
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(true)
  unmount()
  expect(store.getState().ui.pendingFieldDrafts).toEqual({})
})
