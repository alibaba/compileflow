import { PlusOutlined } from '@ant-design/icons'
import { useEffect, useId, useState, type KeyboardEvent } from 'react'
import { useTranslation } from 'react-i18next'

import type { ProcessModelType } from '@/shared/contracts'

import type { BaseConnection, ProcessNode, UnifiedProcessDefinition } from '../types/flowDefinition'

import styles from './FlowPreview.module.css'

const MAX_PREVIEW_NODES = 100
const MAX_PREVIEW_EDGES = 200
const MAX_PREVIEW_BENDS = 2000

interface PreviewNode {
  id: string
  type: string
  name: string
  x: number
  y: number
  width: number
  height: number
}

export interface PreviewGraph {
  nodes: PreviewNode[]
  edges: BaseConnection[]
  viewBox: string
}

/** Pure projection of the real definition. Do not invent a topology for an empty or invalid file. */
export function projectFlowPreview(
  definition: UnifiedProcessDefinition,
  scope?: string | null,
  focusNodeId?: string
): PreviewGraph | null {
  const allIds = new Set(definition.nodes.map((node) => node.id))
  if (
    allIds.size !== definition.nodes.length ||
    definition.connections.some((edge) => !allIds.has(edge.sourceId) || !allIds.has(edge.targetId))
  )
    return null
  const scopedNodes =
    scope === undefined
      ? definition.nodes
      : definition.nodes.filter((node) => (node.parentId ?? null) === scope)
  const scopedIds = new Set(scopedNodes.map((node) => node.id))
  const connections = definition.connections.filter(
    (edge) => scopedIds.has(edge.sourceId) && scopedIds.has(edge.targetId)
  )
  if (focusNodeId === undefined) return projectPreviewGeometry(scopedNodes, connections)
  if (!scopedIds.has(focusNodeId)) return null
  return projectNeighborhood(scopedNodes, connections, focusNodeId)
}

function fitsPreviewBudget(nodes: readonly ProcessNode[], edges: readonly BaseConnection[]) {
  return (
    nodes.length <= MAX_PREVIEW_NODES &&
    edges.length <= MAX_PREVIEW_EDGES &&
    edges.reduce((count, edge) => count + (edge.waypoints?.length ?? 0), 0) <= MAX_PREVIEW_BENDS
  )
}

/** For high-degree nodes, retain actual incident edges in definition order.
 * Never synthesize a connection to an omitted neighbor. The caller labels
 * this graph as partial even when the whole immediate neighborhood fits.
 */
function boundedNeighborhood(
  nodes: readonly ProcessNode[],
  incident: readonly BaseConnection[],
  focusNodeId: string
) {
  const ids = new Set([focusNodeId])
  const edges: BaseConnection[] = []
  let bends = 0
  for (const edge of incident) {
    const other = edge.sourceId === focusNodeId ? edge.targetId : edge.sourceId
    if (edges.length === MAX_PREVIEW_EDGES) break
    if (!ids.has(other) && ids.size === MAX_PREVIEW_NODES) continue
    const cost = edge.waypoints?.length ?? 0
    if (bends + cost > MAX_PREVIEW_BENDS) continue
    ids.add(other)
    edges.push(edge)
    bends += cost
  }
  return projectPreviewGeometry(
    nodes.filter((node) => ids.has(node.id)),
    edges
  )
}

function projectNeighborhood(
  nodes: readonly ProcessNode[],
  connections: readonly BaseConnection[],
  focusNodeId: string
) {
  const incident = connections.filter(
    (edge) => edge.sourceId === focusNodeId || edge.targetId === focusNodeId
  )
  const neighborhood = new Set([focusNodeId])
  for (const edge of incident) {
    neighborhood.add(edge.sourceId)
    neighborhood.add(edge.targetId)
  }
  const nearby = nodes.filter((node) => neighborhood.has(node.id))
  const edges = connections.filter(
    (edge) => neighborhood.has(edge.sourceId) && neighborhood.has(edge.targetId)
  )
  return fitsPreviewBudget(nearby, edges)
    ? projectPreviewGeometry(nearby, edges)
    : boundedNeighborhood(nodes, incident, focusNodeId)
}

