import type { Cell, Graph } from '@antv/x6'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import {
  readGraphViewport,
  restoreGraphViewport,
  revealGraphCell,
  scheduleInitialGraphFit,
} from '../graphViewport'
import { fitScopeNodes } from '../scopeNavigation'

function graphAt(scale: number, width = 1000, height = 600) {
  const graph = {
    zoom: vi.fn(() => scale),
    zoomTo: vi.fn(),
    centerCell: vi.fn(),
    getPlugin: vi.fn(),
    container: { clientWidth: width, clientHeight: height },
  }
  return { graph, view: graph as unknown as Graph }
}

function cellWithBounds(width: number, height: number) {
  return {
    getBBox: () => ({ width, height, getCenter: () => ({ x: 500, y: 400 }) }),
  } as unknown as Cell
}

describe('revealGraphCell', () => {
  it('zooms a tiny overview to a legible node and centers it', () => {
    const { graph, view } = graphAt(0.2)
    const cell = cellWithBounds(200, 100)
    revealGraphCell(view, cell)
    expect(graph.zoomTo).toHaveBeenCalledWith(1, { center: { x: 500, y: 400 } })
    expect(graph.centerCell).toHaveBeenCalledExactlyOnceWith(cell)
  })

  it.each([0.8, 1, 2])('preserves deliberate zoom at %s', (scale) => {
    const { graph, view } = graphAt(scale)
    const cell = cellWithBounds(200, 100)
    revealGraphCell(view, cell)
    expect(graph.zoomTo).not.toHaveBeenCalled()
    expect(graph.centerCell).toHaveBeenCalledExactlyOnceWith(cell)
  })

  it('limits zoom to the size of a large container', () => {
    const { graph, view } = graphAt(0.2, 1000, 600)
    revealGraphCell(view, cellWithBounds(2000, 1000))
    expect(graph.zoomTo.mock.calls[0]?.[0]).toBeCloseTo(0.452)
  })

  it.each([
    [0, 0],
    [100, 100],
  ])('never zooms out to fit a %s by %s viewport', (width, height) => {
    const { graph, view } = graphAt(0.2, width, height)
    const cell = cellWithBounds(200, 100)
    revealGraphCell(view, cell)
    expect(graph.zoomTo).not.toHaveBeenCalled()
    expect(graph.centerCell).toHaveBeenCalledExactlyOnceWith(cell)
  })
})

describe('large graph viewport capture', () => {
  it.each([0.01, 0.035])(
    'captures and restores a %s overview through the scroller viewport',
    (scale) => {
      const { graph, view } = graphAt(scale)
      const viewport = {
        clientWidth: 400,
        clientHeight: 240,
        getBoundingClientRect: () => ({ left: 10, top: 20, width: 400, height: 240 }),
      }
      const scroller = { container: viewport, resize: vi.fn() }
      graph.getPlugin.mockReturnValue(scroller)
      const clientToLocal = vi.fn(() => ({ x: 14_850, y: 920 }))
      const centerPoint = vi.fn()
      Object.assign(graph, { clientToLocal, centerPoint })

      const captured = readGraphViewport(view)
      expect(clientToLocal).toHaveBeenCalledExactlyOnceWith({ x: 210, y: 140 })
      expect(captured).toEqual({ scale, centerX: 14_850, centerY: 920 })
      expect(restoreGraphViewport(view, captured!)).toBe(true)
      expect(scroller.resize).toHaveBeenCalledExactlyOnceWith(400, 240)
      expect(graph.zoomTo).toHaveBeenCalledExactlyOnceWith(scale)
      expect(centerPoint).toHaveBeenCalledExactlyOnceWith(14_850, 920)
    }
  )
})

