import type { Graph } from '@antv/x6'

import { fitGraphContent, resetGraphView } from './graphViewport'

export type ViewCommand = 'zoom-in' | 'zoom-out' | 'actual-size' | 'fit' | 'recenter'

export function executeViewCommand(
  graph: Graph | null,
  command: ViewCommand,
  available = true
): boolean {
  if (!graph || !available) return false
  switch (command) {
    case 'zoom-in':
      graph.zoom(0.1)
      break
    case 'zoom-out':
      graph.zoom(-0.1)
      break
    case 'actual-size':
      graph.zoomTo(1)
      break
    case 'fit':
      return fitGraphContent(graph)
    case 'recenter':
      resetGraphView(graph)
      break
  }
  return true
}
