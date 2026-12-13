import type { Cell, Edge, Graph, Node } from '@antv/x6'
import { configureStore, type UnknownAction } from '@reduxjs/toolkit'
import { describe, expect, it } from 'vitest'

import { type AppDispatch, store, UndoActionCreators } from '@/app/store'

import { syncGraphSelection } from '../../hooks/useCanvasSync'
import { deleteConnection, loadOperateProcess, updateConnection } from '../../store/editorSlice'
import uiReducer, { setSidePanelsCollapsed } from '../../store/uiSlice'
import {
  ownedGraphDispatch,
  registerEdgeGeometryEvents,
  registerSelectionEvents,
  registerSelectionSync,
  selectionMoveConnections,
  selectionMoveRoots,
  selectionMoveTargets,
} from '../graphEvents'

let geometryDocument = 0

interface EdgeGeometryFixtureEvent {
  edge: Edge
  options: { selection?: boolean }
  name?: string
}

function edgeGeometryFixture(
  gesture: 'path' | 'vertex' = 'path',
  initial = [
    { x: 160, y: 100 },
    { x: 320, y: 100 },
  ]
) {
  const documentId = `geometry-document-${++geometryDocument}`
  const flow = {
    id: documentId,
    code: documentId,
    name: 'Geometry',
    type: 'TBBPM' as const,
    nodes: [
      { id: 'a', type: 'autoTask' as const, position: { x: 0, y: 0 }, properties: {} },
      { id: 'b', type: 'autoTask' as const, position: { x: 400, y: 0 }, properties: {} },
    ],
    connections: [
      {
        id: 'route',
        sourceId: 'a',
        targetId: 'b',
        name: 'Approved',
        condition: 'approved',
        waypoints: initial,
      },
    ],
  }
  store.dispatch(loadOperateProcess.pending(documentId, flow.code))
  store.dispatch(
    loadOperateProcess.fulfilled(
      { flow, operateProcessCode: flow.code, revision: 'revision-1', warnings: [] },
      documentId,
      flow.code
    )
  )
  store.dispatch(UndoActionCreators.clearHistory())

  const handlers = new Map<string, (event: EdgeGeometryFixtureEvent) => void>()
  let vertices = initial.map((point) => ({ ...point }))
  const emit = (event: string, options: { selection?: boolean } = {}, name?: string) =>
    handlers.get(event)?.({ edge, options, name })
  const edge = {
    id: 'route',
    getVertices: () => vertices,
    stopBatch: vi.fn((name: string) => emit('edge:batch:stop', {}, name)),
    setVertices: vi.fn((points: { x: number; y: number }[]) => {
      vertices = points.map((point) => ({ ...point }))
      emit('edge:change:vertices')
    }),
  } as unknown as Edge
  let liveEdge: Edge | undefined = edge
  const edgeView = { cell: edge, showTools: vi.fn() }
  const graph = {
    container: document.body,
    disposed: false,
    model: {},
    view: { delegateEvents: vi.fn() },
    on: (name: string, handler: (event: EdgeGeometryFixtureEvent) => void) =>
      handlers.set(name, handler),
    getCellById: () => liveEdge,
    findViewByCell: vi.fn(() => edgeView),
    getSelectedCells: vi.fn<() => Cell[]>(() => []),
  }
  const isSyncingRef = { current: false }
  const dispatch = vi.fn((action: UnknownAction) => store.dispatch(action))
  const cleanup = registerEdgeGeometryEvents(graph as unknown as Graph, {
    dispatch,
    isSyncingRef,
    readConnection: (id) => {
      const editor = store.getState().editor.present
      const connection = editor.currentProcess?.connections.find((item) => item.id === id)
      return connection ? { connection, scope: editor.connectionScope } : undefined
    },
  })
  return {
    initial,
    edge,
    edgeView,
    graph,
    dispatch,
    isSyncingRef,
    cleanup,
    begin: () => emit(gesture === 'path' ? 'edge:move' : 'edge:batch:start', {}, 'move-vertex'),
    end: () => emit(gesture === 'path' ? 'edge:moved' : 'edge:batch:stop', {}, 'move-vertex'),
    batchStart: (name: string) => emit('edge:batch:start', {}, name),
    batchStop: (name: string) => emit('edge:batch:stop', {}, name),
    preview: (points: { x: number; y: number }[], options: { selection?: boolean } = {}) => {
      vertices = points.map((point) => ({ ...point }))
      emit('edge:change:vertices', options)
    },
    replaceCell: (replacement: Edge | undefined) => {
      liveEdge = replacement
    },
    connection: () => store.getState().editor.present.currentProcess!.connections[0],
  }
}

