import type { Graph } from '@antv/x6'
import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { useGraphStatus } from '../useGraphStatus'

function fakeGraph() {
  const listeners = new Map<string, Set<() => void>>()
  const values = { zoom: 1, nodeCount: 0, edgeCount: 0 }
  const getNodes = vi.fn(() => Array.from({ length: values.nodeCount }))
  const getEdges = vi.fn(() => Array.from({ length: values.edgeCount }))
  const zoom = vi.fn(() => values.zoom)
  const graph = {
    getNodes,
    getEdges,
    zoom,
    on: (event: string, listener: () => void) => {
      if (!listeners.has(event)) listeners.set(event, new Set())
      listeners.get(event)!.add(listener)
    },
    off: (event: string, listener: () => void) => listeners.get(event)?.delete(listener),
  } as unknown as Graph
  const emit = (event: string) => listeners.get(event)?.forEach((listener) => listener())
  return { graph, values, getNodes, getEdges, zoom, emit, listeners }
}

function nextFrame() {
  act(() => {
    vi.advanceTimersToNextFrame()
  })
}

describe('useGraphStatus', () => {
  beforeEach(() => vi.useFakeTimers())
  afterEach(() => vi.useRealTimers())

  it('reads the final structure once for hundreds of reconciliation events', () => {
    const source = fakeGraph()
    const { result } = renderHook(() => useGraphStatus(source.graph))
    source.getNodes.mockClear()
    source.getEdges.mockClear()
    source.zoom.mockClear()
    act(() => {
      for (let i = 0; i < 500; i++) {
        source.values.nodeCount++
        source.emit('node:added')
        if (i > 0) {
          source.values.edgeCount++
          source.emit('edge:added')
        }
      }
    })
    expect(source.getNodes).not.toHaveBeenCalled()
    expect(source.getEdges).not.toHaveBeenCalled()
    nextFrame()
    expect(result.current).toEqual({ zoom: 1, nodeCount: 500, edgeCount: 499 })
    expect(source.getNodes).toHaveBeenCalledTimes(1)
    expect(source.getEdges).toHaveBeenCalledTimes(1)
    expect(source.zoom).not.toHaveBeenCalled()
    act(() => {
      source.values.nodeCount--
      source.values.edgeCount--
      source.emit('node:removed')
      source.emit('edge:removed')
    })
    nextFrame()
    expect(result.current).toEqual({ zoom: 1, nodeCount: 499, edgeCount: 498 })
  })

  it('updates the camera scale without enumerating any nodes or edges', () => {
    const source = fakeGraph()
    source.values.nodeCount = 500
    source.values.edgeCount = 499
    const { result } = renderHook(() => useGraphStatus(source.graph))
    source.getNodes.mockClear()
    source.getEdges.mockClear()
    source.zoom.mockClear()
    act(() => {
      for (let i = 1; i <= 100; i++) {
        source.values.zoom = 1 + i / 100
        source.emit('scale')
      }
    })
    nextFrame()
    expect(result.current).toEqual({ zoom: 2, nodeCount: 500, edgeCount: 499 })
    expect(source.getNodes).not.toHaveBeenCalled()
    expect(source.getEdges).not.toHaveBeenCalled()
    expect(source.zoom).toHaveBeenCalledTimes(1)
  })

  it('cancels a pending update and detaches listeners when the graph changes', () => {
    const previous = fakeGraph()
    previous.values.nodeCount = 100
    const replacement = fakeGraph()
    replacement.values.nodeCount = 3
    replacement.values.edgeCount = 2
    const { result, rerender, unmount } = renderHook(
      ({ graph }: { graph: Graph | null }) => useGraphStatus(graph),
      {
        initialProps: { graph: previous.graph as Graph | null },
      }
    )
    previous.getNodes.mockClear()
    act(() => previous.emit('node:added'))
    rerender({ graph: replacement.graph })
    nextFrame()
    expect(previous.getNodes).not.toHaveBeenCalled()
    expect([...previous.listeners.values()].every((listeners) => listeners.size === 0)).toBe(true)
    expect(result.current).toEqual({ zoom: 1, nodeCount: 3, edgeCount: 2 })
    rerender({ graph: null })
    expect(result.current).toEqual({ zoom: 1, nodeCount: 0, edgeCount: 0 })
    unmount()
    expect([...replacement.listeners.values()].every((listeners) => listeners.size === 0)).toBe(
      true
    )
  })
})
