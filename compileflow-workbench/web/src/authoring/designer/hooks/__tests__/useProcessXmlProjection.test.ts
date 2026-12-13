import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { useProcessXmlProjection, XML_PROJECTION_DELAY_MS } from '../useProcessXmlProjection'

const serialize = vi.hoisted(() => vi.fn())
vi.mock('../../store/editorSlice', () => ({
  serializeEditorProcess: serialize,
}))

function definition(name: string): UnifiedProcessDefinition {
  return { id: 'flow', code: 'flow', name, type: 'TBBPM', nodes: [], connections: [] }
}

describe('visual XML projection', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    serialize.mockReset()
    serialize.mockImplementation((flow: UnifiedProcessDefinition | null) => ({
      xml: flow?.name ?? '',
      error: flow?.name === 'invalid' ? new Error('Invalid model') : null,
    }))
  })
  afterEach(() => vi.useRealTimers())

  it('coalesces a burst of edits without exposing a stale export', () => {
    const { result, rerender } = renderHook(
      ({ flow }) => useProcessXmlProjection(flow, 'document', false),
      { initialProps: { flow: definition('initial') } }
    )
    expect(result.current.exportXml).toBe('initial')
    for (let i = 0; i < 10; i++) {
      rerender({ flow: definition('edit ' + i) })
      act(() => {
        vi.advanceTimersByTime(20)
      })
      expect(result.current.exportXml).toBeUndefined()
    }
    expect(serialize).toHaveBeenCalledOnce()
    act(() => {
      vi.advanceTimersByTime(XML_PROJECTION_DELAY_MS)
    })
    expect(serialize).toHaveBeenCalledTimes(2)
    expect(result.current.exportXml).toBe('edit 9')
  })

  it('materializes immediately for XML visibility and conflict recovery', () => {
    const { result, rerender } = renderHook(
      ({ flow, eager }) => useProcessXmlProjection(flow, 'document', eager),
      { initialProps: { flow: definition('initial'), eager: false } }
    )
    const changed = definition('latest')
    rerender({ flow: changed, eager: false })
    expect(result.current.xml).toBe('initial')
    rerender({ flow: changed, eager: true })
    expect(result.current.exportXml).toBe('latest')
    act(() => {
      vi.advanceTimersByTime(XML_PROJECTION_DELAY_MS)
    })
    expect(serialize).toHaveBeenCalledTimes(2)
  })

  it('never projects the previous document and suppresses stale validation errors', () => {
    const { result, rerender } = renderHook(
      ({ flow, documentId }) => useProcessXmlProjection(flow, documentId, false),
      { initialProps: { flow: definition('invalid'), documentId: 'first' } }
    )
    expect(result.current.error?.message).toBe('Invalid model')
    rerender({ flow: definition('fix'), documentId: 'first' })
    expect(result.current.error).toBeNull()
    expect(result.current.exportXml).toBeUndefined()
    rerender({ flow: definition('replacement'), documentId: 'second' })
    expect(result.current.exportXml).toBe('replacement')
    act(() => {
      vi.advanceTimersByTime(XML_PROJECTION_DELAY_MS)
    })
    expect(result.current.xml).toBe('replacement')
    expect(serialize).toHaveBeenCalledTimes(2)
  })
})
