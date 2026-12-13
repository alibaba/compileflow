import {
  createContext,
  createElement,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from 'react'

import { getExecutionCapabilities, type ExecutionCapabilities } from '@/shared/api/execution'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { toError } from '@/shared/errors'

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
  const value = useReadExecutionCapabilities(true)
  return createElement(ExecutionCapabilitiesContext.Provider, { value }, children)
}

export function useExecutionCapabilities() {
  const shared = useContext(ExecutionCapabilitiesContext)
  const independent = useReadExecutionCapabilities(shared === null)
  return shared ?? independent
}
