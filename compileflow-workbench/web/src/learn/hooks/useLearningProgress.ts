import { useCallback, useEffect, useMemo, useRef, useState } from 'react'

import {
  isLearningProgressStorageKey,
  isValidLearningExampleId,
  readCompletedExamples,
  writeLearningCompletion,
} from './learningProgressStorage'

type ProgressState = {
  completedExamples: string[]
  storage: 'available' | 'unreadable' | 'temporary'
}

function readProgress(previous: string[] = []): ProgressState {
  const stored = readCompletedExamples()
  return { completedExamples: stored ?? previous, storage: stored ? 'available' : 'unreadable' }
}

export const useLearningProgress = (exampleIds: readonly string[] | null) => {
  const [state, setState] = useState(() => readProgress())
  const { completedExamples, storage } = state
  const currentState = useRef(state)
  const commit = useCallback((next: ProgressState) => {
    currentState.current = next
    setState(next)
  }, [])

  useEffect(() => {
    const syncProgress = () => {
      if (currentState.current.storage !== 'temporary')
        commit(readProgress(currentState.current.completedExamples))
    }
    const onStorage = (event: StorageEvent) => {
      if (!isLearningProgressStorageKey(event.key)) return
      try {
        if (event.storageArea && event.storageArea !== localStorage) return
      } catch {
        return
      }
      // Read the stored markers, never a delayed event's old value.
      syncProgress()
    }
    window.addEventListener('storage', onStorage)
    syncProgress()
    return () => window.removeEventListener('storage', onStorage)
  }, [commit])

  const markAsCompleted = useCallback(
    (exampleId: string) => {
      if (!isValidLearningExampleId(exampleId)) return
      const before = currentState.current.storage === 'temporary' ? null : readCompletedExamples()
      const current = before ?? currentState.current.completedExamples
      const fallback = [...new Set([...current, exampleId])].sort()
      // Commands run once outside React state updaters; separate keys cannot overwrite another example.
      if (!before || !writeLearningCompletion(exampleId)) {
        commit({ completedExamples: fallback, storage: 'temporary' })
        return
      }
      // Reconcile any completion another tab committed during this write.
      const after = readCompletedExamples()
      commit({ completedExamples: after ?? fallback, storage: after ? 'available' : 'temporary' })
    },
    [commit]
  )

  const isCompleted = useCallback(
    (exampleId: string) => completedExamples.includes(exampleId),
    [completedExamples]
  )
  const progress = useMemo(() => {
    if (exampleIds === null || storage === 'unreadable') return null
    const available = new Set(exampleIds)
    const completed = completedExamples.filter((id) => available.has(id)).length
    const total = available.size
    return { completed, total, rate: total === 0 ? 0 : Math.round((completed / total) * 100) }
  }, [completedExamples, exampleIds, storage])

  return useMemo(
    () => ({ progress, markAsCompleted, isCompleted, storage }),
    [isCompleted, markAsCompleted, progress, storage]
  )
}
