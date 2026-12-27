import { useEffect, useMemo, useReducer } from 'react'

const BOOKMARK_PREFIX = 'compileflow:feedback:favorite:'
const BOOKMARKS_CHANGED_EVENT = 'compileflow:example-bookmarks-changed'

function bookmarkStorageKey(exampleId: string): string {
  return `${BOOKMARK_PREFIX}${encodeURIComponent(exampleId)}`
}

function readExampleBookmarks(exampleIds: readonly string[]): ReadonlySet<string> | null {
  try {
    const storage = window.localStorage
    return new Set(exampleIds.filter((id) => storage.getItem(bookmarkStorageKey(id)) === 'true'))
  } catch {
    return null
  }
}

export function setExampleBookmarked(exampleId: string, bookmarked: boolean): boolean {
  try {
    const storage = window.localStorage
    if (bookmarked) {
      storage.setItem(bookmarkStorageKey(exampleId), 'true')
    } else {
      storage.removeItem(bookmarkStorageKey(exampleId))
    }
  } catch {
    return false
  }

  window.dispatchEvent(new Event(BOOKMARKS_CHANGED_EVENT))
  return true
}

export function useExampleBookmarks(exampleIds: readonly string[]): {
  bookmarkedIds: ReadonlySet<string> | null
  refresh: () => void
} {
  const [revision, refresh] = useReducer((value: number) => value + 1, 0)
  const bookmarkedIds = useMemo(() => readExampleBookmarks(exampleIds), [exampleIds, revision])

  useEffect(() => {
    const syncStorage = (event: StorageEvent) => {
      if (event.key !== null && !event.key.startsWith(BOOKMARK_PREFIX)) return
      try {
        if (event.storageArea && event.storageArea !== window.localStorage) return
      } catch {
        refresh()
        return
      }
      // Storage events can arrive after a newer write; read the current value.
      refresh()
    }

    window.addEventListener(BOOKMARKS_CHANGED_EVENT, refresh)
    window.addEventListener('storage', syncStorage)
    refresh()
    return () => {
      window.removeEventListener(BOOKMARKS_CHANGED_EVENT, refresh)
      window.removeEventListener('storage', syncStorage)
    }
  }, [])

  return { bookmarkedIds, refresh }
}