describe.each(['path', 'vertex'] as const)('%s geometry history', (gesture) => {
  it('commits one complete path drag and restores it with one undo and redo', () => {
    const fixture = edgeGeometryFixture(gesture)
    const final = fixture.initial.map(({ x, y }) => ({ x: x + 100, y: y + 60 }))
    fixture.begin()
    for (let step = 1; step <= 10; step += 1) {
      fixture.preview(fixture.initial.map(({ x, y }) => ({ x: x + step * 10, y: y + step * 6 })))
    }
    expect(fixture.dispatch).not.toHaveBeenCalled()
    expect(store.getState().editor.past).toHaveLength(0)
    expect(fixture.connection().waypoints).toEqual(fixture.initial)

    fixture.end()
    fixture.end()
    expect(fixture.dispatch).toHaveBeenCalledTimes(1)
    expect(fixture.dispatch.mock.calls[0][0]).toMatchObject({
      type: updateConnection.type,
      payload: {
        id: 'route',
        expectedScope: store.getState().editor.present.connectionScope,
        updates: { waypoints: final },
      },
    })
    expect(store.getState().editor.past).toHaveLength(1)
    expect(fixture.connection().waypoints).toEqual(final)
    store.dispatch(UndoActionCreators.undo())
    expect(fixture.connection().waypoints).toEqual(fixture.initial)
    store.dispatch(UndoActionCreators.redo())
    expect(fixture.connection().waypoints).toEqual(final)
  })

  it('keeps two consecutive drags independently undoable', () => {
    const fixture = edgeGeometryFixture(gesture)
    const first = fixture.initial.map(({ x, y }) => ({ x: x + 20, y }))
    const second = fixture.initial.map(({ x, y }) => ({ x: x + 40, y }))
    for (const points of [first, second]) {
      fixture.begin()
      fixture.preview(points)
      fixture.end()
    }
    expect(store.getState().editor.past).toHaveLength(2)
    store.dispatch(UndoActionCreators.undo())
    expect(fixture.connection().waypoints).toEqual(first)
    store.dispatch(UndoActionCreators.undo())
    expect(fixture.connection().waypoints).toEqual(fixture.initial)
  })

  it('preserves clean state and redo when a drag returns to its original geometry', () => {
    const fixture = edgeGeometryFixture(gesture)
    store.dispatch(updateConnection({ id: 'route', updates: { name: 'Renamed' } }))
    store.dispatch(UndoActionCreators.undo())
    fixture.begin()
    fixture.preview([{ x: 80, y: 200 }])
    fixture.preview(fixture.initial)
    fixture.end()

    expect(fixture.dispatch).not.toHaveBeenCalled()
    expect(store.getState().editor.present.isModified).toBe(false)
    expect(store.getState().editor.past).toHaveLength(0)
    expect(store.getState().editor.future).toHaveLength(1)
    store.dispatch(UndoActionCreators.redo())
    expect(fixture.connection().name).toBe('Renamed')
  })

  it('persists a discrete geometry change without rewriting connection semantics', () => {
    const fixture = edgeGeometryFixture(gesture)
    fixture.preview([])
    expect(fixture.dispatch).toHaveBeenCalledTimes(1)
    expect(fixture.dispatch.mock.calls[0][0].payload).toEqual({
      id: 'route',
      expectedScope: store.getState().editor.present.connectionScope,
      updates: { waypoints: undefined },
    })
    expect(fixture.connection()).toMatchObject({ name: 'Approved', condition: 'approved' })
    expect(fixture.connection().waypoints).toBeUndefined()
    store.dispatch(UndoActionCreators.undo())
    expect(fixture.connection().waypoints).toEqual(fixture.initial)
  })

  it('lets a selected node movement own its translated edges', () => {
    const fixture = edgeGeometryFixture(gesture)
    fixture.graph.getSelectedCells.mockReturnValue([{ isNode: () => true } as Cell])
    fixture.preview([{ x: 200, y: 160 }], { selection: true })
    expect(fixture.dispatch).not.toHaveBeenCalled()
    fixture.graph.getSelectedCells.mockReturnValue([{ isNode: () => false } as Cell])
    fixture.preview([{ x: 200, y: 160 }], { selection: true })
    expect(fixture.dispatch).toHaveBeenCalledTimes(1)
  })

  it('does not echo canonical geometry synchronization into edit history', () => {
    const fixture = edgeGeometryFixture(gesture)
    fixture.isSyncingRef.current = true
    fixture.preview([{ x: 200, y: 160 }])
    fixture.isSyncingRef.current = false
    expect(fixture.dispatch).not.toHaveBeenCalled()
    expect(store.getState().editor.past).toHaveLength(0)
  })

  it('rejects a drag after its scope changes even if the canonical connection is reused', () => {
    const fixture = edgeGeometryFixture(gesture)
    const source = fixture.connection()
    fixture.begin()
    fixture.preview([{ x: 200, y: 160 }])
    const editor = store.getState().editor.present
    const flow = editor.currentProcess!
    const requestId = `${editor.documentRequestId}-reload`
    store.dispatch(loadOperateProcess.pending(requestId, flow.code))
    store.dispatch(
      loadOperateProcess.fulfilled(
        { flow, operateProcessCode: flow.code, revision: 'revision-2', warnings: [] },
        requestId,
        flow.code
      )
    )
    expect(fixture.connection()).toBe(source)
    expect(store.getState().editor.present.connectionScope).not.toBe(editor.connectionScope)
    fixture.end()

    expect(fixture.dispatch).not.toHaveBeenCalled()
    expect(fixture.edge.getVertices()).toEqual(fixture.initial)
    expect(store.getState().editor.past).toHaveLength(0)
  })

  it('preserves a newer canonical edit in the same scope and removes the stale preview', () => {
    const fixture = edgeGeometryFixture(gesture)
    const scope = store.getState().editor.present.connectionScope
    fixture.begin()
    fixture.preview([{ x: 200, y: 160 }])
    const revised = [{ x: 80, y: 240 }]
    store.dispatch(
      updateConnection({ id: 'route', updates: { condition: 'revised', waypoints: revised } })
    )
    expect(store.getState().editor.present.connectionScope).toBe(scope)
    fixture.end()

    expect(fixture.dispatch).not.toHaveBeenCalled()
    expect(fixture.connection()).toMatchObject({ condition: 'revised', waypoints: revised })
    expect(fixture.edge.getVertices()).toEqual(revised)
    expect(store.getState().editor.past).toHaveLength(1)
  })

  it.each(['removed', 'replaced'] as const)(
    'ignores a late event from a %s edge instance',
    (kind) => {
      const fixture = edgeGeometryFixture(gesture)
      fixture.begin()
      fixture.preview([{ x: 200, y: 160 }])
      fixture.replaceCell(kind === 'removed' ? undefined : ({ id: 'route' } as Edge))
      fixture.end()
      fixture.preview([{ x: 220, y: 180 }])

      expect(fixture.dispatch).not.toHaveBeenCalled()
      expect(fixture.connection().waypoints).toEqual(fixture.initial)
      expect(fixture.edge.setVertices).not.toHaveBeenCalled()
      expect(store.getState().editor.past).toHaveLength(0)
    }
  )

  it('does not recreate a connection deleted while its drag was active', () => {
    const fixture = edgeGeometryFixture(gesture)
    fixture.begin()
    fixture.preview([{ x: 200, y: 160 }])
    store.dispatch(deleteConnection('route'))
    fixture.end()

    expect(fixture.dispatch).not.toHaveBeenCalled()
    expect(store.getState().editor.present.currentProcess?.connections).toEqual([])
    expect(store.getState().editor.past).toHaveLength(1)
  })
})

