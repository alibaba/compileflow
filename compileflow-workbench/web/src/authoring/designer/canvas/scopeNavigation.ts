import type { Cell, Graph, Scroller } from '@antv/x6'

import type { ProcessNode } from '@/shared/processes/types/flowDefinition'
import { getTbbpmChildNodeTypes, isTbbpmNodeType } from '@/shared/processes/types/tbbpm'

import { MIN_GRAPH_SCALE } from './graphScale'
import { markGraphNavigated } from './graphViewport'

export type ScopeId = string | null

export interface ScopeIndex {
  nodes: ReadonlyMap<string, ProcessNode>
  children: ReadonlyMap<ScopeId, readonly ProcessNode[]>
  containers: readonly ProcessNode[]
}

export function isScopeContainer(node: ProcessNode): boolean {
  return (
    node.type === 'bpmn:SubProcess' ||
    (isTbbpmNodeType(node.type) && Boolean(getTbbpmChildNodeTypes(node.type)))
  )
}

export function buildScopeIndex(nodes: readonly ProcessNode[]): ScopeIndex {
  const byId = new Map(nodes.map((node) => [node.id, node]))
  const children = new Map<ScopeId, ProcessNode[]>()
  const index: ScopeIndex = { nodes: byId, children, containers: nodes.filter(isScopeContainer) }
  for (const node of nodes) {
    const parent = node.parentId ? byId.get(node.parentId) : undefined
    // Invalid/orphaned drafts remain navigable at the root, not silently omitted.
    const key =
      parent && parent.id !== node.id && scopePath(index, parent.id).length ? parent.id : null
    const entries = children.get(key) ?? []
    entries.push(node)
    children.set(key, entries)
  }
  return index
}

export function scopePath(index: ScopeIndex, id: ScopeId): readonly ProcessNode[] {
  const path: ProcessNode[] = []
  const seen = new Set<string>()
  let cursor = id
  while (cursor) {
    const node = index.nodes.get(cursor)
    if (!node || !isScopeContainer(node) || seen.has(cursor)) return []
    seen.add(cursor)
    path.push(node)
    cursor = node.parentId ?? null
  }
  return path.reverse()
}

export function scopeForNode(index: ScopeIndex, id: string | null, enterContainer = true): ScopeId {
  const node = id ? index.nodes.get(id) : undefined
  if (!node) return null
  const candidate = enterContainer && isScopeContainer(node) ? node.id : (node.parentId ?? null)
  return candidate && scopePath(index, candidate).length > 0 ? candidate : null
}

/** A camera operation only. Keep all graph cells intact, including siblings outside this scope. */
export function fitScopeNodes(graph: Graph, ids: readonly string[]): boolean {
  const cells = ids
    .map((id) => graph.getCellById(id))
    .filter((cell): cell is Cell => Boolean(cell?.isNode()))
  if (cells.length === 0) return false
  const scroller = graph.getPlugin('scroller') as Scroller | undefined
  const { clientWidth: width, clientHeight: height } = scroller?.container ?? graph.container
  if (width <= 0 || height <= 0) return false
  const area = graph.getCellsBBox(cells)
  if (!area || ![area.x, area.y, area.width, area.height].every(Number.isFinite)) return false
  const padding = Math.min(48, Math.floor(Math.min(width, height) / 5))
  if (scroller) scroller.resize(width, height)
  else graph.resize(width, height)
  graph.zoomToRect(area, {
    contentArea: area,
    maxScale: 1,
    minScale: MIN_GRAPH_SCALE,
    padding,
    preserveAspectRatio: true,
    viewportArea: { x: 0, y: 0, width, height },
  })
  const center = area.getCenter()
  graph.centerPoint(center.x, center.y)
  markGraphNavigated(graph)
  return true
}
