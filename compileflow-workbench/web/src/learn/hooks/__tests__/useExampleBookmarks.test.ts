import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { setExampleBookmarked, useExampleBookmarks } from '../useExampleBookmarks'

const key = (id: string) => `compileflow:feedback:favorite:${encodeURIComponent(id)}`

function storageEvent(init: StorageEventInit): StorageEvent {
  const { storageArea, ...values } = init
  const event = new StorageEvent('storage', values)
  Object.defineProperty(event, 'storageArea', { value: storageArea })
  return event
}

beforeEach(() => localStorage.clear())
afterEach(() => vi.restoreAllMocks())

describe('useExampleBookmarks', () => {
  it('projects stored bookmarks onto the current catalog without rewriting other markers', () => {
    const currentId = '目录/example one'
    localStorage.setItem(key(currentId), 'true')
    localStorage.setItem(key('missing'), 'true')
    localStorage.setItem(key('invalid'), 'yes')
    const setItem = vi.spyOn(localStorage, 'setItem')
    const removeItem = vi.spyOn(localStorage, 'removeItem')
    const { result, rerender } = renderHook(({ ids }) => useExampleBookmarks(ids), {
      initialProps: { ids: [currentId, 'invalid'] },
    })

    expect([...result.current.bookmarkedIds!]).toEqual([currentId])
    rerender({ ids: [currentId, 'missing', 'invalid'] })
    expect([...result.current.bookmarkedIds!]).toEqual([currentId, 'missing'])
    expect(localStorage.getItem(key('missing'))).toBe('true')
    expect(localStorage.getItem(key('invalid'))).toBe('yes')
    expect(setItem).not.toHaveBeenCalled()
    expect(removeItem).not.toHaveBeenCalled()
  })

  it('updates independent consumers after a successful same-page write and removal', () => {
    const ids = ['one', 'two']
    const first = renderHook(() => useExampleBookmarks(ids))
    const second = renderHook(() => useExampleBookmarks(ids))

    act(() => expect(setExampleBookmarked('one', true)).toBe(true))
    expect(first.result.current.bookmarkedIds?.has('one')).toBe(true)
    expect(second.result.current.bookmarkedIds?.has('one')).toBe(true)

    act(() => expect(setExampleBookmarked('one', false)).toBe(true))
    expect(first.result.current.bookmarkedIds?.has('one')).toBe(false)
    expect(second.result.current.bookmarkedIds?.has('one')).toBe(false)
    expect(localStorage.getItem(key('one'))).toBeNull()
  })

  it('reads current storage for delayed cross-tab events and clear without writing back', () => {
    const ids = ['one']
    const { result } = renderHook(() => useExampleBookmarks(ids))
    localStorage.setItem(key('one'), 'true')
    const setItem = vi.spyOn(localStorage, 'setItem')
    const removeItem = vi.spyOn(localStorage, 'removeItem')

    act(() => {
      window.dispatchEvent(
        storageEvent({
          key: key('one'),
          newValue: 'false',
          storageArea: localStorage,
        })
      )
    })
    expect(result.current.bookmarkedIds?.has('one')).toBe(true)
    localStorage.clear()
    act(() => {
      window.dispatchEvent(storageEvent({ key: null, storageArea: localStorage }))
    })
    expect(result.current.bookmarkedIds?.size).toBe(0)
    expect(setItem).not.toHaveBeenCalled()
    expect(removeItem).not.toHaveBeenCalled()
  })

  it('ignores unrelated keys and session-storage events', () => {
    const ids = ['one']
    const { result } = renderHook(() => useExampleBookmarks(ids))
    localStorage.setItem(key('one'), 'true')
    const getItem = vi.spyOn(localStorage, 'getItem')

    act(() => {
      window.dispatchEvent(storageEvent({ key: 'unrelated', storageArea: localStorage }))
      window.dispatchEvent(storageEvent({ key: key('one'), storageArea: sessionStorage }))
    })
    expect(result.current.bookmarkedIds?.has('one')).toBe(false)
    expect(getItem).not.toHaveBeenCalled()
  })

  it('reports unreadable storage and recovers the real markers on retry', () => {
    const ids = ['one']
    localStorage.setItem(key('one'), 'true')
    const getItem = vi.spyOn(localStorage, 'getItem').mockImplementation(() => {
      throw new DOMException('Blocked', 'SecurityError')
    })
    const { result } = renderHook(() => useExampleBookmarks(ids))
    expect(result.current.bookmarkedIds).toBeNull()

    getItem.mockRestore()
    act(() => result.current.refresh())
    expect(result.current.bookmarkedIds?.has('one')).toBe(true)
  })

  it('handles the localStorage property becoming unavailable during an external event', () => {
    const ids = ['one']
    const storage = window.localStorage
    storage.setItem(key('one'), 'true')
    const { result } = renderHook(() => useExampleBookmarks(ids))
    const getter = vi.spyOn(window, 'localStorage', 'get').mockImplementation(() => {
      throw new DOMException('Blocked', 'SecurityError')
    })

    act(() => {
      window.dispatchEvent(storageEvent({ key: key('one'), storageArea: storage }))
    })
    expect(result.current.bookmarkedIds).toBeNull()
    expect(setExampleBookmarked('one', false)).toBe(false)

    getter.mockRestore()
    act(() => result.current.refresh())
    expect(result.current.bookmarkedIds?.has('one')).toBe(true)
  })
})