describe('vertex tool batches', () => {
  it('commits a nested add and multi-frame drag only after the outer batch ends', () => {
    const fixture = edgeGeometryFixture('vertex', [])
    fixture.batchStart('add-vertex')
    fixture.preview([{ x: 200, y: 0 }])
    fixture.begin()
    for (let step = 1; step <= 10; step += 1) {
      fixture.preview([{ x: 200, y: step * 20 }])
    }
    fixture.batchStop('update')
    fixture.end()
    expect(fixture.dispatch).not.toHaveBeenCalled()
    expect(fixture.connection().waypoints).toEqual([])
    expect(store.getState().editor.past).toHaveLength(0)

    fixture.batchStop('add-vertex')
    fixture.batchStop('add-vertex')
    expect(fixture.dispatch).toHaveBeenCalledTimes(1)
    expect(fixture.connection().waypoints).toEqual([{ x: 200, y: 200 }])
    expect(store.getState().editor.past).toHaveLength(1)
    store.dispatch(UndoActionCreators.undo())
    expect(fixture.connection().waypoints).toEqual([])
    store.dispatch(UndoActionCreators.redo())
    expect(fixture.connection().waypoints).toEqual([{ x: 200, y: 200 }])
  })

  it('keeps an explicitly inserted collinear point as one undoable edit', () => {
    const fixture = edgeGeometryFixture('vertex', [])
    fixture.batchStart('add-vertex')
    fixture.preview([{ x: 200, y: 0 }])
    fixture.begin()
    fixture.end()
    fixture.batchStop('add-vertex')

    expect(fixture.dispatch).toHaveBeenCalledTimes(1)
    expect(fixture.connection().waypoints).toEqual([{ x: 200, y: 0 }])
    expect(store.getState().editor.past).toHaveLength(1)
  })

  it('ignores synchronized batches without suppressing later discrete edits', () => {
    const fixture = edgeGeometryFixture('vertex')
    fixture.isSyncingRef.current = true
    fixture.batchStart('add-vertex')
    fixture.begin()
    fixture.preview([{ x: 200, y: 160 }])
    fixture.end()
    fixture.batchStop('add-vertex')
    fixture.isSyncingRef.current = false
    expect(fixture.dispatch).not.toHaveBeenCalled()

    fixture.preview([])
    expect(fixture.dispatch).toHaveBeenCalledTimes(1)
    expect(store.getState().editor.past).toHaveLength(1)
  })
})

