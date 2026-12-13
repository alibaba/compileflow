import type { Cell, Graph } from '@antv/x6'
import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import type { BaseConnection, BaseNode } from '@/shared/processes/types/flowDefinition'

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
      on: vi.fn(),
      off: vi.fn(),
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
    'restores the selected %s and only necessary edge tools when its cell is replaced',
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
        on: vi.fn(),
        off: vi.fn(),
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
      expect(original.addTools).toHaveBeenCalledTimes(kind === 'edge' ? 1 : 0)
      if (kind === 'edge') {
        expect(original.addTools).toHaveBeenCalledWith([
          'source-arrowhead',
          'target-arrowhead',
          {
            name: 'vertices',
            args: {
              modifiers: 'shift',
              snapRadius: 10,
              removeRedundancies: false,
              stopPropagation: true,
              attrs: {
                r: 6,
                fill: 'var(--color-primary)',
                stroke: 'var(--color-bg-container)',
                'stroke-width': 2,
                cursor: 'move',
              },
              processHandle: expect.any(Function),
            },
          },
        ])
      }
      selected.add(peerCell)
      rerender({ nodes: [{ ...node, type: 'scriptTask' }, peer] })
      const replacement = cells.get(selectedId)!
      expect(replacement).not.toBe(original)
      expect(selected).toEqual(new Set([peerCell, replacement]))
      expect(replacement.addTools).toHaveBeenCalledTimes(kind === 'edge' ? 1 : 0)
      // Unrelated definition edits must not rebuild tools or discard multi-selection.
      rerender({ nodes: [{ ...node, type: 'scriptTask', name: 'Updated' }, peer] })
      expect(selected).toEqual(new Set([peerCell, replacement]))
      expect(replacement.addTools).toHaveBeenCalledTimes(kind === 'edge' ? 1 : 0)
    }
  )
})

describe('incremental canonical reconciliation', () => {
  it('skips unchanged records, invalidates live edits, and repairs replaced cells and complete data', () => {
    type StubCell = { id: string; shape: string; isNode: () => boolean; isEdge: () => boolean }
    const nodes = Array.from({ length: 1000 }, (_, i): BaseNode => ({
      id: 'task' + i,
      type: 'scriptTask',
      name: 'Task ' + i,
      position: { x: i * 200, y: 0 },
      properties: {},
    }))
    const connections = Array.from({ length: 999 }, (_, i): BaseConnection => ({
      id: 'edge' + i,
      sourceId: 'task' + i,
      targetId: 'task' + (i + 1),
    }))
    const cells = new Map<string, StubCell>()
    const make = (id: string, shape: string, node: boolean) => ({
      id,
      shape,
      isNode: () => node,
      isEdge: () => !node,
    })
    let invalidate: ((args: { cell: StubCell; key: string }) => void) | undefined
    const graph = {
      container: { clientWidth: 800, clientHeight: 500 },
      getNodes: () => [...cells.values()].filter((cell) => cell.isNode()),
      getEdges: () => [...cells.values()].filter((cell) => cell.isEdge()),
      getSelectedCells: () => [],
      getCellById: (id: string) => cells.get(id),
      addNode: vi.fn(({ id, shape }: { id: string; shape: string }) =>
        cells.set(id, make(id, shape, true))
      ),
      addEdge: vi.fn(({ id }: { id: string }) => cells.set(id, make(id, 'edge', false))),
      removeCell: vi.fn((cell: StubCell) => cells.delete(cell.id)),
      on: vi.fn((_event: string, fn: typeof invalidate) => {
        invalidate = fn
      }),
      off: vi.fn(),
      getCells: () => [...cells.values()],
      getPlugin: () => undefined,
      getContentArea: () => ({ getCenter: () => ({ x: 0, y: 0 }) }),
      resize: vi.fn(),
      zoomToRect: vi.fn(),
      centerPoint: vi.fn(),
    } as unknown as Graph
    const projection = vi.fn((node: BaseNode) => ({ id: node.id, shape: node.type }))
    const nodeChanged = vi.fn(() => false)
    const nodeSync = vi.fn()
    const edgeChanged = vi.fn(() => false)
    const ref = { current: graph }
    const syncing = { current: false }
    const hook = renderHook(
      ({ records, edges }) =>
        useCanvasSync(ref, syncing, {
          nodes: records,
          connections: edges,
          selectedNodeId: null,
          selectedEdgeId: null,
          nodeToX6Cell: projection,
          connectionToX6Edge: (edge) => ({ id: edge.id }),
          checkNodeChanged: nodeChanged,
          syncNodeToCell: nodeSync,
          checkEdgeChanged: edgeChanged,
          syncEdgeToCell: vi.fn(),
        }),
      { initialProps: { records: nodes, edges: connections } }
    )
    expect(projection).toHaveBeenCalledTimes(1000)
    projection.mockClear()
    const edited = [...nodes]
    edited[500] = { ...nodes[500], name: 'Renamed' }
    hook.rerender({ records: edited, edges: connections })
    expect(projection).toHaveBeenCalledTimes(1)
    expect(nodeChanged).toHaveBeenCalledTimes(1)
    expect(edgeChanged).not.toHaveBeenCalled()
    // An unrendered property still belongs to the full canonical cell data.
    const dataChanged = [...edited]
    dataChanged[500] = { ...edited[500], properties: { custom: 'new' } }
    hook.rerender({ records: dataChanged, edges: connections })
    expect(nodeSync).toHaveBeenCalledWith(cells.get('task500'), dataChanged[500])
    projection.mockClear()
    nodeSync.mockClear()
    invalidate?.({ cell: cells.get('task800')!, key: 'position' })
    invalidate?.({ cell: cells.get('edge600')!, key: 'vertices' })
    invalidate?.({ cell: cells.get('task900')!, key: 'tools' })
    // Same canonical reference, but a live cell change requires rechecking.
    hook.rerender({ records: [...dataChanged], edges: connections })
    expect(projection).toHaveBeenCalledTimes(1)
    expect(nodeSync).toHaveBeenCalledWith(cells.get('task800'), dataChanged[800])
    expect(edgeChanged).toHaveBeenCalledTimes(1)
    // Structural repair never relies on cached IDs.
    cells.delete('edge2')
    cells.set('task30', make('task30', 'old-shape', true))
    hook.rerender({ records: [...dataChanged], edges: connections })
    expect(cells.get('task30')?.shape).toBe('scriptTask')
    expect(cells.has('edge2')).toBe(true)
    hook.unmount()
    expect(graph.off).toHaveBeenCalledWith('cell:change:*', expect.any(Function))
  })
})
