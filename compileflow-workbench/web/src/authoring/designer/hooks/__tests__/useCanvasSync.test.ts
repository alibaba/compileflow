import type { Cell, Graph } from '@antv/x6'
import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import type { BaseConnection, BaseNode } from '../../types/flowDefinition'
import { syncGraphSelection, useCanvasSync } from '../useCanvasSync'

function cell(id: string): Cell {
  return { id } as Cell
}

describe('syncGraphSelection', () => {
  it('promotes a UI-only selection to the canonical graph selection', () => {
    const target = cell('target')
    const syncing = { current: false }
    const resetSelection = vi.fn(() => {
      expect(syncing.current).toBe(true)
    })
    const graph = {
      getCellById: () => target,
      getSelectedCells: () => [cell('stale')],
      resetSelection,
    } as unknown as Graph

    syncGraphSelection(graph, syncing, target.id)

    expect(resetSelection).toHaveBeenCalledWith(target)
    expect(syncing.current).toBe(false)
  })

  it('preserves a multi-selection that already contains the UI-selected cell', () => {
    const target = cell('target')
    const resetSelection = vi.fn()
    const graph = {
      getCellById: () => target,
      getSelectedCells: () => [cell('peer'), target],
      resetSelection,
    } as unknown as Graph

    syncGraphSelection(graph, { current: false }, target.id)

    expect(resetSelection).not.toHaveBeenCalled()
  })

  it('does not clear the graph selection when the UI selection is empty', () => {
    const resetSelection = vi.fn()
    const graph = { resetSelection } as unknown as Graph

    syncGraphSelection(graph, { current: false }, null)

    expect(resetSelection).not.toHaveBeenCalled()
  })
})

describe('initial canvas fit lifecycle', () => {
  const node: BaseNode = {
    id: 'task',
    type: 'autoTask',
    position: { x: 10, y: 20 },
    properties: {},
  }

  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  function renderCanvas(initialNodes: BaseNode[], reactStrictMode = false) {
    const zoomToRect = vi.fn()
    const graph = {
      container: { clientWidth: 800, clientHeight: 500 },
      getNodes: () => [],
      getEdges: () => [],
      getCellById: () => null,
      getCells: () => [cell(node.id)],
      getPlugin: () => undefined,
      getContentArea: () => ({ getCenter: () => ({ x: 10, y: 20 }) }),
      addNode: vi.fn(),
      resize: vi.fn(),
      zoomToRect,
      centerPoint: vi.fn(),
    } as unknown as Graph
    const graphRef = { current: graph }
    const syncing = { current: false }
    const connections: BaseConnection[] = []
    const hook = renderHook(
      ({ nodes }) =>
        useCanvasSync(graphRef, syncing, {
          nodes,
          connections,
          selectedNodeId: null,
          selectedEdgeId: null,
          nodeToX6Cell: (value) => ({ id: value.id }),
          connectionToX6Edge: (value) => ({ id: value.id }),
          checkNodeChanged: () => false,
          syncNodeToCell: () => undefined,
          checkEdgeChanged: () => false,
          syncEdgeToCell: () => undefined,
        }),
      { initialProps: { nodes: initialNodes }, reactStrictMode }
    )
    return { ...hook, zoomToRect }
  }

  function flushFit() {
    act(() => {
      vi.advanceTimersToNextFrame()
      vi.advanceTimersToNextFrame()
    })
  }

  it('fits when the first nonempty content arrives after an empty render', () => {
    const { rerender, zoomToRect } = renderCanvas([])
    flushFit()
    expect(zoomToRect).not.toHaveBeenCalled()
    rerender({ nodes: [node] })
    flushFit()
    expect(zoomToRect).toHaveBeenCalledOnce()
  })

  it('reschedules a cancelled initial fit and does not refit on later edits', () => {
    const { rerender, zoomToRect } = renderCanvas([node])
    rerender({ nodes: [{ ...node, name: 'Before first frame' }] })
    flushFit()
    expect(zoomToRect).toHaveBeenCalledOnce()
    rerender({ nodes: [{ ...node, name: 'After first fit' }] })
    flushFit()
    expect(zoomToRect).toHaveBeenCalledOnce()
  })

  it('fits once after StrictMode replays the initial effect', () => {
    const { zoomToRect } = renderCanvas([node], true)
    flushFit()
    expect(zoomToRect).toHaveBeenCalledOnce()
  })
})