function projectPreviewGeometry(
  scopedNodes: readonly ProcessNode[],
  connections: readonly BaseConnection[]
): PreviewGraph | null {
  if (!fitsPreviewBudget(scopedNodes, connections)) return null
  const bends = connections.flatMap((edge) => edge.waypoints ?? [])
  if (
    bends.length > MAX_PREVIEW_BENDS ||
    bends.some((point) => !Number.isFinite(point.x) || !Number.isFinite(point.y))
  )
    return null
  const nodes = scopedNodes.map((node) => ({
    id: node.id,
    type: node.type,
    name: node.name || node.type,
    x: node.position.x,
    y: node.position.y,
    width: node.size?.width ?? 100,
    height: node.size?.height ?? 80,
  }))
  if (
    nodes.some(
      (node) =>
        ![node.x, node.y, node.width, node.height].every(Number.isFinite) ||
        node.width <= 0 ||
        node.height <= 0
    )
  )
    return null
  if (nodes.length === 0) return { nodes, edges: [], viewBox: '0 0 240 120' }
  const left = Math.min(...nodes.map((node) => node.x), ...bends.map((point) => point.x))
  const top = Math.min(...nodes.map((node) => node.y), ...bends.map((point) => point.y))
  const right = Math.max(
    ...nodes.map((node) => node.x + node.width),
    ...bends.map((point) => point.x)
  )
  const bottom = Math.max(
    ...nodes.map((node) => node.y + node.height),
    ...bends.map((point) => point.y)
  )
  const padding = Math.max(28, Math.max(right - left, bottom - top) * 0.07)
  const bounds = [
    left - padding,
    top - padding,
    right - left + 2 * padding,
    bottom - top + 2 * padding,
  ]
  if (!bounds.every(Number.isFinite)) return null
  return {
    nodes,
    edges: connections.map(
      ({ id, sourceId, targetId, sourcePort, targetPort, waypoints, name, condition }) => ({
        id,
        sourceId,
        targetId,
        sourcePort,
        targetPort,
        waypoints,
        name,
        condition,
      })
    ),
    viewBox: bounds.join(' '),
  }
}

export async function readFlowDefinition(
  xml: string,
  modelType: ProcessModelType
): Promise<UnifiedProcessDefinition | null> {
  const parsed =
    modelType === 'BPMN'
      ? (await import('../serialization/bpmnXmlCodec')).parseBpmnXml(xml)
      : (await import('../serialization/tbbpmXmlCodec')).parseTbbpmXml(xml)
  return parsed.success && parsed.data ? parsed.data : null
}

async function readPreview(xml: string, modelType: ProcessModelType): Promise<PreviewGraph | null> {
  const definition = await readFlowDefinition(xml, modelType)
  return definition ? projectFlowPreview(definition) : null
}

function previewShape(type: string): 'start' | 'end' | 'gateway' | 'note' | 'task' {
  const normalized = type.toLowerCase()
  if (normalized === 'start' || normalized.endsWith(':startevent')) return 'start'
  if (normalized === 'end' || normalized.endsWith(':endevent')) return 'end'
  if (normalized.includes('gateway') || ['parallel', 'exclusive', 'inclusive'].includes(normalized))
    return 'gateway'
  return normalized === 'note' ? 'note' : 'task'
}

interface DiagramPoint {
  x: number
  y: number
}

function nodeCenter(node: PreviewNode): DiagramPoint {
  return { x: node.x + node.width / 2, y: node.y + node.height / 2 }
}

/** Honor canonical connection ports. Infer a side only if no port was recorded. */
function endpoint(
  node: PreviewNode,
  port: string | undefined,
  towards: DiagramPoint
): DiagramPoint {
  const center = nodeCenter(node)
  const dx = towards.x - center.x,
    dy = towards.y - center.y
  const side =
    port ??
    (Math.abs(dx) >= Math.abs(dy) ? (dx >= 0 ? 'right' : 'left') : dy >= 0 ? 'bottom' : 'top')
  const x = center.x,
    y = center.y
  switch (side) {
    case 'left':
      return { x: node.x, y }
    case 'right':
      return { x: node.x + node.width, y }
    case 'top':
      return { x, y: node.y }
    case 'bottom':
      return { x, y: node.y + node.height }
    default:
      return center
  }
}

