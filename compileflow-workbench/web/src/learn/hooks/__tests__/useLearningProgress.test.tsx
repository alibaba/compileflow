import { act, renderHook } from '@testing-library/react'
import { StrictMode } from 'react'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import {
  learningCompletionStorageKey,
  readCompletedExamples,
  writeLearningCompletion,
} from '../learningProgressStorage'
import { useLearningProgress } from '../useLearningProgress'

const catalog = ['example-one', 'example-two']

function notifyStorage(key: string | null, newValue: string | null = null) {
  act(() => {
    window.dispatchEvent(new StorageEvent('storage', { key, newValue }))
  })
}

describe('useLearningProgress', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it('preserves sequential updates and duplicate completion', () => {
    const { result } = renderHook(() => useLearningProgress(catalog))
    act(() => result.current.markAsCompleted('example-one'))
    act(() => result.current.markAsCompleted('example-one'))
    expect(readCompletedExamples()).toEqual(['example-one'])
    expect(result.current.progress).toEqual({ completed: 1, total: 2, rate: 50 })
  })

  it('writes a completion once in StrictMode and never persists a changed catalog', () => {
    writeLearningCompletion('example-one')
    const setItem = vi.spyOn(localStorage, 'setItem')
    const { result, rerender, unmount } = renderHook(({ ids }) => useLearningProgress(ids), {
      initialProps: { ids: catalog },
      wrapper: StrictMode,
    })
    try {
      expect(result.current.progress).toEqual({ completed: 1, total: 2, rate: 50 })
      expect(setItem).not.toHaveBeenCalled()
      rerender({ ids: [...catalog, 'example-three'] })
      expect(setItem).not.toHaveBeenCalled()
      act(() => result.current.markAsCompleted('example-two'))
      expect(result.current.progress).toEqual({ completed: 2, total: 3, rate: 67 })
      expect(readCompletedExamples()).toEqual(['example-one', 'example-two'])
      expect(setItem.mock.calls.map(([key]) => key)).toEqual([
        learningCompletionStorageKey('example-two'),
      ])
    } finally {
      unmount()
      setItem.mockRestore()
    }
  })

  it('preserves two stale hooks interleaving completion writes before storage events arrive', () => {
    const first = renderHook(() => useLearningProgress(catalog))
    const second = renderHook(() => useLearningProgress(catalog))
    const firstKey = learningCompletionStorageKey('example-one')
    const secondKey = learningCompletionStorageKey('example-two')
    const persist = localStorage.setItem.bind(localStorage)
    let interleaved = false
    const setItem = vi.spyOn(localStorage, 'setItem').mockImplementation((key, value) => {
      if (key === firstKey && !interleaved) {
        interleaved = true
        second.result.current.markAsCompleted('example-two')
      }
      persist(key, value)
    })
    try {
      act(() => first.result.current.markAsCompleted('example-one'))
      expect(interleaved).toBe(true)
      expect(second.result.current.isCompleted('example-one')).toBe(false)
      expect(readCompletedExamples()).toEqual(['example-one', 'example-two'])
      expect(setItem.mock.calls.map(([key]) => key)).toEqual([firstKey, secondKey])
      setItem.mockClear()

      // Deliver older events in reverse order. Neither can replace the current aggregate.
      notifyStorage(secondKey, localStorage.getItem(secondKey))
      notifyStorage(firstKey, localStorage.getItem(firstKey))
      for (const hook of [first, second]) {
        expect(hook.result.current.isCompleted('example-one')).toBe(true)
        expect(hook.result.current.isCompleted('example-two')).toBe(true)
        expect(hook.result.current.progress).toEqual({ completed: 2, total: 2, rate: 100 })
      }
      expect(setItem).not.toHaveBeenCalled()
    } finally {
      first.unmount()
      second.unmount()
      setItem.mockRestore()
    }
  })

  it('uses the current catalog intersection and restores removed completions when IDs return', () => {
    writeLearningCompletion('example-one')
    writeLearningCompletion('example-two')
    const { result, rerender } = renderHook(({ ids }) => useLearningProgress(ids), {
      initialProps: { ids: catalog },
    })
    expect(result.current.progress).toEqual({ completed: 2, total: 2, rate: 100 })

    rerender({ ids: ['new-one', 'new-two'] })
    expect(result.current.progress).toEqual({ completed: 0, total: 2, rate: 0 })
    rerender({ ids: ['new-one'] })
    expect(result.current.progress).toEqual({ completed: 0, total: 1, rate: 0 })
    expect(readCompletedExamples()).toEqual(['example-one', 'example-two'])
    rerender({ ids: ['example-one', 'new-one'] })
    expect(result.current.progress).toEqual({ completed: 1, total: 2, rate: 50 })
  })

  it('distinguishes an unavailable catalog from an empty catalog and counts unique IDs', () => {
    writeLearningCompletion('example-one')
    const { result, rerender } = renderHook(
      ({ ids }: { ids: readonly string[] | null }) => useLearningProgress(ids),
      { initialProps: { ids: null as readonly string[] | null } }
    )
    expect(result.current.progress).toBeNull()
    expect(result.current.isCompleted('example-one')).toBe(true)
    rerender({ ids: ['example-one', 'example-one', 'example-two'] })
    expect(result.current.progress).toEqual({ completed: 1, total: 2, rate: 50 })
    rerender({ ids: null })
    expect(result.current.progress).toBeNull()
    rerender({ ids: [] })
    expect(result.current.progress).toEqual({ completed: 0, total: 0, rate: 0 })
    expect(readCompletedExamples()).toEqual(['example-one'])
  })

  it('reads current storage instead of a malformed event and reflects clear without echoing it', () => {
    writeLearningCompletion('example-one')
    const ids = [...catalog, 'example-three']
    const { result, unmount } = renderHook(() => useLearningProgress(ids))
    const setItem = vi.spyOn(localStorage, 'setItem')
    try {
      notifyStorage(learningCompletionStorageKey('example-one'), '{malformed')
      expect(result.current.isCompleted('example-one')).toBe(true)
      expect(result.current.progress).toEqual({ completed: 1, total: 3, rate: 33 })
      localStorage.clear()
      notifyStorage(null)
      expect(result.current.isCompleted('example-one')).toBe(false)
      expect(result.current.progress).toEqual({ completed: 0, total: 3, rate: 0 })
      expect(readCompletedExamples()).toEqual([])
      expect(setItem).not.toHaveBeenCalled()
      act(() => result.current.markAsCompleted('example-two'))
      expect(result.current.isCompleted('example-two')).toBe(true)
      expect(result.current.progress).toEqual({ completed: 1, total: 3, rate: 33 })
    } finally {
      unmount()
      setItem.mockRestore()
    }
  })

  it('retains in-memory progress when native Storage.setItem really throws a quota error', () => {
    const frame = document.createElement('iframe')
    document.body.append(frame)
    const nativeStorage = frame.contentWindow!.localStorage
    vi.stubGlobal('localStorage', nativeStorage)
    vi.stubGlobal('Storage', nativeStorage.constructor)
    nativeStorage.clear()
    const quotaError = new DOMException('Storage quota exceeded', 'QuotaExceededError')
    const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw quotaError
    })
    try {
      expect(localStorage).toBeInstanceOf(Storage)
      expect(() => localStorage.setItem('quota-probe', 'value')).toThrow(quotaError)
      expect(setItem.mock.results).toEqual([{ type: 'throw', value: quotaError }])
      setItem.mockClear()
      const { result, rerender, unmount } = renderHook(({ ids }) => useLearningProgress(ids), {
        initialProps: { ids: catalog },
      })
      act(() => result.current.markAsCompleted('example-one'))
      expect(result.current.storage).toBe('temporary')
      expect(setItem).toHaveBeenCalledWith(
        learningCompletionStorageKey('example-one'),
        expect.any(String)
      )
      expect(setItem.mock.results).toEqual([{ type: 'throw', value: quotaError }])
      expect(result.current.isCompleted('example-one')).toBe(true)
      expect(result.current.progress).toEqual({ completed: 1, total: 2, rate: 50 })
      expect(readCompletedExamples()).toEqual([])

      rerender({ ids: [...catalog, 'example-three'] })
      act(() => result.current.markAsCompleted('example-two'))
      notifyStorage(learningCompletionStorageKey('example-one'), '1')
      expect(result.current.isCompleted('example-one')).toBe(true)
      expect(result.current.isCompleted('example-two')).toBe(true)
      expect(result.current.progress).toEqual({ completed: 2, total: 3, rate: 67 })
      expect(setItem).toHaveBeenCalledOnce()
      unmount()
    } finally {
      setItem.mockRestore()
      vi.unstubAllGlobals()
      frame.remove()
    }
  })

  it('keeps memory-only operations usable when storage cannot be read', () => {
    localStorage.setItem(learningCompletionStorageKey('unreadable'), '1')
    const getItem = vi.spyOn(localStorage, 'getItem').mockImplementation(() => {
      throw new DOMException('Storage denied', 'SecurityError')
    })
    const setItem = vi.spyOn(localStorage, 'setItem')
    try {
      const { result, unmount } = renderHook(() => useLearningProgress(catalog))
      act(() => result.current.markAsCompleted('example-one'))
      expect(result.current.isCompleted('example-one')).toBe(true)
      expect(result.current.progress).toEqual({ completed: 1, total: 2, rate: 50 })
      expect(setItem).not.toHaveBeenCalled()
      unmount()
    } finally {
      getItem.mockRestore()
      setItem.mockRestore()
    }
  })
})
