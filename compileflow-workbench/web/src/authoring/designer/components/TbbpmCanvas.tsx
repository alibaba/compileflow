import { Edge, Graph, Node } from '@antv/x6'
import { memo, useEffect, useRef } from 'react'
import { useStore } from 'react-redux'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import type { RootState } from '@/app/store'
import { createLogger } from '@/shared/logging/logger'
import type { TbbpmConnection, TbbpmNode } from '@/shared/processes/types/tbbpm'

import { canConnectNodes } from '../canvas/connectionRules'
import {
  type ConnectionsRef,
  type EdgeGeometryEventOptions,
  ownedGraphDispatch,
  registerContextMenuEvents,
  registerEdgeGeometryEvents,
  registerSelectionEvents,
  registerSelectionSync,
  runGraphMutation,
  selectionMoveConnections,
  selectionMoveTargets,
  useLatestRef,
} from '../canvas/graphEvents'
import { taskPresentationChanged } from '../canvas/taskPresentation'
import { useDesignerContext } from '../context'
import { useCanvasSync } from '../hooks/useCanvasSync'
import { useDocumentViewport } from '../hooks/useDocumentViewport'
import { useX6Graph } from '../hooks/useX6Graph'
import {
  addConnection,
  addNode,
  deleteConnection,
  deleteNode,
  moveNodes,
  selectTbbpmConnections,
  selectTbbpmNodes,
  updateConnection,
} from '../store/editorSlice'
import {
  selectNode,
  selectSelectedNodeId,
  selectSelectedEdgeId,
  selectShowGridlines,
} from '../store/uiSlice'

import {
  getTbbpmNodeConfig,
  getTbbpmTypeByShape,
  registerTbbpmNodes,
} from './nodes/registerTbbpmNodes'

import './TbbpmCanvas.css'

const logger = createLogger('TbbpmCanvas')
const PARENT_ID_DATA_KEY = '__compileflowParentId'

interface TbbpmCanvasProps {
  onGraphReady?: (graph: Graph) => void
}

type TbbpmConnectionsRef = ConnectionsRef<TbbpmConnection>

interface TbbpmGraphEventOptions extends EdgeGeometryEventOptions {
  connectionsRef: TbbpmConnectionsRef
}

function camelToKebab(str: string): string {
  return str.replace(/([A-Z])/g, '-$1').toLowerCase()
}

function hasTbbpmNodeDataChanged(cell: Node, node: TbbpmNode): boolean {
  const data = (cell.getData() ?? {}) as Record<string, unknown>
  return (
    data.label !== node.name ||
    data.comment !== node.properties.comment ||
    data[PARENT_ID_DATA_KEY] !== node.parentId ||
    taskPresentationChanged(node.type, data, node.properties)
  )
}

function tbbpmNodeToX6Cell(node: TbbpmNode): Record<string, unknown> {
  const nodeConfig = getTbbpmNodeConfig(node.type)
  if (!nodeConfig) logger.error(`Unknown node type: ${node.type}`)
  return {
    id: node.id,
    shape: `tbbpm-${camelToKebab(node.type)}`,
    x: node.position.x,
    y: node.position.y,
    width: node.size?.width ?? nodeConfig?.width ?? 100,
    height: node.size?.height ?? nodeConfig?.height ?? 80,
    data: {
      ...node.properties,
      label: node.name,
      [PARENT_ID_DATA_KEY]: node.parentId,
    },
  }
}

function tbbpmConnectionToX6Edge(connection: TbbpmConnection): Record<string, unknown> {
  return {
    id: connection.id,
    zIndex: -1,
    source: { cell: connection.sourceId, port: connection.sourcePort },
    target: { cell: connection.targetId, port: connection.targetPort },
    vertices: connection.waypoints ?? [],
    labels: connection.name ? [{ attrs: { label: { text: connection.name } } }] : undefined,
    data: { condition: connection.condition },
    // Wider transparent interaction area so edge:click fires reliably.
    attrs: {
      line: {
        stroke: '#8f8f8f',
        strokeWidth: 2,
        targetMarker: { name: 'block', width: 12, height: 8 },
      },
      wrap: {
        stroke: 'transparent',
        strokeWidth: 16,
      },
    },
  }
}