export function diagramEdgePoints(
  edge: BaseConnection,
  source: PreviewNode,
  target: PreviewNode
): DiagramPoint[] {
  const bends = edge.waypoints ?? []
  return [
    endpoint(source, edge.sourcePort, bends[0] ?? nodeCenter(target)),
    ...bends,
    endpoint(target, edge.targetPort, bends[bends.length - 1] ?? nodeCenter(source)),
  ]
}

function DiagramEdge({
  edge,
  source,
  target,
  arrowId,
  showLabels,
}: {
  edge: BaseConnection
  source: PreviewNode
  target: PreviewNode
  arrowId: string
  showLabels: boolean
}) {
  const points = diagramEdgePoints(edge, source, target)
  const explicit = Boolean(edge.sourcePort || edge.targetPort || edge.waypoints?.length)
  const path = explicit
    ? points.map((point, index) => `${index ? 'L' : 'M'} ${point.x} ${point.y}`).join(' ')
    : edgePath(source, target)
  const label = edge.name || edge.condition
  const segment = Math.floor((points.length - 1) / 2)
  const first = points[segment],
    next = points[segment + 1]
  const labelText = label && label.length > 32 ? label.slice(0, 31) + '…' : label
  return (
    <>
      <path
        data-connection-id={edge.id}
        d={path}
        className={styles.edge}
        markerEnd={`url(#${arrowId})`}
      >
        {label && <title>{[edge.name, edge.condition].filter(Boolean).join(' · ')}</title>}
      </path>
      {showLabels && labelText && (
        <text
          x={(first.x + next.x) / 2}
          y={(first.y + next.y) / 2 - 7}
          textAnchor="middle"
          fontSize="10"
          className={styles.edgeLabel}
        >
          {labelText}
        </text>
      )}
    </>
  )
}

function edgePath(source: PreviewNode, target: PreviewNode) {
  const sx = source.x + source.width / 2,
    sy = source.y + source.height / 2
  const tx = target.x + target.width / 2,
    ty = target.y + target.height / 2
  if (Math.abs(tx - sx) >= Math.abs(ty - sy)) {
    const direction = tx >= sx ? 1 : -1
    const x1 = sx + (direction * source.width) / 2,
      x2 = tx - (direction * target.width) / 2
    const mid = (x1 + x2) / 2
    return `M ${x1} ${sy} C ${mid} ${sy}, ${mid} ${ty}, ${x2} ${ty}`
  }
  const direction = ty >= sy ? 1 : -1
  const y1 = sy + (direction * source.height) / 2,
    y2 = ty - (direction * target.height) / 2
  const mid = (y1 + y2) / 2
  return `M ${sx} ${y1} C ${sx} ${mid}, ${tx} ${mid}, ${tx} ${y2}`
}

function StructuralGlyph({
  node,
  cx,
  cy,
  shape,
}: {
  node: PreviewNode
  cx: number
  cy: number
  shape: 'start' | 'end' | 'gateway'
}) {
  if (shape === 'gateway') {
    const type = node.type.toLowerCase()
    return (
      <text
        x={cx}
        y={cy}
        dominantBaseline="central"
        textAnchor="middle"
        fontSize={Math.min(19, node.height * 0.4)}
        className={styles.label}
      >
        {type.includes('parallel') ? '+' : type.includes('inclusive') ? '○' : '×'}
      </text>
    )
  }
  const radius = Math.min(node.width, node.height) * 0.16
  return shape === 'start' ? (
    <path
      d={`M ${cx - radius * 0.6} ${cy - radius} L ${cx + radius} ${cy} L ${cx - radius * 0.6} ${cy + radius} Z`}
      className={styles.startGlyph}
    />
  ) : (
    <rect
      x={cx - radius * 0.8}
      y={cy - radius * 0.8}
      width={radius * 1.6}
      height={radius * 1.6}
      rx={1}
      className={styles.endGlyph}
    />
  )
}

