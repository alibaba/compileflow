import { useId, useLayoutEffect } from 'react'

import { useAppDispatch } from '@/app/hooks'

import { setPendingFieldDraft } from '../store/uiSlice'

/** Protect local field buffers without committing their intermediate values to history. */
export function usePendingFieldDraft(documentRequestId: string | null, pending: boolean) {
  const dispatch = useAppDispatch()
  const ownerId = useId()

  useLayoutEffect(() => {
    if (!documentRequestId || !pending) return
    dispatch(setPendingFieldDraft({ ownerId, documentRequestId, pending: true }))
    return () => {
      dispatch(setPendingFieldDraft({ ownerId, documentRequestId, pending: false }))
    }
  }, [dispatch, documentRequestId, ownerId, pending])
}