describe('interrupted vertex gestures', () => {
  it.each(['mouseup', 'touchend', 'touchcancel'])(
    'preserves undo and the next drag when a removed handle misses %s',
    async (releaseEvent) => {
      const fixture = edgeGeometryFixture('vertex', [{ x: 160, y: 100 }])
      const added = [...fixture.initial, { x: 320, y: 100 }]
      store.dispatch(updateConnection({ id: 'route', updates: { waypoints: added } }))
      fixture.isSyncingRef.current = true
      fixture.edge.setVertices(added)
      fixture.isSyncingRef.current = false

      fixture.begin()
      fixture.preview([{ x: 160, y: 180 }, added[1]])
      store.dispatch(UndoActionCreators.undo())
      fixture.isSyncingRef.current = true
      fixture.edge.setVertices(fixture.connection().waypoints ?? [])
      fixture.isSyncingRef.current = false
      // X6 rebuilt its handles, so the removed handle will not emit batch:stop.
      document.dispatchEvent(new Event(releaseEvent, { bubbles: true }))
      await Promise.resolve()

      expect(fixture.connection().waypoints).toEqual(fixture.initial)
      expect(fixture.edge.getVertices()).toEqual(fixture.initial)
      expect(fixture.dispatch).not.toHaveBeenCalled()
      expect(fixture.graph.findViewByCell).toHaveBeenCalledWith(fixture.edge)
      expect(fixture.edgeView.showTools).toHaveBeenCalledTimes(1)
      const geometryUpdates = vi.mocked(fixture.edge.setVertices).mock.invocationCallOrder
      expect(geometryUpdates[geometryUpdates.length - 1]).toBeLessThan(
        fixture.edgeView.showTools.mock.invocationCallOrder[0]
      )
      expect(fixture.edgeView.showTools.mock.invocationCallOrder[0]).toBeLessThan(
        fixture.graph.view.delegateEvents.mock.invocationCallOrder[0]
      )
      const next = [{ x: 200, y: 220 }]
      fixture.begin()
      fixture.preview(next)
      fixture.end()
      expect(fixture.connection().waypoints).toEqual(next)
      expect(store.getState().editor.past).toHaveLength(1)
      expect(fixture.graph.view.delegateEvents).toHaveBeenCalledTimes(1)
      expect(vi.mocked(fixture.edge.stopBatch).mock.calls.map(([name]) => name)).toEqual([
        'move-vertex',
      ])
      store.dispatch(UndoActionCreators.undo())
      expect(fixture.connection().waypoints).toEqual(fixture.initial)
    }
  )

  it('lets normal nested batches finish before a queued document release', async () => {
    const fixture = edgeGeometryFixture('vertex', [])
    fixture.batchStart('add-vertex')
    fixture.begin()
    fixture.preview([{ x: 200, y: 160 }])
    document.addEventListener(
      'mouseup',
      () => {
        fixture.end()
        fixture.batchStop('add-vertex')
      },
      { once: true }
    )
    document.dispatchEvent(new Event('mouseup', { bubbles: true }))
    await Promise.resolve()
    expect(fixture.dispatch).toHaveBeenCalledTimes(1)
    expect(fixture.edge.stopBatch).not.toHaveBeenCalled()
    expect(fixture.edgeView.showTools).not.toHaveBeenCalled()
    expect(fixture.graph.view.delegateEvents).not.toHaveBeenCalled()
    expect(store.getState().editor.past).toHaveLength(1)
  })

  it.each(['deleted', 'replaced'] as const)(
    'restores graph input after the dragged edge is %s without touching its old tools',
    async (change) => {
      const fixture = edgeGeometryFixture('vertex')
      fixture.batchStart('add-vertex')
      fixture.begin()
      fixture.preview([{ x: 200, y: 160 }])
      if (change === 'deleted') {
        store.dispatch(deleteConnection('route'))
        fixture.replaceCell(undefined)
      } else {
        fixture.replaceCell({ id: fixture.edge.id } as Edge)
      }
      document.dispatchEvent(new Event('mouseup', { bubbles: true }))
      await Promise.resolve()

      expect(fixture.dispatch).not.toHaveBeenCalled()
      if (change === 'deleted') {
        expect(store.getState().editor.present.currentProcess?.connections).toEqual([])
      } else {
        expect(fixture.connection().waypoints).toEqual(fixture.initial)
      }
      expect(fixture.graph.findViewByCell).not.toHaveBeenCalled()
      expect(fixture.edgeView.showTools).not.toHaveBeenCalled()
      expect(fixture.graph.view.delegateEvents).toHaveBeenCalledTimes(1)
      expect(vi.mocked(fixture.edge.stopBatch).mock.calls.map(([name]) => name)).toEqual([
        'move-vertex',
        'add-vertex',
      ])
    }
  )

  it('does not restore tools on a view that belongs to another cell', async () => {
    const fixture = edgeGeometryFixture('vertex')
    fixture.begin()
    fixture.edgeView.cell = { id: fixture.edge.id } as Edge
    document.dispatchEvent(new Event('mouseup', { bubbles: true }))
    await Promise.resolve()

    expect(fixture.graph.findViewByCell).toHaveBeenCalledWith(fixture.edge)
    expect(fixture.edgeView.showTools).not.toHaveBeenCalled()
    expect(fixture.graph.view.delegateEvents).toHaveBeenCalledTimes(1)
  })

  it('does not restore tools or graph input after cleanup during the commit', async () => {
    const fixture = edgeGeometryFixture('vertex')
    fixture.begin()
    fixture.preview([{ x: 200, y: 160 }])
    fixture.dispatch.mockImplementationOnce((action) => {
      store.dispatch(action)
      fixture.cleanup()
      return action
    })
    document.dispatchEvent(new Event('mouseup', { bubbles: true }))
    await Promise.resolve()

    expect(fixture.dispatch).toHaveBeenCalledTimes(1)
    expect(fixture.graph.findViewByCell).not.toHaveBeenCalled()
    expect(fixture.edgeView.showTools).not.toHaveBeenCalled()
    expect(fixture.graph.view.delegateEvents).not.toHaveBeenCalled()
  })

  it('keeps native redundant-point cleanup ahead of the queued release', async () => {
    const fixture = edgeGeometryFixture('vertex', [])
    fixture.batchStart('add-vertex')
    fixture.begin()
    fixture.preview([{ x: 200, y: 0 }])
    document.addEventListener(
      'mouseup',
      () => {
        fixture.preview([])
        fixture.end()
        fixture.batchStop('add-vertex')
      },
      { once: true }
    )
    document.dispatchEvent(new Event('mouseup', { bubbles: true }))
    await Promise.resolve()

    expect(fixture.connection().waypoints).toEqual([])
    expect(fixture.dispatch).not.toHaveBeenCalled()
    expect(fixture.edge.stopBatch).not.toHaveBeenCalled()
    expect(store.getState().editor.past).toHaveLength(0)
  })

  it('releases pending listeners before graph disposal without publishing a preview', async () => {
    const fixture = edgeGeometryFixture('vertex')
    fixture.begin()
    fixture.preview([{ x: 200, y: 160 }])
    document.dispatchEvent(new Event('mouseup', { bubbles: true }))
    fixture.cleanup()
    fixture.cleanup()
    await Promise.resolve()
    document.dispatchEvent(new Event('touchend', { bubbles: true }))
    await Promise.resolve()

    expect(fixture.dispatch).not.toHaveBeenCalled()
    expect(fixture.connection().waypoints).toEqual(fixture.initial)
    expect(fixture.edgeView.showTools).not.toHaveBeenCalled()
    expect(fixture.graph.view.delegateEvents).not.toHaveBeenCalled()
    expect(fixture.edge.stopBatch).toHaveBeenCalledTimes(1)
  })

  it('does not reactivate a graph disposed before the release event', async () => {
    const fixture = edgeGeometryFixture('vertex')
    fixture.begin()
    fixture.preview([{ x: 200, y: 160 }])
    fixture.graph.disposed = true
    document.dispatchEvent(new Event('mouseup', { bubbles: true }))
    document.dispatchEvent(new Event('touchend', { bubbles: true }))
    await Promise.resolve()

    expect(fixture.dispatch).not.toHaveBeenCalled()
    expect(fixture.edge.stopBatch).not.toHaveBeenCalled()
    expect(fixture.edgeView.showTools).not.toHaveBeenCalled()
    expect(fixture.graph.view.delegateEvents).not.toHaveBeenCalled()
  })
})

