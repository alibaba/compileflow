import { useCallback, useEffect, useRef, useState } from 'react'

import { getExecutionCapabilities, type ExecutionCapabilities } from '@/shared/api/execution'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { toError } from '@/shared/errors'

/** Unknown capabilities fail closed. A failed request never silently selects another engine. */
export function useExecutionCapabilities() {
  const [capabilities, setCapabilities] = useState<ExecutionCapabilities | null>(null)
  const [error, setError] = useState<Error | null>(null)
  const generation = useRef(0)
  const refresh = useCallback(async () => {
    if (isStandaloneMode()) return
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
  }, [])
  useEffect(() => {
    void refresh()
    return () => {
      generation.current += 1
    }
  }, [refresh])
  return { capabilities, error, refresh }
}