function x6CellToTbbpmNode(cell: Node): TbbpmNode | null {
  const position = cell.position()
  const cellSize = cell.getSize()
  const data = cell.getData() as Record<string, unknown>
  const type = getTbbpmTypeByShape(cell.shape)
  if (!type) {
    logger.error(`Unknown TBBPM shape: ${cell.shape}`)
    return null
  }
  const { label: _label, type: _type, [PARENT_ID_DATA_KEY]: parentId, ...properties } = data
  return {
    id: cell.id,
    parentId: typeof parentId === 'string' ? parentId : undefined,
    type,
    name: (data.label as string) || '',
    position: { x: position.x, y: position.y },
    size: { width: cellSize.width, height: cellSize.height },
    properties: properties as TbbpmNode['properties'],
  }
}

function registerTbbpmMutationEvents(
  graph: Graph,
  { connectionsRef, dispatch, isSyncingRef }: TbbpmGraphEventOptions
) {
  const shouldSkipMutation = () => isSyncingRef.current

  graph.on('edge:connected', ({ edge }: { edge: Edge }) => {
    if (shouldSkipMutation()) return
    const sourceId = edge.getSourceCellId()
    const targetId = edge.getTargetCellId()
    if (!sourceId || !targetId) return
    const sourcePort = edge.getSourcePortId()
    const targetPort = edge.getTargetPortId()

    runGraphMutation(isSyncingRef, () => {
      const vertices = edge.getVertices() ?? []
      const updates = {
        sourceId,
        targetId,
        sourcePort,
        targetPort,
        waypoints: vertices.length > 0 ? vertices : undefined,
      }
      if (connectionsRef.current.some((connection) => connection.id === edge.id)) {
        dispatch(updateConnection({ id: edge.id, updates }))
      } else {
        dispatch(addConnection({ id: edge.id, ...updates, name: '' }))
      }
    })
  })

  graph.on('node:moved', ({ node }: { node: Node }) => {
    if (shouldSkipMutation()) return
    const targets = selectionMoveTargets(graph, node, PARENT_ID_DATA_KEY)
    runGraphMutation(isSyncingRef, () => {
      dispatch(
        moveNodes(
          targets.map((target) => ({
            id: target.id,
            ...target.position(),
          })),
          selectionMoveConnections(graph, node)
        )
      )
    })
  })

  graph.on('node:added', ({ node }: { node: Node }) => {
    if (shouldSkipMutation()) return
    let wasAdded = false
    runGraphMutation(isSyncingRef, () => {
      const tbbpmNode = x6CellToTbbpmNode(node)
      if (tbbpmNode) {
        dispatch(addNode(tbbpmNode))
        wasAdded = true
      }
    })
    if (wasAdded) {
      graph.cleanSelection()
      graph.select(node)
      dispatch(selectNode(node.id))
    }
  })

  graph.on('node:removed', ({ node }: { node: Node }) => {
    if (shouldSkipMutation()) return
    runGraphMutation(isSyncingRef, () => dispatch(deleteNode(node.id)))
  })

  graph.on('edge:removed', ({ edge }: { edge: Edge }) => {
    if (shouldSkipMutation()) return
    runGraphMutation(isSyncingRef, () => dispatch(deleteConnection(edge.id)))
  })
}

function registerTbbpmGraphEvents(graph: Graph, options: TbbpmGraphEventOptions) {
  registerSelectionEvents(graph, options.dispatch, options.connectionsRef)
  registerContextMenuEvents(graph, options.dispatch)
  registerTbbpmMutationEvents(graph, options)
  const releaseGeometry = registerEdgeGeometryEvents(graph, options)
  registerSelectionSync(graph, options.dispatch, options.connectionsRef, options.isSyncingRef)
  return releaseGeometry
}