describe('initial viewport ownership', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  function initialGraph(width = 1000, height = 600) {
    const base = graphAt(1, width, height)
    const graph = Object.assign(base.graph, {
      getCells: vi.fn(() => [{}]),
      getContentArea: vi.fn(() => ({ getCenter: () => ({ x: 100, y: 200 }) })),
      resize: vi.fn(),
      zoomToRect: vi.fn(),
      centerPoint: vi.fn(),
    })
    return { graph, view: graph as unknown as Graph }
  }

  function scopeGraph() {
    const base = initialGraph()
    const child = { id: 'scope-child', isNode: () => true }
    const area = {
      x: 100,
      y: 200,
      width: 160,
      height: 80,
      getCenter: () => ({ x: 180, y: 240 }),
    }
    const graph = Object.assign(base.graph, {
      getCellById: vi.fn((id: string) => (id === child.id ? child : undefined)),
      getCellsBBox: vi.fn(() => area),
    })
    return { graph, view: graph as unknown as Graph }
  }

  function settle() {
    vi.advanceTimersToNextFrame()
    vi.advanceTimersToNextFrame()
  }

  it.each(['before scheduling', 'between frames'])(
    'preserves explicit navigation %s instead of restoring an old viewport',
    (when) => {
      const { graph, view } = initialGraph()
      const cell = cellWithBounds(160, 80)
      const initialized = vi.fn()
      if (when === 'before scheduling') revealGraphCell(view, cell)
      scheduleInitialGraphFit(view, initialized, { scale: 0.3, centerX: 10, centerY: 20 })
      if (when === 'between frames') {
        vi.advanceTimersToNextFrame()
        revealGraphCell(view, cell)
      }
      settle()
      expect(graph.centerCell).toHaveBeenCalledExactlyOnceWith(cell)
      expect(graph.zoomTo).not.toHaveBeenCalled()
      expect(graph.zoomToRect).not.toHaveBeenCalled()
      expect(graph.centerPoint).not.toHaveBeenCalled()
      expect(initialized).toHaveBeenCalledOnce()
    }
  )

  it.each([false, true])(
    'preserves a scope chosen between initial frames (saved viewport=%s)',
    (savedViewport) => {
      const { graph, view } = scopeGraph()
      const initialized = vi.fn()
      scheduleInitialGraphFit(
        view,
        initialized,
        savedViewport ? { scale: 0.3, centerX: 10, centerY: 20 } : undefined
      )
      vi.advanceTimersToNextFrame()
      expect(fitScopeNodes(view, ['scope-child'])).toBe(true)
      expect(graph.centerPoint).toHaveBeenCalledExactlyOnceWith(180, 240)

      vi.advanceTimersToNextFrame()

      expect(graph.centerPoint).toHaveBeenCalledExactlyOnceWith(180, 240)
      expect(graph.zoomToRect).toHaveBeenCalledOnce()
      expect(graph.zoomTo).not.toHaveBeenCalled()
      expect(graph.getContentArea).not.toHaveBeenCalled()
      expect(initialized).toHaveBeenCalledOnce()
    }
  )

  it.each(['missing node', 'hidden viewport', 'invalid bounds'])(
    'still initializes after scope navigation fails because of %s',
    (reason) => {
      const { graph, view } = scopeGraph()
      if (reason === 'hidden viewport') graph.container.clientWidth = 0
      if (reason === 'invalid bounds') {
        const area = graph.getCellsBBox()
        graph.getCellsBBox.mockReturnValue({ ...area, width: Number.NaN })
      }
      const initialized = vi.fn()
      scheduleInitialGraphFit(view, initialized)
      vi.advanceTimersToNextFrame()
      const targetId = reason === 'missing node' ? 'missing' : 'scope-child'
      expect(fitScopeNodes(view, [targetId])).toBe(false)
      expect(graph.zoomToRect).not.toHaveBeenCalled()
      expect(graph.centerPoint).not.toHaveBeenCalled()
      graph.container.clientWidth = 1000

      vi.advanceTimersToNextFrame()

      expect(graph.getContentArea).toHaveBeenCalledExactlyOnceWith({ useCellGeometry: true })
      expect(graph.zoomToRect).toHaveBeenCalledOnce()
      expect(graph.centerPoint).toHaveBeenCalledExactlyOnceWith(100, 200)
      expect(initialized).toHaveBeenCalledOnce()
    }
  )

  it.each([0.01, 0.035, 0.3, 4])(
    'restores a saved scale of %s without replacing it with an initial fit',
    (scale) => {
      const { graph, view } = initialGraph()
      const initialized = vi.fn()
      scheduleInitialGraphFit(view, initialized, { scale, centerX: 10, centerY: 20 })
      settle()
      expect(graph.zoomTo).toHaveBeenCalledWith(scale)
      expect(graph.centerPoint).toHaveBeenCalledWith(10, 20)
      expect(graph.zoomToRect).not.toHaveBeenCalled()
      expect(initialized).toHaveBeenCalledOnce()
    }
  )

  it('fits loaded content when there was no saved viewport or explicit navigation', () => {
    const { graph, view } = initialGraph()
    const initialized = vi.fn()
    scheduleInitialGraphFit(view, initialized)
    settle()
    expect(graph.zoomToRect).toHaveBeenCalledOnce()
    expect(initialized).toHaveBeenCalledOnce()
  })

  it('keeps navigation ownership after effect cleanup and rescheduling', () => {
    const { graph, view } = initialGraph()
    const oldInitialized = vi.fn()
    const initialized = vi.fn()
    const cancel = scheduleInitialGraphFit(view, oldInitialized)
    vi.advanceTimersToNextFrame()
    revealGraphCell(view, cellWithBounds(160, 80))
    cancel()
    scheduleInitialGraphFit(view, initialized)
    settle()
    expect(graph.zoomToRect).not.toHaveBeenCalled()
    expect(oldInitialized).not.toHaveBeenCalled()
    expect(initialized).toHaveBeenCalledOnce()
  })

  it('does not transfer navigation ownership to another document graph', () => {
    const previous = initialGraph()
    const current = initialGraph()
    revealGraphCell(previous.view, cellWithBounds(160, 80))
    const initialized = vi.fn()
    scheduleInitialGraphFit(current.view, initialized)
    settle()
    expect(current.graph.zoomToRect).toHaveBeenCalledOnce()
    expect(initialized).toHaveBeenCalledOnce()
  })

  it('does not suppress initialization after a reveal in a hidden viewport', () => {
    const { graph, view } = initialGraph(0, 0)
    revealGraphCell(view, cellWithBounds(160, 80))
    graph.container.clientWidth = 1000
    graph.container.clientHeight = 600
    const initialized = vi.fn()
    scheduleInitialGraphFit(view, initialized)
    settle()
    expect(graph.zoomToRect).toHaveBeenCalledOnce()
    expect(initialized).toHaveBeenCalledOnce()
  })
})
