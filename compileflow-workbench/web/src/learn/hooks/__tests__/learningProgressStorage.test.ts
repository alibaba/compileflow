import { beforeEach, describe, expect, it, vi } from 'vitest'

import {
  learningCompletionStorageKey,
  readCompletedExamples,
  writeLearningCompletion,
} from '../learningProgressStorage'

describe('learningProgressStorage', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it('ignores invalid markers without mutating storage during a read', () => {
    const markerKey = learningCompletionStorageKey('example-one')
    localStorage.setItem(markerKey, '-1')
    expect(readCompletedExamples()).toEqual([])
    expect(localStorage.getItem(markerKey)).toBe('-1')
  })

  it('reads completion markers without writing during a read', () => {
    localStorage.setItem(learningCompletionStorageKey('example-one'), '1')
    localStorage.setItem(learningCompletionStorageKey('example-two'), '1')
    const setItem = vi.spyOn(localStorage, 'setItem')
    try {
      expect(readCompletedExamples()).toEqual(['example-one', 'example-two'])
      expect(setItem).not.toHaveBeenCalled()
    } finally {
      setItem.mockRestore()
    }
  })

  it('stores only one atomic completion marker per example', () => {
    writeLearningCompletion('example-one')
    writeLearningCompletion('example-two')

    expect(localStorage.getItem(learningCompletionStorageKey('example-one'))).toBe('1')
    expect(localStorage.getItem(learningCompletionStorageKey('example-two'))).toBe('1')
    expect(localStorage.length).toBe(2)
    expect(readCompletedExamples()).toEqual(['example-one', 'example-two'])
  })

  it('encodes example identities and ignores malformed marker keys or values', () => {
    const id = 'learn/a:b% c'
    writeLearningCompletion(id)
    localStorage.setItem(learningCompletionStorageKey('bad-value'), '-1')
    localStorage.setItem('compileflow:learning-progress:completed:%ZZ', '1')
    localStorage.setItem('compileflow:learning-progress:completed:', '1')
    expect(readCompletedExamples()).toEqual([id])
  })

  it('rejects invalid completion identities without writing', () => {
    expect(writeLearningCompletion('')).toBe(false)
    expect(writeLearningCompletion('x'.repeat(513))).toBe(false)
    expect(localStorage.length).toBe(0)
  })
})
