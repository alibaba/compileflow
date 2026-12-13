import { type Cell, type Edge, type Graph, type Node } from '@antv/x6'
import type { UnknownAction } from '@reduxjs/toolkit'
import { type MutableRefObject, useEffect, useRef } from 'react'

import type { ProcessConnection } from '@/shared/processes/types/flowDefinition'

import { updateConnection } from '../store/editorSlice'
import { openRightPanelTab, selectEdge, selectNode, showContextMenu } from '../store/uiSlice'

/** Graph callbacks publish synchronous editor actions only while their graph owns the canvas. */
export type GraphDispatch = (action: UnknownAction) => void

export function ownedGraphDispatch(
  dispatch: GraphDispatch,
  isCurrent: () => boolean
): GraphDispatch {
  return (action) => {
    if (isCurrent()) dispatch(action)
  }
}

export type SyncingRef = MutableRefObject<boolean>
export type ConnectionsRef<Connection extends ProcessConnection> = MutableRefObject<Connection[]>

export function useLatestRef<T>(value: T): MutableRefObject<T> {
  const ref = useRef(value)
  useEffect(() => {
    ref.current = value
  }, [value])
  return ref
}

export function runGraphMutation(isSyncingRef: SyncingRef, mutation: () => void): void {
  isSyncingRef.current = true
  try {
    mutation()
  } finally {
    isSyncingRef.current = false
  }
}

interface EdgeGeometrySource {
  connection: ProcessConnection
  scope: string | null
}

export interface EdgeGeometryEventOptions {
  dispatch: GraphDispatch
  isSyncingRef: SyncingRef
  readConnection: (id: string) => EdgeGeometrySource | undefined
}

