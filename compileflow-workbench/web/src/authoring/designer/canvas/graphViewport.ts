import type { Cell, Graph, Scroller } from '@antv/x6'

import { type GraphViewport, validViewport } from '../store/documentPresentation'

import { MIN_GRAPH_SCALE } from './graphScale'

const DEFAULT_PADDING = 48
const MAX_SCALE = 1

// Each document owns its Graph. Explicit navigation must survive a later initial fit.
const navigatedGraphs = new WeakSet<Graph>()

function readViewport(graph: Graph) {
  const scroller = graph.getPlugin('scroller') as Scroller | undefined
  const { clientHeight: height, clientWidth: width } = scroller?.container ?? graph.container
  return { height, width }
}

/** Keep successful explicit navigation ahead of pending initial viewport setup. */
export function markGraphNavigated(graph: Graph): void {
  const { width, height } = readViewport(graph)
  if (width > 1 && height > 1) navigatedGraphs.add(graph)
}

/**
 * Keep X6's internal viewport in sync with the flex-sized DOM container before
 * calculating a fit. Scroller can be created while Ant Layout is still
 * resolving its side panels, so its first size is not always the final size.
 */
function resizeGraphToContainer(graph: Graph): boolean {
  const { height, width } = readViewport(graph)
  if (width <= 0 || height <= 0) return false
  const scroller = graph.getPlugin('scroller') as Scroller | undefined
  if (scroller) {
    scroller.resize(width, height)
  } else {
    graph.resize(width, height)
  }
  return true
}

/** Fit all process cells into the *actual* canvas viewport and keep 100% as the maximum zoom. */
export function fitGraphContent(graph: Graph, padding = DEFAULT_PADDING): boolean {
  if (graph.getCells().length === 0 || !resizeGraphToContainer(graph)) return false

  const contentArea = graph.getContentArea({ useCellGeometry: true })
  const { height, width } = readViewport(graph)

  graph.zoomToRect(contentArea, {
    contentArea,
    maxScale: MAX_SCALE,
    minScale: MIN_GRAPH_SCALE,
    padding,
    preserveAspectRatio: true,
    viewportArea: { x: 0, y: 0, width, height },
  })
  graph.centerPoint(contentArea.getCenter().x, contentArea.getCenter().y)
  return true
}

/** Restore 100% zoom while keeping the process, rather than the virtual page, centered. */
export function resetGraphView(graph: Graph): void {
  if (graph.getCells().length === 0 || !resizeGraphToContainer(graph)) {
    graph.zoomTo(1)
    return
  }

  const center = graph.getContentArea({ useCellGeometry: true }).getCenter()
  graph.zoomTo(1, { center })
  graph.centerPoint(center.x, center.y)
}

/** An explicit navigation command should reveal a legible node, not just a dot in an overview. */
export function revealGraphCell(graph: Graph, cell: Cell): void {
  const { width, height } = readViewport(graph)
  const scale = graph.zoom()
  if (scale < 0.8) {
    const bounds = cell.getBBox()
    // Large subprocesses must still fit the available viewport. Preserve deliberate
    // zoom at readable scales, and never zoom out just to navigate.
    const readableScale = Math.min(
      MAX_SCALE,
      (width - DEFAULT_PADDING * 2) / Math.max(1, bounds.width),
      (height - DEFAULT_PADDING * 2) / Math.max(1, bounds.height)
    )
    if (Number.isFinite(readableScale) && readableScale > scale) {
      graph.zoomTo(readableScale, { center: bounds.getCenter() })
    }
  }
  graph.centerCell(cell)
  markGraphNavigated(graph)
}

export function readGraphViewport(graph: Graph): GraphViewport | null {
  const scroller = graph.getPlugin('scroller') as Scroller | undefined
  const rect = (scroller?.container ?? graph.container).getBoundingClientRect()
  if (rect.width <= 1 || rect.height <= 1) return null
  const center = graph.clientToLocal({
    x: rect.left + rect.width / 2,
    y: rect.top + rect.height / 2,
  })
  const viewport = { scale: graph.zoom(), centerX: center.x, centerY: center.y }
  return validViewport(viewport) ? viewport : null
}

export function restoreGraphViewport(graph: Graph, viewport: GraphViewport): boolean {
  if (!validViewport(viewport) || !resizeGraphToContainer(graph)) return false
  graph.zoomTo(viewport.scale)
  graph.centerPoint(viewport.centerX, viewport.centerY)
  return true
}

/** Wait until flex layout and X6 cell rendering have both settled. */
export function scheduleInitialGraphFit(
  graph: Graph,
  onFitted: () => void,
  viewport?: GraphViewport | null
): () => void {
  let secondFrame = 0
  const firstFrame = window.requestAnimationFrame(() => {
    secondFrame = window.requestAnimationFrame(() => {
      if (
        navigatedGraphs.has(graph) ||
        (viewport && restoreGraphViewport(graph, viewport)) ||
        fitGraphContent(graph)
      )
        onFitted()
    })
  })

  return () => {
    window.cancelAnimationFrame(firstFrame)
    if (secondFrame) window.cancelAnimationFrame(secondFrame)
  }
}
