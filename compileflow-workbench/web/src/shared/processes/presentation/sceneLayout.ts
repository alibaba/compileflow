import type { PreviewGraph } from './FlowPreview'

type Point = readonly [x: number, y: number]
type Tile = 'start' | 'fork' | 'join' | 'script' | 'decision' | 'end'
type Slot = readonly [type: string, tile: Tile, center: Point, targets: number[]]

// These are display coordinates for the featured definitions, never execution steps.
// Bind slots by type and connectivity, not by catalog id or XML declaration order.
const parallel: Slot[] = [
  ['start', 'start', [74, 257], [1]],
  ['parallel', 'fork', [205, 182], [2, 3]],
  ['scriptTask', 'script', [363, 91], [4]],
  ['scriptTask', 'script', [363, 273], [4]],
  ['parallel', 'join', [521, 182], [5]],
  ['end', 'end', [652, 107], []],
]
const branch: Slot[] = [
  ['bpmn:StartEvent', 'start', [109, 245], [1]],
  ['bpmn:ExclusiveGateway', 'decision', [284, 144], [2, 2]],
  ['bpmn:EndEvent', 'end', [584, 144], []],
]

const greeting: Slot[] = [
  ['start', 'start', [115, 158], [1]],
  ['scriptTask', 'script', [300, 82], [2]],
  ['end', 'end', [485, 158], []],
]

function bindSlots(graph: PreviewGraph, slots: Slot[]) {
  if (graph.nodes.length !== slots.length) return null
  const remaining = new Set([...graph.nodes].sort((a, b) => a.y - b.y))
  const positions = new Map<string, number>()
  for (const [index, [type, , , targets]] of slots.entries()) {
    const match = [...remaining].find(
      (node) =>
        node.type === type &&
        graph.edges.filter((edge) => edge.sourceId === node.id).length === targets.length
    )
    if (!match) return null
    positions.set(match.id, index)
    remaining.delete(match)
  }
  const expected = slots.map(([, , , targets]) => [...targets])
  for (const edge of graph.edges) {
    const targets = expected[positions.get(edge.sourceId)!]
    const index = targets.indexOf(positions.get(edge.targetId)!)
    if (index < 0) return null
    targets.splice(index, 1)
  }
  return positions
}

function line([x, y]: Point, [tx, ty]: Point) {
  // Leave room at the leading edge of a tile for the arrowhead.
  const inset = 55 / Math.hypot(tx - x, ty - y)
  return `M${x} ${y} L${tx - (tx - x) * inset} ${ty - (ty - y) * inset}`
}

export function layoutScene(graph: PreviewGraph) {
  const slots =
    graph.nodes.length === parallel.length
      ? parallel
      : graph.nodes.some((node) => node.type === 'scriptTask')
        ? greeting
        : branch
  const positions = bindSlots(graph, slots)
  if (!positions) return null
  const nodes = graph.nodes
    .map((node) => {
      const index = positions.get(node.id)!
      const [, tile, [x, y]] = slots[index]
      return { node, tile, x, y, index }
    })
    .sort((a, b) => a.index - b.index)
  let route = 0
  const paths = graph.edges.map((edge) => {
    const from = positions.get(edge.sourceId)!
    const to = positions.get(edge.targetId)!
    const source = slots[from]
    const target = slots[to]
    const split = source[1] === 'decision'
    const upper = split && route++ === 0
    const path = split
      ? upper
        ? 'M284 144 L420 65 Q434 57 448 65 L535 116'
        : 'M284 144 L420 223 Q434 231 448 223 L535 172'
      : line(source[2], target[2])
    const label = split ? edge.condition || edge.name : undefined
    return {
      edge,
      path,
      label,
      labelY: upper ? 40 : 259,
      delay: split && !upper ? 3.5 : [0, 1, 2, 2, 3][from],
    }
  })
  return { nodes, paths, viewBox: slots === greeting ? '0 0 600 252' : '0 0 726 368' }
}
