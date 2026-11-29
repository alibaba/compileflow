import { useCallback, useEffect, useMemo, useRef, useState } from 'react'

import {
  type LearningProgress,
  readLearningProgress,
  writeLearningProgress,
} from './learningProgressStorage'

function createInitialProgress(): LearningProgress {
  return {
    completedExamples: [],
    totalExamples: 0,
    lastAccessTime: Date.now(),
  }
}

function readStoredProgress(): LearningProgress {
  return readLearningProgress() ?? createInitialProgress()
}

export const useLearningProgress = () => {
  const [progress, setProgress] = useState<LearningProgress>(readStoredProgress)
  const lastCommittedProgress = useRef(progress)

  useEffect(() => {
    // The initial snapshot already came from storage; only persist committed updates.
    if (progress === lastCommittedProgress.current) return
    writeLearningProgress(progress)
    lastCommittedProgress.current = progress
  }, [progress])

  const markAsCompleted = useCallback((exampleId: string) => {
    const lastAccessTime = Date.now()
    setProgress((current) => {
      const completedExamples = current.completedExamples.includes(exampleId)
        ? current.completedExamples
        : [...current.completedExamples, exampleId]

      return {
        ...current,
        completedExamples,
        lastAccessTime,
      }
    })
  }, [])

  const isCompleted = useCallback(
    (exampleId: string) => {
      return progress.completedExamples.includes(exampleId)
    },
    [progress.completedExamples]
  )

  const getCompletionRate = useCallback(() => {
    if (progress.totalExamples === 0) return 0
    return Math.round((progress.completedExamples.length / progress.totalExamples) * 100)
  }, [progress.completedExamples.length, progress.totalExamples])

  const setTotalExamples = useCallback((total: number) => {
    setProgress((current) => ({
      ...current,
      totalExamples: total,
    }))
  }, [])

  const resetProgress = useCallback(() => {
    const lastAccessTime = Date.now()
    setProgress((current) => ({
      completedExamples: [],
      totalExamples: current.totalExamples,
      lastAccessTime,
    }))
  }, [])

  return useMemo(
    () => ({
      progress,
      markAsCompleted,
      isCompleted,
      getCompletionRate,
      setTotalExamples,
      resetProgress,
    }),
    [getCompletionRate, isCompleted, markAsCompleted, progress, resetProgress, setTotalExamples]
  )
}
