import { act, renderHook } from '@testing-library/react'
import { useLayoutEffect } from 'react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import type { AppDispatch } from '@/app/store'

import { AUTO_SAVE_DEBOUNCE_MS, useAutoSave } from '../useAutoSave'

const mocks = vi.hoisted(() => ({ message: { error: vi.fn() } }))

vi.mock('react-i18next', () => {
  const t = (key: string) => key
  return { useTranslation: () => ({ t }) }
})

vi.mock('antd', () => ({
  App: { useApp: () => ({ message: mocks.message }) },
}))

describe('useAutoSave', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.useFakeTimers()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('marks pending while debounce timer is active', () => {
    const dispatch = vi.fn(() => ({
      unwrap: vi.fn().mockResolvedValue({ id: 'flow-1' }),
    })) as unknown as AppDispatch

    const { result } = renderHook(() =>
      useAutoSave({
        documentId: 'document-a',
        isModified: true,
        isSaving: false,
        canSave: true,
        dispatch,
      })
    )

    expect(result.current.autoSavePending).toBe(true)
  })

  it('dispatches saveProcess after debounce elapses', async () => {
    const dispatch = vi.fn(() => ({
      unwrap: vi.fn().mockResolvedValue({ id: 'flow-1' }),
    })) as unknown as AppDispatch

    renderHook(() =>
      useAutoSave({
        documentId: 'document-a',
        isModified: true,
        isSaving: false,
        canSave: true,
        dispatch,
      })
    )

    await act(async () => {
      vi.advanceTimersByTime(AUTO_SAVE_DEBOUNCE_MS)
    })

    expect(dispatch).toHaveBeenCalledTimes(1)
    expect(vi.mocked(dispatch).mock.calls[0][0]).toEqual(expect.any(Function))
  })

  it('does not schedule when there are no unsaved changes', async () => {
    const dispatch = vi.fn() as unknown as AppDispatch

    renderHook(() =>
      useAutoSave({
        documentId: 'document-a',
        isModified: false,
        isSaving: false,
        canSave: true,
        dispatch,
      })
    )

    await act(async () => {
      vi.advanceTimersByTime(AUTO_SAVE_DEBOUNCE_MS)
    })

    expect(dispatch).not.toHaveBeenCalled()
  })

  it('does not schedule while the draft cannot be serialized', async () => {
    const dispatch = vi.fn() as unknown as AppDispatch

    const { result } = renderHook(() =>
      useAutoSave({
        documentId: 'document-a',
        isModified: true,
        isSaving: false,
        canSave: false,
        dispatch,
      })
    )

    await act(async () => {
      vi.advanceTimersByTime(AUTO_SAVE_DEBOUNCE_MS)
    })

    expect(result.current.autoSavePending).toBe(false)
    expect(dispatch).not.toHaveBeenCalled()
  })
  it('cancels a scheduled save when persistence becomes blocked by a conflict', async () => {
    const dispatch = vi.fn() as unknown as AppDispatch
    const { result, rerender } = renderHook(
      ({ canSave }) =>
        useAutoSave({
          documentId: 'document-a',
          isModified: true,
          isSaving: false,
          canSave,
          dispatch,
        }),
      { initialProps: { canSave: true } }
    )
    expect(result.current.autoSavePending).toBe(true)
    rerender({ canSave: false })
    await act(async () => {
      vi.advanceTimersByTime(AUTO_SAVE_DEBOUNCE_MS * 3)
    })
    expect(dispatch).not.toHaveBeenCalled()
    expect(result.current.autoSavePending).toBe(false)
  })

  it.each(['document', 'blocked', 'saved', 'saving'] as const)(
    'does not dispatch a stale timer during the %s commit before passive cleanup',
    async (transition) => {
      const dispatch = vi.fn(() => ({
        unwrap: () => Promise.resolve(),
      })) as unknown as AppDispatch
      const initialProps = {
        documentId: 'document-a',
        isModified: true,
        isSaving: false,
        canSave: true,
        phase: 0,
      }
      const { rerender } = renderHook(
        ({ phase, ...options }) => {
          const state = useAutoSave({ ...options, dispatch })
          useLayoutEffect(() => {
            if (phase === 1) vi.advanceTimersByTime(AUTO_SAVE_DEBOUNCE_MS)
          }, [phase])
          return state
        },
        { initialProps }
      )
      const nextProps = { ...initialProps, phase: 1 }
      if (transition === 'document') nextProps.documentId = 'document-b'
      if (transition === 'blocked') nextProps.canSave = false
      if (transition === 'saved') nextProps.isModified = false
      if (transition === 'saving') nextProps.isSaving = true

      await act(async () => {
        rerender(nextProps)
        await Promise.resolve()
      })

      expect(dispatch).not.toHaveBeenCalled()
      await act(async () => {
        vi.advanceTimersByTime(AUTO_SAVE_DEBOUNCE_MS)
      })
      expect(dispatch).toHaveBeenCalledTimes(transition === 'document' ? 1 : 0)
    }
  )

  it.each(['active', 'unmount', 'switch', 'reload'] as const)(
    'reports a pending save failure only for its owning document after %s',
    async (transition) => {
      let fail!: (error: Error) => void
      const saving = new Promise<void>((_resolve, reject) => {
        fail = reject
      })
      const dispatch = vi.fn(() => ({
        unwrap: () => saving,
      })) as unknown as AppDispatch
      const { rerender, unmount } = renderHook(
        ({ documentId, isSaving }) =>
          useAutoSave({ documentId, isModified: true, isSaving, canSave: true, dispatch }),
        { initialProps: { documentId: 'document-a-load-1', isSaving: false } }
      )

      await act(async () => {
        vi.advanceTimersByTime(AUTO_SAVE_DEBOUNCE_MS)
      })
      expect(dispatch).toHaveBeenCalledOnce()
      // The pending Redux save changes scheduling state without retiring the document.
      rerender({ documentId: 'document-a-load-1', isSaving: true })
      if (transition === 'unmount') unmount()
      if (transition === 'switch') rerender({ documentId: 'document-b-load-1', isSaving: false })
      if (transition === 'reload') rerender({ documentId: 'document-a-load-2', isSaving: false })

      await act(async () => {
        fail(new Error('Storage unavailable'))
        await Promise.resolve()
      })

      expect(mocks.message.error).toHaveBeenCalledTimes(transition === 'active' ? 1 : 0)
      if (transition === 'active') {
        expect(mocks.message.error).toHaveBeenCalledWith('designer.autoSave.failed')
      }
    }
  )
})