describe('graph document ownership', () => {
  it('ignores deferred selection and mutation events after the graph loses ownership', () => {
    const dispatch = vi.fn()
    let current = true
    const publish = ownedGraphDispatch(dispatch, () => current)
    publish({ type: 'ui/selectNode', payload: 'task' })
    current = false
    publish({ type: 'ui/selectNode', payload: null })
    publish({ type: 'editor/deleteNode', payload: 'task' })
    expect(dispatch).toHaveBeenCalledTimes(1)
  })
})

function selectionFixture() {
  const handlers = new Map<string, (event: unknown) => void>()
  const localStore = configureStore({ reducer: { ui: uiReducer } })
  const cells = ['a', 'b', 'c', 'edge-a', 'edge-b', 'edge-c'].map(
    (id) =>
      ({
        id,
        isNode: () => !id.startsWith('edge-'),
        isEdge: () => id.startsWith('edge-'),
      }) as unknown as Cell
  )
  let selected: Cell[] = []
  const isSyncingRef = { current: false }
  const setSelection = (next: Cell[]) => {
    selected = next
    handlers.get('selection:changed')?.({ selected })
  }
  const graph = {
    on: (name: string, handler: (event: unknown) => void) => handlers.set(name, handler),
    getCellById: (id: string) => cells.find((cell) => cell.id === id),
    getSelectedCells: () => selected,
    resetSelection: (cell: Cell) => setSelection([cell]),
  } as unknown as Graph
  const connections = {
    current: cells
      .filter((cell) => cell.isEdge())
      .map(({ id }) => ({ id, sourceId: 'a', targetId: 'b' })),
  }
  registerSelectionEvents(graph, localStore.dispatch, connections)
  registerSelectionSync(graph, localStore.dispatch, connections, isSyncingRef)
  const reconcile = () => {
    const { selectedNodeId, selectedEdgeId } = localStore.getState().ui
    syncGraphSelection(graph, isSyncingRef, selectedNodeId ?? selectedEdgeId)
  }
  return {
    click: (id: string, modifier?: 'ctrlKey' | 'metaKey') => {
      const cell = cells.find((candidate) => candidate.id === id)!
      const kind = cell.isNode() ? 'node' : 'edge'
      const event = {
        e: { ctrlKey: modifier === 'ctrlKey', metaKey: modifier === 'metaKey' },
        [kind]: cell,
      }
      handlers.get(`${kind}:mousedown`)?.(event)
      // X6 changes selection on mouseup, before it publishes the cell click.
      setSelection(
        modifier
          ? selected.includes(cell)
            ? selected.filter((candidate) => candidate !== cell)
            : [...selected, cell]
          : [cell]
      )
      handlers.get(`${kind}:click`)?.(event)
      reconcile()
    },
    selectGroup: (ids: string[]) => {
      setSelection(ids.map((id) => cells.find((cell) => cell.id === id)!))
      reconcile()
    },
    selectedIds: () => selected.map((cell) => cell.id),
    primaryId: () => {
      const { selectedNodeId, selectedEdgeId } = localStore.getState().ui
      return selectedNodeId ?? selectedEdgeId
    },
  }
}

