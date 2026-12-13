import type { Graph } from '@antv/x6'
import { describe, expect, it, vi } from 'vitest'

import { createContentBoundsCache } from '../contentBoundsCache'

function fixture() {
  const handlers = new Map<string, Set<() => void>>()
  const bounds = { x: -20, y: 10, width: 100, height: 200 }
  const graph = {
    getContentArea: vi.fn(() => ({ ...bounds })),
    model: {
      on: (event: string, fn: () => void) => {
        if (!handlers.has(event)) handlers.set(event, new Set())
        handlers.get(event)!.add(fn)
      },
      off: (event: string, fn: () => void) => handlers.get(event)?.delete(fn),
    },
  }
  const cache = createContentBoundsCache(graph as unknown as Graph)
  const emit = (event: string) => handlers.get(event)?.forEach((fn) => fn())
  return { graph, bounds, cache, handlers, emit }
}

describe('X6 content bounds cache', () => {
  it('reuses exact world geometry and never lets the consumer mutate it', () => {
    const { graph, bounds, cache } = fixture()
    const first = cache.read()
    first.width = 900
    expect(cache.read()).toEqual(bounds)
    expect(cache.read()).toEqual(bounds)
    expect(graph.getContentArea).toHaveBeenCalledExactlyOnceWith({ useCellGeometry: true })
  })

  it.each(['cell:change:*', 'cell:changed', 'cell:added', 'cell:removed', 'reseted'])(
    'invalidates before later %s consumers read geometry',
    (event) => {
      const { graph, bounds, cache, emit } = fixture()
      expect(cache.read()).toEqual(bounds)
      bounds.x = -750
      bounds.width = 900
      const consumer = vi.fn(() => expect(cache.read()).toEqual(bounds))
      graph.model.on(event, consumer)
      emit(event)
      expect(consumer).toHaveBeenCalledOnce()
      expect(graph.getContentArea).toHaveBeenCalledTimes(2)
      cache.read()
      expect(graph.getContentArea).toHaveBeenCalledTimes(2)
    }
  )

  it('releases all listeners and cached geometry with the owning graph', () => {
    const { graph, cache, handlers, bounds } = fixture()
    cache.read()
    cache.dispose()
    expect([...handlers.values()].every((items) => items.size === 0)).toBe(true)
    bounds.x = -100
    expect(cache.read()).toEqual(bounds)
    expect(graph.getContentArea).toHaveBeenCalledTimes(2)
  })
})
