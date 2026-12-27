import { z } from 'zod'

const COMPLETION_PREFIX = 'compileflow:learning-progress:completed:'
const exampleIdSchema = z.string().min(1).max(512)

export function learningCompletionStorageKey(exampleId: string): string {
  return COMPLETION_PREFIX + encodeURIComponent(exampleId)
}

export function isValidLearningExampleId(exampleId: string): boolean {
  return exampleIdSchema.safeParse(exampleId).success
}

/** Null means browser storage is unavailable; an empty array means no completed examples. */
export function readCompletedExamples(): string[] | null {
  try {
    const completed = new Set<string>()
    for (let index = 0; index < localStorage.length; index += 1) {
      const key = localStorage.key(index)
      if (!key?.startsWith(COMPLETION_PREFIX) || localStorage.getItem(key) !== '1') continue
      try {
        const id = decodeURIComponent(key.slice(COMPLETION_PREFIX.length))
        if (isValidLearningExampleId(id)) completed.add(id)
      } catch {
        // A malformed foreign key does not invalidate the remaining completion markers.
      }
    }
    return [...completed].sort()
  } catch {
    return null
  }
}

export function isLearningProgressStorageKey(key: string | null): boolean {
  return key === null || key.startsWith(COMPLETION_PREFIX)
}

export function writeLearningCompletion(exampleId: string): boolean {
  if (!isValidLearningExampleId(exampleId)) return false
  try {
    localStorage.setItem(learningCompletionStorageKey(exampleId), '1')
    return true
  } catch {
    return false
  }
}