describe('pointer selection toggles', () => {
  it.each(['node', 'edge'] as const)('keeps an ordinary %s click as a single selection', (kind) => {
    const fixture = selectionFixture()
    const prefix = kind === 'edge' ? 'edge-' : ''
    fixture.click(`${prefix}a`)
    fixture.click(`${prefix}b`)
    expect(fixture.selectedIds()).toEqual([`${prefix}b`])
    expect(fixture.primaryId()).toBe(`${prefix}b`)
  })

  describe.each(['ctrlKey', 'metaKey'] as const)('%s', (modifier) => {
    it.each(['node', 'edge'] as const)(
      'adds a %s, removes either member, and clears the last selection without reselecting it',
      (kind) => {
        const fixture = selectionFixture()
        const prefix = kind === 'edge' ? 'edge-' : ''
        const a = `${prefix}a`,
          b = `${prefix}b`
        fixture.click(a)
        fixture.click(b, modifier)
        expect(fixture.selectedIds()).toEqual([a, b])
        expect(fixture.primaryId()).toBe(b)
        fixture.click(a, modifier)
        expect(fixture.selectedIds()).toEqual([b])
        expect(fixture.primaryId()).toBe(b)
        fixture.click(b, modifier)
        expect(fixture.selectedIds()).toEqual([])
        expect(fixture.primaryId()).toBeNull()
      }
    )

    it.each(['node', 'edge'] as const)(
      'keeps the inspector inside the remaining group after removing its primary %s',
      (kind) => {
        const fixture = selectionFixture()
        const prefix = kind === 'edge' ? 'edge-' : ''
        const a = `${prefix}a`,
          b = `${prefix}b`,
          c = `${prefix}c`
        fixture.click(a)
        fixture.click(b, modifier)
        fixture.click(c, modifier)
        expect(fixture.primaryId()).toBe(c)
        fixture.click(c, modifier)
        expect(fixture.selectedIds()).toEqual([a, b])
        expect(fixture.primaryId()).toBe(a)
      }
    )

    it('keeps mixed node and edge toggles in sync with the inspector', () => {
      const fixture = selectionFixture()
      fixture.click('a')
      fixture.click('edge-a', modifier)
      fixture.click('b', modifier)
      expect(fixture.selectedIds()).toEqual(['a', 'edge-a', 'b'])
      expect(fixture.primaryId()).toBe('b')
      fixture.click('a', modifier)
      expect(fixture.selectedIds()).toEqual(['edge-a', 'b'])
      expect(fixture.primaryId()).toBe('edge-a')
      fixture.click('edge-a', modifier)
      expect(fixture.selectedIds()).toEqual(['b'])
      expect(fixture.primaryId()).toBe('b')
      fixture.click('b', modifier)
      expect(fixture.selectedIds()).toEqual([])
      expect(fixture.primaryId()).toBeNull()
    })
  })

  it('uses the first member of a programmatic group instead of a stale inspector selection', () => {
    const fixture = selectionFixture()
    fixture.click('c')
    fixture.selectGroup(['a', 'b'])
    expect(fixture.selectedIds()).toEqual(['a', 'b'])
    expect(fixture.primaryId()).toBe('a')
  })
})

