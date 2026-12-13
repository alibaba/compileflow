import type { Graph } from '@antv/x6'

type ContentBounds = Pick<ReturnType<Graph['getContentArea']>, 'x' | 'y' | 'width' | 'height'>

/**
 * Cache X6's own world-space geometry, not rendered SVG bounds or a second
 * layout model. Scroller fitToContent otherwise walks all cells on every zoom.
 *
 * Subscribe to the model before installing Scroller, so the same mutation
 * which asks Scroller to resize also invalidates the previous geometry first.
 * Camera operations do not change model geometry.
 */
export function createContentBoundsCache(graph: Graph) {
  let cached: ContentBounds | undefined
  const invalidate = () => {
    cached = undefined
  }
  const model = graph.model
  model.on('cell:change:*', invalidate)
  model.on('cell:changed', invalidate)
  model.on('cell:added', invalidate)
  model.on('cell:removed', invalidate)
  model.on('reseted', invalidate)

  return {
    read(): ContentBounds {
      if (!cached) {
        const { x, y, width, height } = graph.getContentArea({ useCellGeometry: true })
        cached = { x, y, width, height }
      }
      // Consumers are free to transform the returned rectangle.
      return { ...cached }
    },
    dispose() {
      model.off('cell:change:*', invalidate)
      model.off('cell:changed', invalidate)
      model.off('cell:added', invalidate)
      model.off('cell:removed', invalidate)
      model.off('reseted', invalidate)
      invalidate()
    },
  }
}