const TbbpmCanvas = memo(function TbbpmCanvas({ onGraphReady }: TbbpmCanvasProps) {
  const dispatch = useAppDispatch()
  const store = useStore<RootState>()
  const { graphRef } = useDesignerContext()

  const nodes = useAppSelector(selectTbbpmNodes)
  const connections = useAppSelector(selectTbbpmConnections)
  const selectedNodeId = useAppSelector(selectSelectedNodeId)
  const selectedEdgeId = useAppSelector(selectSelectedEdgeId)
  const connectionScope = useAppSelector((state) => state.editor.present.connectionScope)
  const showGridlines = useAppSelector(selectShowGridlines)

  const containerRef = useRef<HTMLDivElement>(null)
  const isSyncingRef = useRef(false)
  const connectionsRef = useLatestRef(connections)
  const nodesRef = useLatestRef(nodes)

  const localGraphRef = useX6Graph(containerRef, {
    showGridlines,
    validateConnection: ({ edge, sourceView, targetView }) => {
      return canConnectNodes(
        { type: 'TBBPM', nodes: nodesRef.current, connections: connectionsRef.current },
        sourceView?.cell.id,
        targetView?.cell.id,
        edge?.id
      )
    },
    onReady: (graph) => {
      graphRef.current = graph
      onGraphReady?.(graph)

      const documentId = store.getState().editor.present.documentRequestId
      return registerTbbpmGraphEvents(graph, {
        connectionsRef,
        dispatch: ownedGraphDispatch(
          dispatch,
          () =>
            localGraphRef.current === graph &&
            store.getState().editor.present.documentRequestId === documentId
        ),
        readConnection: (id) => {
          const editor = store.getState().editor.present
          if (localGraphRef.current !== graph || editor.documentRequestId !== documentId) return
          const connection = editor.currentProcess?.connections.find((item) => item.id === id)
          return connection ? { connection, scope: editor.connectionScope } : undefined
        },
        isSyncingRef,
      })
    },
  })

  useEffect(() => {
    registerTbbpmNodes()
  }, [])

  const POS_TOLERANCE = 0.5

  const viewport = useDocumentViewport(localGraphRef)
  useCanvasSync(localGraphRef, isSyncingRef, {
    ...viewport,
    nodes,
    connections,
    selectedNodeId,
    selectedEdgeId,
    connectionScope,
    nodeToX6Cell: tbbpmNodeToX6Cell,
    connectionToX6Edge: tbbpmConnectionToX6Edge,
    checkNodeChanged: (cell, node) => {
      const currentPos = cell.position()
      const currentSize = cell.getSize()
      const nodeConfig = getTbbpmNodeConfig(node.type)
      return (
        Math.abs(currentPos.x - node.position.x) > POS_TOLERANCE ||
        Math.abs(currentPos.y - node.position.y) > POS_TOLERANCE ||
        currentSize.width !== (node.size?.width ?? nodeConfig?.width ?? 100) ||
        currentSize.height !== (node.size?.height ?? nodeConfig?.height ?? 80) ||
        hasTbbpmNodeDataChanged(cell, node)
      )
    },
    syncNodeToCell: (cell, node) => {
      cell.position(node.position.x, node.position.y)
      const nodeConfig = getTbbpmNodeConfig(node.type)
      cell.resize(
        node.size?.width ?? nodeConfig?.width ?? 100,
        node.size?.height ?? nodeConfig?.height ?? 80
      )
      // The definition owns the complete cell data; merging would retain removed fields.
      cell.replaceData(
        structuredClone({
          ...node.properties,
          label: node.name,
          [PARENT_ID_DATA_KEY]: node.parentId,
        })
      )
    },
    checkEdgeChanged: (edge, conn) => {
      const currentData = (edge.getData() ?? {}) as Record<string, unknown>
      const currentLabel = (edge.getLabels() || [])[0]?.attrs?.label?.text
      return (
        currentData.condition !== conn.condition ||
        currentLabel !== conn.name ||
        edge.getSourceCellId() !== conn.sourceId ||
        edge.getTargetCellId() !== conn.targetId ||
        edge.getSourcePortId() !== conn.sourcePort ||
        edge.getTargetPortId() !== conn.targetPort ||
        JSON.stringify(edge.getVertices()) !== JSON.stringify(conn.waypoints ?? [])
      )
    },
    syncEdgeToCell: (edge, conn) => {
      edge.replaceData({ condition: conn.condition })
      edge.setLabels(conn.name ? [{ attrs: { label: { text: conn.name } } }] : [])
      edge.setSource({ cell: conn.sourceId, port: conn.sourcePort })
      edge.setTarget({ cell: conn.targetId, port: conn.targetPort })
      edge.setVertices(conn.waypoints ?? [])
    },
  })

  return (
    <div
      className="tbbpm-canvas-wrapper"
      style={{ position: 'relative', width: '100%', height: '100%' }}
    >
      <div ref={containerRef} className="tbbpm-canvas" style={{ width: '100%', height: '100%' }} />
    </div>
  )
})

export default TbbpmCanvas