describe('canvas edge selection', () => {
  it.each(['node', 'edge'])('opens editing explicitly on %s double-click', (kind) => {
    const handlers = new Map<string, (event: unknown) => void>()
    const connection = { id: 'edge-1', sourceId: 'start', targetId: 'end' }
    const cell = {
      id: kind === 'node' ? 'start' : connection.id,
      isNode: () => kind === 'node',
      isEdge: () => kind === 'edge',
    }
    const graph = {
      on: (name: string, handler: (event: unknown) => void) => handlers.set(name, handler),
      getSelectedCells: () => [cell],
    } as unknown as Graph
    const store = configureStore({ reducer: { ui: uiReducer } })
    registerSelectionEvents(graph, store.dispatch as AppDispatch, { current: [connection] })
    store.dispatch(setSidePanelsCollapsed({ left: true, right: true }))
    const event = { node: cell, edge: cell }
    handlers.get(`${kind}:click`)?.(event)
    expect(store.getState().ui.rightPanelCollapsed).toBe(true)
    handlers.get(`${kind}:dblclick`)?.(event)
    expect(store.getState().ui.rightPanelCollapsed).toBe(false)
    expect(store.getState().ui.rightPanelTab).toBe(kind === 'node' ? 'properties' : 'edge')
  })

  it.each(['edge:click', 'selection:changed'])(
    'keeps the edge properties selected after %s',
    (eventName) => {
      const handlers = new Map<string, (event: unknown) => void>()
      const connection = { id: 'edge-1', sourceId: 'start', targetId: 'end' }
      const edge = { id: connection.id, isNode: () => false, isEdge: () => true }
      const graph = {
        on: (name: string, handler: (event: unknown) => void) => handlers.set(name, handler),
        getSelectedCells: () => [edge],
      } as unknown as Graph
      const store = configureStore({ reducer: { ui: uiReducer } })
      const connections = { current: [connection] }
      registerSelectionEvents(graph, store.dispatch as AppDispatch, connections)
      registerSelectionSync(graph, store.dispatch as AppDispatch, connections, { current: false })

      handlers.get(eventName)?.({ edge, selected: [edge] })

      expect(store.getState().ui.selectedEdgeId).toBe(connection.id)
      expect(store.getState().ui.selectedNodeId).toBeNull()
      expect(store.getState().ui.rightPanelTab).toBe('edge')
    }
  )
})

