import { useEffect, useMemo, useState } from 'react'

import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { serializeEditorProcess } from '../store/editorSlice'

// Coalesce visual editing bursts. XML editing and persistence never rely on a
// delayed projection for the document they actually apply or save.
export const XML_PROJECTION_DELAY_MS = 180

export function useProcessXmlProjection(
  process: UnifiedProcessDefinition | null,
  documentId: string | null,
  eager: boolean
) {
  const [settled, setSettled] = useState({ process, documentId })
  const pending = !eager && settled.documentId === documentId && settled.process !== process
  const source = pending ? settled.process : process
  const result = useMemo(() => serializeEditorProcess(source), [source])

  useEffect(() => {
    if (settled.process === process && settled.documentId === documentId) return
    if (!pending) {
      setSettled({ process, documentId })
      return
    }
    const timer = window.setTimeout(
      () => setSettled({ process, documentId }),
      XML_PROJECTION_DELAY_MS
    )
    return () => window.clearTimeout(timer)
  }, [documentId, pending, process, settled])

  return {
    xml: result.xml,
    error: pending ? null : result.error,
    exportXml: pending || result.error ? undefined : result.xml,
  }
}