/** Path and vertex gestures preview in X6 and publish their final geometry once. */
export function registerEdgeGeometryEvents(
  graph: Graph,
  { dispatch, isSyncingRef, readConnection }: EdgeGeometryEventOptions
): () => void {
  type VertexBatchName = 'add-vertex' | 'move-vertex'
  interface VertexDrag {
    source: EdgeGeometrySource
    batches: { name: VertexBatchName; data: Record<string, unknown> }[]
    model: Graph['model']
    removeListeners: () => void
  }
  const dragged = new WeakMap<Edge, EdgeGeometrySource>()
  const vertexDrags = new Map<Edge, VertexDrag>()
  const isVertexBatch = (name: string): name is VertexBatchName =>
    name === 'add-vertex' || name === 'move-vertex'
  let stopped = false

  const commit = (edge: Edge, started?: EdgeGeometrySource) => {
    if (stopped || graph.disposed || isSyncingRef.current || graph.getCellById(edge.id) !== edge)
      return
    const current = readConnection(edge.id)
    if (!current) return

    if (started && (started.scope !== current.scope || started.connection !== current.connection)) {
      // XML, undo or another edit owns the newer geometry. Remove the stale preview.
      runGraphMutation(isSyncingRef, () => edge.setVertices(current.connection.waypoints ?? []))
      return
    }

    const vertices = edge.getVertices()
    const previous = current.connection.waypoints ?? []
    if (
      vertices.length === previous.length &&
      vertices.every(
        (point, index) => point.x === previous[index].x && point.y === previous[index].y
      )
    )
      return

    runGraphMutation(isSyncingRef, () =>
      dispatch(
        updateConnection({
          id: edge.id,
          expectedScope: current.scope,
          updates: {
            waypoints: vertices.length ? vertices.map(({ x, y }) => ({ x, y })) : undefined,
          },
        })
      )
    )
  }

  const finishInterruptedDrag = (edge: Edge, active: VertexDrag) => {
    if (vertexDrags.get(edge) !== active) return
    vertexDrags.delete(edge)
    active.removeListeners()
    if (stopped || graph.disposed) return

    try {
      // A rebuilt or removed handle cannot close its own native batches.
      // Keep the original model because a removed edge no longer owns it.
      for (const batch of [...active.batches].reverse()) {
        edge.stopBatch(batch.name, batch.data, active.model)
      }
      commit(edge, active.source)
      if (!stopped && !graph.disposed && graph.getCellById(edge.id) === edge) {
        const view = graph.findViewByCell(edge)
        // showTools blurs X6's focused tool and updates each hidden sibling tool.
        if (view?.cell === edge) view.showTools()
      }
    } finally {
      if (!stopped && !graph.disposed) graph.view.delegateEvents()
    }
  }

  graph.on('edge:batch:start', ({ edge, name, data }) => {
    if (
      stopped ||
      graph.disposed ||
      !isVertexBatch(name) ||
      isSyncingRef.current ||
      graph.getCellById(edge.id) !== edge
    )
      return
    const batch = { name, data: data ?? {} }
    const active = vertexDrags.get(edge)
    if (active) {
      active.batches.push(batch)
      return
    }
    const source = readConnection(edge.id)
    if (!source) return
    const ownerDocument = graph.container.ownerDocument
    const releaseTarget = ownerDocument.defaultView ?? ownerDocument
    const releaseEvents = ['mouseup', 'touchend', 'touchcancel'] as const
    const release = () => {
      // Window bubbling follows X6's document handlers, even if this listener
      // was installed first. Native point cleanup and batch stops take priority.
      queueMicrotask(() => finishInterruptedDrag(edge, next))
    }
    const next: VertexDrag = {
      source,
      batches: [batch],
      model: graph.model,
      removeListeners: () => {
        for (const event of releaseEvents) releaseTarget.removeEventListener(event, release)
      },
    }
    vertexDrags.set(edge, next)
    for (const event of releaseEvents) releaseTarget.addEventListener(event, release)
  })

  graph.on('edge:batch:stop', ({ edge, name }) => {
    if (!isVertexBatch(name)) return
    const active = vertexDrags.get(edge)
    if (!active) return
    const index = active.batches.map((batch) => batch.name).lastIndexOf(name)
    if (index < 0) return
    active.batches.splice(index, 1)
    if (active.batches.length > 0) return
    vertexDrags.delete(edge)
    active.removeListeners()
    commit(edge, active.source)
  })

  graph.on('edge:move', ({ edge }) => {
    if (stopped || graph.disposed || isSyncingRef.current || graph.getCellById(edge.id) !== edge)
      return
    const source = readConnection(edge.id)
    if (source) dragged.set(edge, source)
  })

  graph.on('edge:change:vertices', ({ edge, options }) => {
    // Selected edges follow node drags; moveNodes owns their shared geometry.
    if (
      isSyncingRef.current ||
      dragged.has(edge) ||
      vertexDrags.has(edge) ||
      (options.selection && graph.getSelectedCells().some((cell) => cell.isNode()))
    )
      return
    commit(edge)
  })

  graph.on('edge:moved', ({ edge }) => {
    const started = dragged.get(edge)
    dragged.delete(edge)
    if (started) commit(edge, started)
  })

  return () => {
    if (stopped) return
    stopped = true
    for (const [edge, active] of vertexDrags) {
      vertexDrags.delete(edge)
      active.removeListeners()
      if (!graph.disposed) {
        for (const batch of [...active.batches].reverse()) {
          edge.stopBatch(batch.name, batch.data, active.model)
        }
      }
    }
  }
}

export function selectionMoveRoots(graph: Graph, nodes: Node[], parentDataKey: string): Node[] {
  const selectedIds = new Set(nodes.map((node) => node.id))
  return nodes.filter((node) => {
    let parentId = (node.getData() as Record<string, unknown>)[parentDataKey]
    const visited = new Set<string>()
    while (typeof parentId === 'string' && !visited.has(parentId)) {
      if (selectedIds.has(parentId)) return false
      visited.add(parentId)
      const parent = graph.getCellById(parentId)
      if (!parent?.isNode()) break
      parentId = (parent.getData() as Record<string, unknown>)[parentDataKey]
    }
    return true
  })
}

export function selectionMoveTargets(graph: Graph, movedNode: Node, parentDataKey: string): Node[] {
  const selectedNodes = graph.getSelectedCells().filter((cell): cell is Node => cell.isNode())
  if (selectedNodes.length < 2 || !selectedNodes.some((node) => node.id === movedNode.id)) {
    return [movedNode]
  }
  return selectionMoveRoots(graph, selectedNodes, parentDataKey)
}