describe('pointer selection before dragging', () => {
  it('selects an unselected node on pointer down so stale selected nodes do not follow its drag', () => {
    const handlers = new Map<string, (event: unknown) => void>()
    const node = { id: 'target' } as Node
    const resetSelection = vi.fn()
    const graph = {
      on: (name: string, handler: (event: unknown) => void) => handlers.set(name, handler),
      getSelectedCells: () => [{ id: 'stale' }],
      resetSelection,
    } as unknown as Graph
    const store = configureStore({ reducer: { ui: uiReducer } })

    registerSelectionEvents(graph, store.dispatch as AppDispatch, { current: [] })
    handlers.get('node:mousedown')?.({ e: { ctrlKey: false, metaKey: false }, node })

    expect(resetSelection).toHaveBeenCalledWith(node)
  })

  it('preserves the current group during additive selection', () => {
    const handlers = new Map<string, (event: unknown) => void>()
    const resetSelection = vi.fn()
    const graph = {
      on: (name: string, handler: (event: unknown) => void) => handlers.set(name, handler),
      getSelectedCells: () => [],
      resetSelection,
    } as unknown as Graph
    const store = configureStore({ reducer: { ui: uiReducer } })

    registerSelectionEvents(graph, store.dispatch as AppDispatch, { current: [] })
    handlers.get('node:mousedown')?.({
      e: { ctrlKey: true, metaKey: false },
      node: { id: 'target' },
    })

    expect(resetSelection).not.toHaveBeenCalled()
  })
})

describe('selection connection geometry', () => {
  const points = [{ x: 240, y: 160 }]
  const node = { id: 'unrelated', isEdge: () => false } as unknown as Node
  const edge = {
    id: 'independent-edge',
    isEdge: () => true,
    getVertices: () => points,
  } as unknown as Edge

  it('captures final geometry for an explicitly selected edge without selecting its endpoints', () => {
    const graph = {
      getSelectedCells: () => [node, edge],
      getCellById: () => edge,
    } as unknown as Graph
    const geometry = selectionMoveConnections(graph, node)

    expect(geometry).toEqual([{ id: edge.id, waypoints: points }])
    expect(geometry[0].waypoints).not.toBe(points)
    expect(geometry[0].waypoints?.[0]).not.toBe(points[0])
  })

  it('does not take geometry from another selection when the dragged node is not selected', () => {
    const graph = {
      getSelectedCells: () => [edge],
      getCellById: () => edge,
    } as unknown as Graph

    expect(selectionMoveConnections(graph, node)).toEqual([])
  })

  it.each(['removed', 'replaced'] as const)('omits a %s selected edge instance', (kind) => {
    const graph = {
      getSelectedCells: () => [node, edge],
      getCellById: () => (kind === 'removed' ? undefined : { ...edge }),
    } as unknown as Graph

    expect(selectionMoveConnections(graph, node)).toEqual([])
  })
})

describe('selection move roots', () => {
  it('excludes selected descendants so a container move is applied once', () => {
    const byId = new Map<string, { id: string; getData: () => Record<string, string> }>()
    const nodes = [
      { id: 'deep-child', getData: () => ({ parent: 'unselected-middle' }) },
      { id: 'container', getData: () => ({}) },
      { id: 'peer', getData: () => ({ parent: 'outside' }) },
    ]
    ;[...nodes, { id: 'unselected-middle', getData: () => ({ parent: 'container' }) }].forEach(
      (node) => byId.set(node.id, node)
    )
    const graph = {
      getCellById: (id: string) => {
        const node = byId.get(id)
        return node ? { ...node, isNode: () => true } : null
      },
    } as unknown as Graph

    expect(
      selectionMoveRoots(graph, nodes as unknown as Node[], 'parent').map((node) => node.id)
    ).toEqual(['container', 'peer'])
  })

  it('persists every selected root when one selected node is dragged', () => {
    const selected = [
      { id: 'dragged', isNode: () => true, getData: () => ({}) },
      { id: 'peer', isNode: () => true, getData: () => ({}) },
    ] as unknown as Node[]
    const graph = {
      getSelectedCells: () => selected,
    } as unknown as Graph

    expect(selectionMoveTargets(graph, selected[0], 'parent').map((node) => node.id)).toEqual([
      'dragged',
      'peer',
    ])
  })

  it('persists only the moved node when it is not part of a multi-selection', () => {
    const moved = { id: 'dragged', isNode: () => true, getData: () => ({}) } as unknown as Node
    const graph = {
      getSelectedCells: () => [{ id: 'other', isNode: () => true, getData: () => ({}) }],
    } as unknown as Graph

    expect(selectionMoveTargets(graph, moved, 'parent')).toEqual([moved])
  })
})