function NodeSilhouette({
  node,
  cx,
  cy,
  shape,
}: {
  node: PreviewNode
  cx: number
  cy: number
  shape: ReturnType<typeof previewShape>
}) {
  return (
    <>
      {shape === 'start' || shape === 'end' ? (
        <circle
          cx={cx}
          cy={cy}
          r={Math.max(0.5, Math.min(node.width, node.height) / 2 - 2)}
          className={shape === 'start' ? styles.start : styles.end}
        />
      ) : shape === 'gateway' ? (
        <path
          d={`M ${cx} ${node.y} L ${node.x + node.width} ${cy} L ${cx} ${node.y + node.height} L ${node.x} ${cy} Z`}
          className={styles.gateway}
        />
      ) : (
        <rect
          x={node.x}
          y={node.y}
          width={node.width}
          height={node.height}
          rx={Math.min(9, node.height / 5)}
          className={shape === 'note' ? styles.note : styles.node}
        />
      )}
    </>
  )
}

export function diagramNodeInteraction(
  node: PreviewNode,
  selected: boolean,
  onSelect?: (id: string) => void
) {
  if (!onSelect) return {}
  return {
    role: 'button',
    tabIndex: 0,
    'aria-label': node.name,
    'aria-pressed': selected,
    onClick: () => onSelect(node.id),
    onKeyDown: (event: KeyboardEvent<SVGGElement>) => {
      if (event.key === 'Enter' || event.key === ' ') {
        event.preventDefault()
        onSelect(node.id)
      }
    },
  }
}

function DiagramNode({
  node,
  count,
  selected,
  onSelect,
}: {
  node: PreviewNode
  count?: number
  selected: boolean
  onSelect?: (id: string) => void
}) {
  const cx = node.x + node.width / 2,
    cy = node.y + node.height / 2
  const shape = previewShape(node.type)
  const structural = shape === 'start' || shape === 'end' || shape === 'gateway'
  const fontSize = structural ? 10 : Math.max(8, Math.min(node.width * 0.1, node.height * 0.22, 13))
  const chars = Math.max(
    4,
    Math.floor((structural ? Math.max(90, node.width) : node.width - 10) / (fontSize * 0.62))
  )
  const label = node.name.length > chars ? node.name.slice(0, chars - 1) + '…' : node.name
  return (
    <g
      data-element-id={node.id}
      data-active={count === undefined ? undefined : 'true'}
      data-selected={selected ? 'true' : undefined}
      className={styles.diagramNode}
      {...diagramNodeInteraction(node, selected, onSelect)}
    >
      <title>{node.name}</title>
      <NodeSilhouette node={node} cx={cx} cy={cy} shape={shape} />
      {structural && <StructuralGlyph node={node} cx={cx} cy={cy} shape={shape} />}
      <text
        x={cx}
        y={structural ? node.y + node.height + 13 : cy}
        dominantBaseline="central"
        textAnchor="middle"
        fontSize={fontSize}
        className={styles.label}
      >
        {label}
      </text>
      {count !== undefined && (
        <>
          <circle
            cx={node.x + node.width - 4}
            cy={node.y + 4}
            r={Math.min(11, Math.max(6, node.height / 5))}
            className={styles.activeBadge}
          />
          <text
            x={node.x + node.width - 4}
            y={node.y + 4}
            textAnchor="middle"
            dominantBaseline="central"
            fontSize={Math.min(10, Math.max(7, node.height / 5))}
            className={styles.activeCount}
          >
            {count}
          </text>
        </>
      )}
    </g>
  )
}

