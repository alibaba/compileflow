import { renderHook } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import type { Example } from '@/shared/contracts'

import { useExampleFilter } from '../useExampleFilter'

function example(id: string, name: string, duration: string): Example {
  return {
    id,
    name,
    description: `${name} description`,
    category: 'basics',
    code: '<bpm />',
    documentation: '',
    explanation: '',
    level: 0,
    difficulty: 1,
    duration,
    keyConcepts: [],
    modelType: 'TBBPM',
    nextSteps: '',
    overview: '',
    tags: [],
    whatYouWillLearn: [],
  }
}

describe('useExampleFilter', () => {
  it('searches the presentation text supplied by the caller', () => {
    const localized = example('parallel', 'TBBPM 并行计算', '12 minutes')
    const { result } = renderHook(() =>
      useExampleFilter({
        examples: [localized],
        searchText: '并行',
        sortBy: 'name',
      })
    )

    expect(result.current).toEqual([localized])
  })

  it('keeps canonical text searchable while displaying localized examples', () => {
    const source = example('parallel', 'TBBPM Parallel Computation', '12 minutes')
    const localized = { ...source, name: 'TBBPM 并行计算' }
    const { result } = renderHook(() =>
      useExampleFilter({
        examples: [localized],
        sourceExamples: [source],
        searchText: 'Parallel',
        sortBy: 'name',
      })
    )

    expect(result.current).toEqual([localized])
  })

  it('keeps level filtering and duration sorting when the search contains only whitespace', () => {
    const examples = [
      example('ten', 'Ten', '10 minutes'),
      { ...example('advanced', 'Advanced', '1 minute'), level: 3 },
      example('five', 'Five', '5 minutes'),
    ]
    const { result } = renderHook(() =>
      useExampleFilter({
        examples,
        selectedLevel: 0,
        searchText: '  \t  ',
        sortBy: 'duration',
      })
    )

    expect(result.current.map(({ id }) => id)).toEqual(['five', 'ten'])
  })

  it('sorts durations numerically instead of lexicographically', () => {
    const examples = [
      example('ten', 'Ten', '10 minutes'),
      example('five', 'Five', '5 minutes'),
      example('twelve', 'Twelve', '12 minutes'),
    ]
    const { result } = renderHook(() =>
      useExampleFilter({ examples, searchText: '', sortBy: 'duration' })
    )

    expect(result.current.map(({ id }) => id)).toEqual(['five', 'ten', 'twelve'])
  })
})
