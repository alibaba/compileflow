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
    const graphNodes: Array<{ id: string; isNode: () => boolean }> = []
    const graph = {
      container: { clientWidth: 800, clientHeight: 500 },
      getNodes: () => graphNodes,
      getEdges: () => [],
      getSelectedCells: () => [],
      getCellById: (id: string) => graphNodes.find((candidate) => candidate.id === id) ?? null,
      getCells: () => graphNodes,
      getPlugin: () => undefined,
      getContentArea: () => ({ getCenter: () => ({ x: 10, y: 20 }) }),
      addNode: vi.fn(({ id }: { id: string }) => {
        graphNodes.push({ id, isNode: () => true })
      }),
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
    return { ...hook, graph, zoomToRect }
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

  it('preserves the viewport when the first node was already added by a canvas gesture', () => {
    const { graph, rerender, zoomToRect } = renderCanvas([])
    flushFit()
    graph.addNode({ id: node.id })
    rerender({ nodes: [node] })
    flushFit()
    expect(zoomToRect).not.toHaveBeenCalled()

    rerender({ nodes: [node, { ...node, id: 'second' }] })
    flushFit()
    expect(zoomToRect).not.toHaveBeenCalled()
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

  it.each(['node', 'edge'] as const)(
    'restores the selected %s and its tools when the cell is replaced without changing its ID',
    (kind) => {
      const createCell = (id: string, shape: string, nodeCell: boolean) => ({
        id,
        shape,
        isNode: () => nodeCell,
        isEdge: () => !nodeCell,
        addTools: vi.fn(),
        removeTools: vi.fn(),
      })
      type TestCell = ReturnType<typeof createCell>
      const cells = new Map<string, TestCell>()
      const selected = new Set<TestCell>()
      const connection = { id: 'edge', sourceId: 'task', targetId: 'peer' }
      const connections = [connection]
      const peer = { ...node, id: 'peer' }
      const graph = {
        container: { clientWidth: 800, clientHeight: 500 },
        getNodes: () => [...cells.values()].filter((cell) => cell.isNode()),
        getEdges: () => [...cells.values()].filter((cell) => cell.isEdge()),
        getCellById: (id: string) => cells.get(id),
        getSelectedCells: () => [...selected],
        resetSelection: (cell: TestCell) => {
          selected.clear()
          selected.add(cell)
        },
        select: (cell: TestCell) => selected.add(cell),
        addNode: ({ id, shape }: { id: string; shape: string }) => {
          cells.set(id, createCell(id, shape, true))
        },
        addEdge: ({ id }: { id: string }) => cells.set(id, createCell(id, 'edge', false)),
        removeCell: (cell: TestCell) => {
          cells.delete(cell.id)
          selected.delete(cell)
          // X6 removes incident edges and unselects every removed cell.
          if (cell.id === 'task') {
            const edge = cells.get('edge')
            if (edge) selected.delete(edge)
            cells.delete('edge')
          }
        },
        getCells: () => [...cells.values()],
        getPlugin: () => undefined,
        getContentArea: () => ({ getCenter: () => ({ x: 10, y: 20 }) }),
        resize: vi.fn(),
        zoomToRect: vi.fn(),
        centerPoint: vi.fn(),
      } as unknown as Graph
      const graphRef = { current: graph }
      const syncing = { current: false }
      const selectedId = kind === 'node' ? 'task' : 'edge'
      const { rerender } = renderHook(
        ({ nodes }) =>
          useCanvasSync(graphRef, syncing, {
            nodes,
            connections,
            selectedNodeId: kind === 'node' ? selectedId : null,
            selectedEdgeId: kind === 'edge' ? selectedId : null,
            nodeToX6Cell: (value) => ({ id: value.id, shape: value.type }),
            connectionToX6Edge: (value) => ({ id: value.id }),
            checkNodeChanged: () => false,
            syncNodeToCell: () => undefined,
            checkEdgeChanged: () => false,
            syncEdgeToCell: () => undefined,
          }),
        { initialProps: { nodes: [node, peer] } }
      )
      const original = cells.get(selectedId)!
      const peerCell = cells.get('peer')!
      expect(original.addTools).toHaveBeenCalledOnce()
      selected.add(peerCell)
      rerender({ nodes: [{ ...node, type: 'scriptTask' }, peer] })
      const replacement = cells.get(selectedId)!
      expect(replacement).not.toBe(original)
      expect(selected).toEqual(new Set([peerCell, replacement]))
      expect(replacement.addTools).toHaveBeenCalledOnce()
      // Unrelated definition edits must not rebuild tools or discard multi-selection.
      rerender({ nodes: [{ ...node, type: 'scriptTask', name: 'Updated' }, peer] })
      expect(selected).toEqual(new Set([peerCell, replacement]))
      expect(replacement.addTools).toHaveBeenCalledOnce()
    }
  )
})
