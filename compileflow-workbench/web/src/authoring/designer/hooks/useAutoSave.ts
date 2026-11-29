import { App } from 'antd'
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import type { AppDispatch } from '@/app/store'
import { toError } from '@/shared/errors'
import { createLogger } from '@/shared/logging/logger'

import { saveProcess } from '../store/editorSlice'

export const AUTO_SAVE_DEBOUNCE_MS = 30_000
const logger = createLogger('AutoSave')

export interface UseAutoSaveOptions {
  documentId: string | null
  isModified: boolean
  isSaving: boolean
  canSave: boolean
  dispatch: AppDispatch
  debounceMs?: number
}

export function useAutoSave({
  documentId,
  isModified,
  isSaving,
  canSave,
  dispatch,
  debounceMs = AUTO_SAVE_DEBOUNCE_MS,
}: UseAutoSaveOptions): { autoSavePending: boolean } {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const [autoSavePending, setAutoSavePending] = useState(false)
  const timerRef = useRef<number | null>(null)
  const documentLifetime = useRef<object | null>(null)
  const saveEligible = useRef(false)

  useLayoutEffect(() => {
    saveEligible.current = isModified && !isSaving && canSave
  }, [canSave, isModified, isSaving])

  useLayoutEffect(() => {
    documentLifetime.current = {}
    return () => {
      documentLifetime.current = null
    }
  }, [documentId])

  useEffect(() => {
    if (timerRef.current !== null) {
      clearTimeout(timerRef.current)
      timerRef.current = null
    }
    setAutoSavePending(false)

    if (!isModified || isSaving || !canSave) {
      return
    }

    const lifetime = documentLifetime.current
    setAutoSavePending(true)
    timerRef.current = window.setTimeout(() => {
      // A commit can retire this document or its save eligibility before passive cleanup.
      if (documentLifetime.current !== lifetime || !saveEligible.current) return
      timerRef.current = null
      setAutoSavePending(false)
      void dispatch(saveProcess({ createSnapshot: false }))
        .unwrap()
        .catch((error: unknown) => {
          if (documentLifetime.current !== lifetime) return
          message.error(t('designer.autoSave.failed'))
          logger.error('Automatic save failed', toError(error))
        })
    }, debounceMs)

    return () => {
      if (timerRef.current !== null) {
        clearTimeout(timerRef.current)
        timerRef.current = null
      }
    }
  }, [canSave, debounceMs, dispatch, documentId, isModified, isSaving, message, t])

  return { autoSavePending }
}
