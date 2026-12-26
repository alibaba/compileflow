import { type ComponentType, lazy, type LazyExoticComponent } from 'react'

export class RouteLoadError extends Error {
  constructor(
    cause: unknown,
    readonly reset: () => void
  ) {
    super(cause instanceof Error ? cause.message : 'Route module failed to load', { cause })
    this.name = 'RouteLoadError'
  }
}

/** React.lazy caches a rejected import. Replace only that type on explicit retry. */
export function lazyRoute(load: () => Promise<{ default: ComponentType }>) {
  function createPage(): LazyExoticComponent<ComponentType> {
    const current = lazy(async () => {
      try {
        return await load()
      } catch (cause) {
        throw new RouteLoadError(cause, () => {
          if (Page === current) Page = createPage()
        })
      }
    })
    return current
  }

  let Page = createPage()
  return function RoutePage() {
    return <Page />
  }
}