export function FlowDiagram({
  graph,
  activeCounts,
  selectedNodeId,
  showEdgeLabels = false,
  onSelectNode,
  diagramLabel,
}: {
  graph: PreviewGraph
  activeCounts?: ReadonlyMap<string, number>
  selectedNodeId?: string | null
  showEdgeLabels?: boolean
  onSelectNode?: (id: string) => void
  diagramLabel?: string
}) {
  const arrowId = useId().replace(/:/g, '')
  const byId = new Map(graph.nodes.map((node) => [node.id, node]))
  return (
    <svg
      viewBox={graph.viewBox}
      className={styles.graph}
      aria-hidden={onSelectNode ? undefined : true}
      role={onSelectNode ? 'group' : undefined}
      aria-label={onSelectNode ? diagramLabel : undefined}
    >
      <defs>
        <marker
          id={arrowId}
          markerWidth="7"
          markerHeight="7"
          refX="6"
          refY="3.5"
          orient="auto"
          markerUnits="userSpaceOnUse"
        >
          <path d="M0 0L7 3.5L0 7Z" className={styles.arrow} />
        </marker>
      </defs>
      {graph.edges.map((edge) => (
        <DiagramEdge
          key={edge.id}
          edge={edge}
          source={byId.get(edge.sourceId)!}
          target={byId.get(edge.targetId)!}
          arrowId={arrowId}
          showLabels={showEdgeLabels}
        />
      ))}
      {graph.nodes.map((node) => (
        <DiagramNode
          key={node.id}
          node={node}
          count={activeCounts?.get(node.id)}
          selected={selectedNodeId === node.id}
          onSelect={onSelectNode}
        />
      ))}
    </svg>
  )
}

export interface FlowPreviewSelection {
  id: string
  name: string
  type: string
  incoming: number
  outgoing: number
}

interface FlowPreviewInspection {
  label: string
  selectedId?: string
  onSelect: (selection: FlowPreviewSelection) => void
}

function InspectableDiagram({
  graph,
  inspection,
}: {
  graph: PreviewGraph
  inspection: FlowPreviewInspection
}) {
  return (
    <FlowDiagram
      graph={graph}
      selectedNodeId={inspection.selectedId}
      diagramLabel={inspection.label}
      onSelectNode={(id) => {
        const node = graph.nodes.find((item) => item.id === id)
        if (!node) return
        inspection.onSelect({
          id: node.id,
          name: node.name,
          type: node.type,
          incoming: graph.edges.filter((edge) => edge.targetId === id).length,
          outgoing: graph.edges.filter((edge) => edge.sourceId === id).length,
        })
      }}
    />
  )
}

function previewStatus(result: { graph: PreviewGraph | null } | undefined) {
  if (!result) return 'loading'
  if (!result.graph) return 'unavailable'
  return result.graph.nodes.length ? 'ready' : 'empty'
}

/** Keep async projections scoped to the exact input, including while changing formats. */
export function usePreviewGraph(xml: string, modelType: ProcessModelType) {
  const [result, setResult] = useState<{
    xml: string
    modelType: ProcessModelType
    graph: PreviewGraph | null
  }>()
  useEffect(() => {
    let cancelled = false
    void readPreview(xml, modelType).then(
      (graph) => {
        if (!cancelled) setResult({ xml, modelType, graph })
      },
      () => {
        if (!cancelled) setResult({ xml, modelType, graph: null })
      }
    )
    return () => {
      cancelled = true
    }
  }, [xml, modelType])

  const current = result?.xml === xml && result.modelType === modelType ? result : undefined
  return { graph: current?.graph, status: previewStatus(current) }
}

/** Read-only, bounded preview. It is not an independent XML parser or editing surface. */
export function FlowPreview({
  xml,
  modelType,
  inspection,
}: {
  xml: string
  modelType: ProcessModelType
  inspection?: FlowPreviewInspection
}) {
  const { t } = useTranslation()
  const { graph, status } = usePreviewGraph(xml, modelType)
  return (
    <span className={styles.preview} data-flow-preview={status}>
      {graph?.nodes.length ? (
        inspection ? (
          <InspectableDiagram graph={graph} inspection={inspection} />
        ) : (
          <FlowDiagram graph={graph} />
        )
      ) : (
        <span className={styles.placeholder}>
          {graph ? <PlusOutlined aria-hidden="true" /> : null}
          <span>
            {t(
              status === 'loading'
                ? 'workspace.previewLoading'
                : graph
                  ? 'workspace.previewEmpty'
                  : 'workspace.previewUnavailable'
            )}
          </span>
        </span>
      )}
    </span>
  )
}
