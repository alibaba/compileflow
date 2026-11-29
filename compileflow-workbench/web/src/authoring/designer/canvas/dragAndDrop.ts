import { Dnd, Graph } from '@antv/x6'

import { generateId } from '../identifiers'

export function createUnifiedDnd(graph: Graph, dndContainer: HTMLElement): Dnd {
  return new Dnd({
    target: graph,
    dndContainer,
    scaled: true,
    validateNode: () => true,
    getDropNode: (preview) => graph.createNode({ ...preview.toJSON(), id: generateId() }),
  })
}
