import type { Graph, Scroller } from '@antv/x6'
import { type MutableRefObject, useCallback, useEffect, useRef } from 'react'
import { useStore } from 'react-redux'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import type { RootState } from '@/app/store'

import { readGraphViewport } from '../canvas/graphViewport'
import { recordDocumentViewport } from '../store/documentPresentation'

export function useDocumentViewport(graphRef: MutableRefObject<Graph | null>) {
  const dispatch = useAppDispatch()
  const requestId = useAppSelector((state) => state.editor.present.documentRequestId)
  const store = useStore<RootState>()
  const visible = useAppSelector((state) => state.ui.viewMode !== 'xml')
  // Canvas instances are keyed by the accepted document request, so initial camera
  // is sampled exactly once, not on every subsequent scroll/zoom update.
  const initialViewport = useRef(store.getState().ui.documentViewport).current
  const initialized = useRef(false)
  const last = useRef<ReturnType<typeof readGraphViewport>>(null)
  const capture = useCallback(() => {
    if (!initialized.current || !requestId || !graphRef.current) return
    const current = readGraphViewport(graphRef.current)
    if (current) {
      last.current = current
      dispatch(recordDocumentViewport({ documentRequestId: requestId, viewport: current }))
    }
  }, [dispatch, graphRef, requestId])
  const onViewportInitialized = useCallback(() => {
    initialized.current = true
    capture()
  }, [capture])
  useEffect(() => {
    const graph = graphRef.current
    if (!graph || !requestId) return
    const scroller = graph.getPlugin('scroller') as Scroller | undefined
    let frame = 0
    const update = () => {
      if (!initialized.current || frame) return
      frame = window.requestAnimationFrame(() => {
        frame = 0
        capture()
      })
    }
    graph.on('scale', update)
    graph.on('translate', update)
    scroller?.container.addEventListener('scroll', update, { passive: true })
    return () => {
      if (frame) window.cancelAnimationFrame(frame)
      graph.off('scale', update)
      graph.off('translate', update)
      scroller?.container.removeEventListener('scroll', update)
      // Unmount may occur after a different document loaded: reducer rejects stale request IDs.
      if (last.current)
        dispatch(recordDocumentViewport({ documentRequestId: requestId, viewport: last.current }))
    }
  }, [capture, dispatch, graphRef, requestId])
  return { initialViewport, viewportVisible: visible, onViewportInitialized }
}
