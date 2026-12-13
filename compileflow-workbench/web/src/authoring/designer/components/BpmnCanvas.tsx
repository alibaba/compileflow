import { Edge, Graph, Node } from '@antv/x6'
import { memo, useEffect, useRef } from 'react'
import { useStore } from 'react-redux'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import type { RootState } from '@/app/store'
import { createLogger } from '@/shared/logging/logger'
import type { ActionDefinition } from '@/shared/processes/types/action'
import type { BpmnConnection, BpmnNode } from '@/shared/processes/types/flowDefinition'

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
  selectBpmnConnections,
  selectBpmnNodes,
  updateConnection,
} from '../store/editorSlice'
import {
  selectNode,
  selectSelectedNodeId,
  selectSelectedEdgeId,
  selectShowGridlines,
} from '../store/uiSlice'

import { getBpmnNodeConfig, getBpmnTypeByShape, registerBpmnNodes } from './nodes/registerBpmnNodes'

// Use typed hooks from shared store; avoids direct import of store.ts in designer components.
import './BpmnCanvas.css'

const logger = createLogger('BpmnCanvas')
const PARENT_ID_DATA_KEY = '__parentId'
const POSITION_TOLERANCE = 0.5

interface BpmnCanvasProps {
  onGraphReady?: (graph: Graph) => void
}

type BpmnConnectionsRef = ConnectionsRef<BpmnConnection>

interface BpmnGraphEventOptions extends EdgeGeometryEventOptions {
  connectionsRef: BpmnConnectionsRef
}

function bpmnNodeToX6Cell(node: BpmnNode): Record<string, unknown> {
  const nodeConfig = getBpmnNodeConfig(node.type)
  if (!nodeConfig) logger.error(`Unknown BPMN node type: ${node.type}`)
  return {
    id: node.id,
    shape: nodeConfig?.shape || 'rect',
    x: node.position.x,
    y: node.position.y,
    width: node.size?.width || nodeConfig?.width || 100,
    height: node.size?.height || nodeConfig?.height || 80,
    data: {
      label: node.name,
      ...node.properties,
      [PARENT_ID_DATA_KEY]: node.parentId,
    },
  }
}

function hasBpmnNodeDataChanged(cell: Node, node: BpmnNode): boolean {
  const data = cell.getData() as {
    label?: string
    action?: ActionDefinition
    scriptFormat?: string
    messageRef?: string
    calledElement?: string
    classpath?: string
    version?: string
    [PARENT_ID_DATA_KEY]?: string
  }
  return (
    data.label !== node.name ||
    data.action?.actionType !== node.properties.action?.actionType ||
    data.scriptFormat !== node.properties.scriptFormat ||
    data.messageRef !== node.properties.messageRef ||
    data.calledElement !== node.properties.calledElement ||
    data.classpath !== node.properties.classpath ||
    data.version !== node.properties.version ||
    data[PARENT_ID_DATA_KEY] !== node.parentId
  )
}

function hasBpmnNodeChanged(cell: Node, node: BpmnNode): boolean {
  const position = cell.position()
  const size = cell.getSize()
  const config = getBpmnNodeConfig(node.type)
  return (
    Math.abs(position.x - node.position.x) > POSITION_TOLERANCE ||
    Math.abs(position.y - node.position.y) > POSITION_TOLERANCE ||
    size.width !== (node.size?.width ?? config?.width ?? 100) ||
    size.height !== (node.size?.height ?? config?.height ?? 80) ||
    hasBpmnNodeDataChanged(cell, node)
  )
}

function bpmnNodeFromX6Node(node: Node): BpmnNode | null {
  const position = node.position()
  const data = node.getData() as Record<string, unknown>
  const type = getBpmnTypeByShape(node.shape)

  if (!type) {
    logger.error(`Unknown BPMN shape: ${node.shape}`)
    return null
  }

  const properties: BpmnNode['properties'] =
    type === 'bpmn:ScriptTask' ? { scriptFormat: 'qlexpress', script: '' } : {}

  return {
    id: node.id,
    parentId:
      typeof data[PARENT_ID_DATA_KEY] === 'string' ? String(data[PARENT_ID_DATA_KEY]) : undefined,
    type,
    name: (data.label as string) || '',
    position: { x: position.x, y: position.y },
    size: { width: node.getSize().width, height: node.getSize().height },
    properties,
  }
}

