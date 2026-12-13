import { useCallback, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { toError } from '@/shared/errors'

export type BeginXmlReplacement = () => ((apply: () => void) => boolean) | null

export function useXmlDraft({
  sourceXml: projectedXml,
  readSourceXml,
  documentId,
  onApply,
}: {
  sourceXml: string
  readSourceXml?: () => string
  documentId: string | null
  onApply: (xml: string) => void
}) {
  const { t } = useTranslation()
  const [draft, setDraft] = useState(projectedXml)
  const [isDirty, setIsDirty] = useState(false)
  // A hidden dirty editor must still compare against the exact canvas revision.
  const sourceXml = isDirty && readSourceXml ? readSourceXml() : projectedXml
  const [error, setError] = useState<string | null>(null)
  const buffer = useRef({ draft: sourceXml, baseXml: sourceXml, dirty: false, version: 0 })
  const identity = useRef(documentId)

  useLayoutEffect(() => {
    if (identity.current !== documentId) {
      buffer.current.version += 1
      identity.current = documentId
      buffer.current.dirty = false
      setIsDirty(false)
      setError(null)
    }
    // Independent edits may converge on the same content without an overwrite.
    if (buffer.current.dirty && buffer.current.draft === sourceXml) {
      buffer.current.dirty = false
      setIsDirty(false)
      setError(null)
    }
    if (!buffer.current.dirty) {
      buffer.current.draft = sourceXml
      buffer.current.baseXml = sourceXml
      setDraft(sourceXml)
    }
  }, [sourceXml, documentId, isDirty])

  const handleChange = useCallback(
    (value: string | undefined) => {
      if (identity.current !== documentId) return
      buffer.current.version += 1
      const next = value ?? ''
      const currentSource = readSourceXml?.() ?? sourceXml
      if (!buffer.current.dirty || next === currentSource) buffer.current.baseXml = currentSource
      buffer.current.draft = next
      buffer.current.dirty = next !== currentSource
      setDraft(next)
      setIsDirty(buffer.current.dirty)
      setError(null)
    },
    [documentId, readSourceXml, sourceXml]
  )

  const applyDraft = useCallback(
    (overwrite: boolean) => {
      if (identity.current !== documentId) return false
      if (!buffer.current.dirty) return true
      // The XML buffer and canvas can be edited independently. Applying a stale buffer
      // must require the author's explicit choice rather than silently discarding a canvas edit.
      if (!overwrite && buffer.current.baseXml !== (readSourceXml?.() ?? sourceXml)) return false
      try {
        onApply(buffer.current.draft)
        buffer.current.version += 1
        buffer.current.dirty = false
        setIsDirty(false)
        setError(null)
        return true
      } catch (err) {
        setError(toError(err, t('designer.xmlEditor.applyFailed')).message)
        return false
      }
    },
    [documentId, onApply, readSourceXml, sourceXml, t]
  )
  const handleApply = useCallback(() => applyDraft(false), [applyDraft])
  const handleOverwrite = useCallback(() => applyDraft(true), [applyDraft])

  const save = useCallback(
    async (
      persist: (isCurrentDraft: () => boolean) => Promise<boolean>,
      onApplyRejected?: () => void
    ) => {
      if (identity.current !== documentId) return false
      const version = buffer.current.version + (buffer.current.dirty ? 1 : 0)
      if (!handleApply()) {
        onApplyRejected?.()
        return false
      }
      if (version !== buffer.current.version) return false
      const isCurrentDraft = () =>
        identity.current === documentId &&
        version === buffer.current.version &&
        !buffer.current.dirty
      const saved = await persist(isCurrentDraft)
      return saved && isCurrentDraft()
    },
    [documentId, handleApply]
  )

  const beginReplacement = useCallback<BeginXmlReplacement>(() => {
    if (identity.current !== documentId) return () => false
    // Undo only restores canvas history. Resolve the separate XML buffer before replacing it.
    if (buffer.current.dirty) return null
    const version = ++buffer.current.version
    return (apply: () => void) => {
      if (identity.current !== documentId || buffer.current.version !== version) return false
      apply()
      buffer.current.version += 1
      buffer.current.dirty = false
      setIsDirty(false)
      setError(null)
      return true
    }
  }, [documentId])

  return {
    draft,
    isDirty,
    isConflicted: isDirty && buffer.current.baseXml !== sourceXml,
    error,
    handleChange,
    handleApply,
    handleOverwrite,
    save,
    beginReplacement,
    handleReset: () => handleChange(readSourceXml?.() ?? sourceXml),
    clearError: () => setError(null),
  }
}
