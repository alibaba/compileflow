import type { Graph, Node } from '@antv/x6'

import type { NodePositionUpdate } from '@/shared/processes/types/graphTypes'

type ApplyLayout = (positions: NodePositionUpdate[]) => void
type Axis = 'x' | 'y'
type Alignment = 'start' | 'center' | 'end'

function selectedNodes(graph: Graph): Node[] {
  return graph.getSelectedCells().filter((cell): cell is Node => cell.isNode())
}

function alignSelected(graph: Graph, applyLayout: ApplyLayout, axis: Axis, alignment: Alignment) {
  const nodes = selectedNodes(graph)
  if (nodes.length < 2) return

  const dimension = axis === 'x' ? 'width' : 'height'
  const bounds = nodes.map((node) => node.getBBox())
  const minimum = Math.min(...bounds.map((bound) => bound[axis]))
  const maximum = Math.max(...bounds.map((bound) => bound[axis] + bound[dimension]))
  const fraction = alignment === 'start' ? 0 : alignment === 'center' ? 0.5 : 1
  const target = minimum + (maximum - minimum) * fraction

  applyLayout(
    nodes.map((node) => ({
      id: node.id,
      ...node.position(),
      [axis]: target - node.size()[dimension] * fraction,
    }))
  )
}

function distributeSelected(graph: Graph, applyLayout: ApplyLayout, axis: Axis) {
  const nodes = selectedNodes(graph)
  if (nodes.length < 3) return

  const dimension = axis === 'x' ? 'width' : 'height'
  const sorted = [...nodes].sort((a, b) => a.position()[axis] - b.position()[axis])
  const first = sorted[0]
  const last = sorted[sorted.length - 1]
  const start = first.position()[axis]
  const end = last.position()[axis] + last.size()[dimension]
  const occupied = sorted.reduce((total, node) => total + node.size()[dimension], 0)
  const spacing = (end - start - occupied) / (sorted.length - 1)
  let next = start + first.size()[dimension] + spacing

  // Unchanged endpoints remain explicit anchors when an ancestor also moves.
  applyLayout(
    sorted.map((node, index) => {
      const position = { id: node.id, ...node.position() }
      if (index !== 0 && index !== sorted.length - 1) {
        position[axis] = next
        next += node.size()[dimension] + spacing
      }
      return position
    })
  )
}

/** Computes layout intent; the editor model owns applying it and synchronizing the canvas. */
export function createMultiSelectionTools(graph: Graph, applyLayout: ApplyLayout) {
  return {
    align: {
      alignLeft: () => alignSelected(graph, applyLayout, 'x', 'start'),
      alignRight: () => alignSelected(graph, applyLayout, 'x', 'end'),
      alignTop: () => alignSelected(graph, applyLayout, 'y', 'start'),
      alignBottom: () => alignSelected(graph, applyLayout, 'y', 'end'),
      alignCenterVertical: () => alignSelected(graph, applyLayout, 'x', 'center'),
      alignCenterHorizontal: () => alignSelected(graph, applyLayout, 'y', 'center'),
    },
    distribute: {
      distributeHorizontal: () => distributeSelected(graph, applyLayout, 'x'),
      distributeVertical: () => distributeSelected(graph, applyLayout, 'y'),
    },
  }
}