function registerBpmnMutationEvents(
  graph: Graph,
  { connectionsRef, dispatch, isSyncingRef }: BpmnGraphEventOptions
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
      const vertices = (edge.getVertices() ?? []) as Array<{ x: number; y: number }>
      const existing = connectionsRef.current.some((connection) => connection.id === edge.id)
      if (existing) {
        dispatch(
          updateConnection({
            id: edge.id,
            updates: {
              sourceId,
              targetId,
              sourcePort,
              targetPort,
              waypoints: vertices.length > 0 ? vertices : undefined,
            },
          })
        )
        return
      }
      dispatch(
        addConnection({
          id: edge.id,
          sourceId,
          targetId,
          sourcePort,
          targetPort,
          name: '',
          waypoints: vertices.length > 0 ? vertices : undefined,
        })
      )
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
      const bpmnNode = bpmnNodeFromX6Node(node)
      if (bpmnNode) {
        dispatch(addNode(bpmnNode))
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

function registerBpmnGraphEvents(graph: Graph, options: BpmnGraphEventOptions) {
  registerSelectionEvents(graph, options.dispatch, options.connectionsRef)
  registerContextMenuEvents(graph, options.dispatch)
  registerBpmnMutationEvents(graph, options)
  const releaseGeometry = registerEdgeGeometryEvents(graph, options)
  registerSelectionSync(graph, options.dispatch, options.connectionsRef, options.isSyncingRef)
  return releaseGeometry
}

// Restore edge geometry from connection-owned waypoints when re-rendering.
function bpmnConnectionToX6Edge(connection: BpmnConnection): Record<string, unknown> {
  return {
    id: connection.id,
    zIndex: -1,
    source: { cell: connection.sourceId, port: connection.sourcePort },
    target: { cell: connection.targetId, port: connection.targetPort },
    labels: connection.name ? [{ attrs: { label: { text: connection.name } } }] : undefined,
    vertices: connection.waypoints || [],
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

const BpmnCanvas = memo(function BpmnCanvas({ onGraphReady }: BpmnCanvasProps) {
  const dispatch = useAppDispatch()
  const store = useStore<RootState>()
  const { graphRef } = useDesignerContext()

  // Filter to BPMN-typed nodes only using the isBpmnNode type guard — avoids double-as
  // casting and gives TypeScript a genuine narrowing so nodes: BpmnNode[].
  const nodes = useAppSelector(selectBpmnNodes)
  const connections = useAppSelector(selectBpmnConnections)
  const selectedNodeId = useAppSelector(selectSelectedNodeId)
  const selectedEdgeId = useAppSelector(selectSelectedEdgeId)
  const showGridlines = useAppSelector(selectShowGridlines)

  const containerRef = useRef<HTMLDivElement>(null)
  const isSyncingRef = useRef(false)
  const connectionsRef = useLatestRef(connections)
  const nodesRef = useLatestRef(nodes)

  const localGraphRef = useX6Graph(containerRef, {
    showGridlines,
    allowMultiEdge: false,
    validateConnection: ({ edge, sourceView, targetView }) => {
      return canConnectNodes(
        { type: 'BPMN', nodes: nodesRef.current, connections: connectionsRef.current },
        sourceView?.cell.id,
        targetView?.cell.id,
        edge?.id
      )
    },
    onReady: (graph) => {
      graphRef.current = graph
      onGraphReady?.(graph)

      const documentId = store.getState().editor.present.documentRequestId
      return registerBpmnGraphEvents(graph, {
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
    registerBpmnNodes()
  }, [])

  const viewport = useDocumentViewport(localGraphRef)
  useCanvasSync(localGraphRef, isSyncingRef, {
    ...viewport,
    nodes,
    connections,
    selectedNodeId,
    selectedEdgeId,
    nodeToX6Cell: bpmnNodeToX6Cell,
    connectionToX6Edge: bpmnConnectionToX6Edge,
    checkNodeChanged: hasBpmnNodeChanged,
    syncNodeToCell: (cell, node) => {
      cell.position(node.position.x, node.position.y)
      const nodeConfig = getBpmnNodeConfig(node.type)
      cell.resize(
        node.size?.width ?? nodeConfig?.width ?? 100,
        node.size?.height ?? nodeConfig?.height ?? 80
      )
      // The definition owns the complete cell data; merging would retain removed fields.
      cell.replaceData(
        structuredClone({
          label: node.name,
          ...node.properties,
          [PARENT_ID_DATA_KEY]: node.parentId,
        })
      )
    },
    checkEdgeChanged: (edge, conn) => {
      const currentData = edge.getData() as Record<string, unknown>
      const currentLabel = (edge.getLabels() || [])[0]?.attrs?.label?.text
      return (
        currentLabel !== conn.name ||
        currentData?.condition !== conn.condition ||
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
      className="bpmn-canvas-wrapper"
      style={{ position: 'relative', width: '100%', height: '100%' }}
    >
      <div ref={containerRef} className="bpmn-canvas" style={{ width: '100%', height: '100%' }} />
    </div>
  )
})

export default BpmnCanvas
