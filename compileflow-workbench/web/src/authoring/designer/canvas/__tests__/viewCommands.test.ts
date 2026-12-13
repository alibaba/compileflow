import type { Graph } from '@antv/x6'
import { describe, expect, it, vi } from 'vitest'

import { fitGraphContent, resetGraphView } from '../graphViewport'
import { executeViewCommand } from '../viewCommands'

vi.mock('../graphViewport', () => ({ fitGraphContent: vi.fn(() => true), resetGraphView: vi.fn() }))

describe('shared canvas view commands', () => {
  it('distinguishes actual size from fit and recenter', () => {
    const graph = { zoom: vi.fn(), zoomTo: vi.fn() } as unknown as Graph
    expect(executeViewCommand(graph, 'zoom-in')).toBe(true)
    expect(executeViewCommand(graph, 'zoom-out')).toBe(true)
    expect(graph.zoom).toHaveBeenNthCalledWith(1, 0.1)
    expect(graph.zoom).toHaveBeenNthCalledWith(2, -0.1)
    expect(executeViewCommand(graph, 'actual-size')).toBe(true)
    expect(graph.zoomTo).toHaveBeenCalledExactlyOnceWith(1)
    expect(executeViewCommand(graph, 'fit')).toBe(true)
    expect(fitGraphContent).toHaveBeenCalledWith(graph)
    expect(executeViewCommand(graph, 'recenter')).toBe(true)
    expect(resetGraphView).toHaveBeenCalledWith(graph)
  })
  it('does not operate a hidden or missing graph', () => {
    const graph = { zoom: vi.fn() } as unknown as Graph
    expect(executeViewCommand(null, 'fit')).toBe(false)
    expect(executeViewCommand(graph, 'zoom-in', false)).toBe(false)
    expect(graph.zoom).not.toHaveBeenCalled()
  })
})
