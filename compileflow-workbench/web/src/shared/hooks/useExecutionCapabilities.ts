import {
  createContext,
  createElement,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useMemo,
  useState,
  type ReactNode,
} from 'react'
import { useLocation } from 'react-router-dom'

import { getExecutionCapabilities, type ExecutionCapabilities } from '@/shared/api/execution'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { toError } from '@/shared/errors'
import { ROUTES, isRouteWithin } from '@/shared/navigation/routes'

/** Unknown capabilities fail closed. A failed request never silently selects another engine. */
function useReadExecutionCapabilities(enabled: boolean) {
  const [capabilities, setCapabilities] = useState<ExecutionCapabilities | null>(null)
  const [error, setError] = useState<Error | null>(null)
  const generation = useRef(0)
  const refresh = useCallback(async () => {
    if (!enabled || isStandaloneMode()) return
    const current = ++generation.current
    try {
      const next = await getExecutionCapabilities()
      if (current === generation.current) {
        setCapabilities(next)
        setError(null)
      }
    } catch (failure) {
      if (current === generation.current) {
        setCapabilities(null)
        setError(toError(failure))
      }
    }
  }, [enabled])
  useEffect(() => {
    void refresh()
    return () => {
      generation.current += 1
    }
  }, [refresh])
  return { capabilities, error, refresh }
}

const ExecutionCapabilitiesContext = createContext<ReturnType<
  typeof useReadExecutionCapabilities
> | null>(null)

/** One capability snapshot per application shell. */
export function ExecutionCapabilitiesProvider({ children }: { children: ReactNode }) {
  const { pathname } = useLocation()
  const local = isStandaloneMode() && isRouteWithin(pathname, ROUTES.OPERATE)
  const connected = useReadExecutionCapabilities(!isStandaloneMode())
  const durable = isRouteWithin(pathname, ROUTES.OPERATE_DURABLE_RUNS)
  // A shared link always opens the matching simulation, independent of navigation history.
  const simulation = useMemo<ExecutionCapabilities>(
    () => ({
      target: durable ? 'DURABLE' : 'PROCESS',
      environment: 'PREVIEW',
      admissionEnabled: true,
      previewEnabled: false,
      resultsEnabled: true,
      operatorEnabled: true,
      routeCompletion: 'LOCAL_EXECUTABLE',
    }),
    [durable]
  )
  const value = local ? { ...connected, capabilities: simulation } : connected
  return createElement(ExecutionCapabilitiesContext.Provider, { value }, children)
}

export function useExecutionCapabilities() {
  const shared = useContext(ExecutionCapabilitiesContext)
  const independent = useReadExecutionCapabilities(shared === null)
  return shared ?? independent
}