/** Explicitly selected edges may move even when neither endpoint belongs to the selection. */
export function selectionMoveConnections(
  graph: Graph,
  movedNode: Node
): Pick<ProcessConnection, 'id' | 'waypoints'>[] {
  const selected = graph.getSelectedCells()
  if (!selected.includes(movedNode)) return []
  return selected
    .filter((cell): cell is Edge => cell.isEdge() && graph.getCellById(cell.id) === cell)
    .map((edge) => ({
      id: edge.id,
      waypoints: edge.getVertices().map(({ x, y }) => ({ x, y })),
    }))
}

function showGraphContextMenu(
  dispatch: GraphDispatch,
  event: MouseEvent,
  type: 'canvas' | 'node' | 'edge',
  targetId?: string
): void {
  event.preventDefault()
  dispatch(showContextMenu({ position: { x: event.clientX, y: event.clientY }, type, targetId }))
}

function publishSelection<Connection extends ProcessConnection>(
  dispatch: GraphDispatch,
  connectionsRef: ConnectionsRef<Connection>,
  selected: Cell[],
  preferredId?: string
): void {
  const cell = selected.find((candidate) => candidate.id === preferredId) ?? selected[0]
  if (cell?.isNode()) {
    dispatch(selectNode(cell.id))
    return
  }
  const connection = cell?.isEdge()
    ? connectionsRef.current.find((candidate) => candidate.id === cell.id)
    : undefined
  dispatch(selectEdge(connection?.id ?? null))
}

export function registerSelectionEvents<Connection extends ProcessConnection>(
  graph: Graph,
  dispatch: GraphDispatch,
  connectionsRef: ConnectionsRef<Connection>
): void {
  graph.on('node:mousedown', ({ e, node }: { e: MouseEvent; node: Node }) => {
    const additiveSelection = e.ctrlKey || e.metaKey
    const alreadySelected = graph.getSelectedCells().some((cell) => cell.id === node.id)
    if (!additiveSelection && !alreadySelected) graph.resetSelection(node)
  })

  graph.on('node:click', ({ node }: { node: Node }) => {
    // X6 has already toggled the selection on mouseup. Keep a removed cell out.
    publishSelection(dispatch, connectionsRef, graph.getSelectedCells(), node.id)
  })

  graph.on('node:dblclick', ({ node }: { node: Node }) => {
    dispatch(selectNode(node.id))
    dispatch(
      openRightPanelTab({
        tab: 'properties',
        collapseLeft: window.matchMedia('(max-width: 768px)').matches,
      })
    )
  })

  graph.on('edge:click', ({ edge }: { edge: Edge }) => {
    publishSelection(dispatch, connectionsRef, graph.getSelectedCells(), edge.id)
  })

  graph.on('edge:dblclick', ({ edge }: { edge: Edge }) => {
    if (!connectionsRef.current.some((connection) => connection.id === edge.id)) return
    dispatch(selectEdge(edge.id))
    dispatch(
      openRightPanelTab({
        tab: 'edge',
        collapseLeft: window.matchMedia('(max-width: 768px)').matches,
      })
    )
  })

  graph.on('blank:click', () => {
    dispatch(selectNode(null))
    dispatch(selectEdge(null))
  })
}

export function registerContextMenuEvents(graph: Graph, dispatch: GraphDispatch): void {
  graph.on('node:contextmenu', ({ e, node }: { e: MouseEvent; node: Node }) => {
    showGraphContextMenu(dispatch, e, 'node', node.id)
  })

  graph.on('edge:contextmenu', ({ e, edge }: { e: MouseEvent; edge: Edge }) => {
    showGraphContextMenu(dispatch, e, 'edge', edge.id)
  })

  graph.on('blank:contextmenu', ({ e }: { e: MouseEvent }) => {
    showGraphContextMenu(dispatch, e, 'canvas')
  })
}

export function registerSelectionSync<Connection extends ProcessConnection>(
  graph: Graph,
  dispatch: GraphDispatch,
  connectionsRef: ConnectionsRef<Connection>,
  isSyncingRef: SyncingRef
): void {
  graph.on('selection:changed', ({ selected }: { selected: Cell[] }) => {
    if (isSyncingRef.current) return

    publishSelection(dispatch, connectionsRef, selected)
  })
}
