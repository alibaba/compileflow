import type { Graph } from '@antv/x6'
import { Alert, Button } from 'antd'
import { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useLocation } from 'react-router-dom'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import {
  readPublicationDiagnosticState,
  type PublicationDiagnosticTarget,
} from '@/shared/navigation/publicationDiagnostic'

import { revealGraphCell } from '../canvas/graphViewport'
import { selectCurrentProcess, selectOperateBinding } from '../store/editorSlice'
import { openRightPanelTab, selectNode, selectViewMode, switchView } from '../store/uiSlice'

interface DiagnosticEntryProps {
  processCode: string | null
  graph: Graph | null
  dirty: boolean
}

function useDiagnosticStatus(target: PublicationDiagnosticTarget, dirty: boolean) {
  const process = useAppSelector(selectCurrentProcess)
  const binding = useAppSelector(selectOperateBinding)
  const blocked = useAppSelector((state) => {
    const editor = state.editor.present
    return Boolean(editor.conflict) || editor.isLoading || editor.isSaving
  })
  if (
    binding?.processCode !== target.processCode ||
    binding.revision !== target.revision ||
    process?.code !== target.processCode
  )
    return 'stale'
  if (dirty || blocked) return 'changed'
  if (!process.nodes.some((node) => node.id === target.nodeId)) return 'missing'
  return 'location'
}

function useDiagnosticLocation(
  target: PublicationDiagnosticTarget,
  graph: Graph | null,
  canLocate: boolean,
  dismissed: boolean
) {
  const dispatch = useAppDispatch()
  const viewMode = useAppSelector(selectViewMode)
  const [pendingLocate, setPendingLocate] = useState(true)
  useEffect(() => {
    if (!pendingLocate || dismissed) return
    if (!canLocate) {
      setPendingLocate(false)
      return
    }
    if (viewMode === 'xml') {
      dispatch(switchView('visual'))
      return
    }
    const cell = graph?.getCellById(target.nodeId)
    if (!graph || !cell?.isNode()) return
    dispatch(selectNode(target.nodeId))
    dispatch(openRightPanelTab({ tab: 'properties', collapseLeft: false }))
    revealGraphCell(graph, cell)
    setPendingLocate(false)
  }, [canLocate, dismissed, dispatch, graph, pendingLocate, target.nodeId, viewMode])
  return () => setPendingLocate(true)
}

function DiagnosticNotice({
  target,
  graph,
  dirty,
}: Omit<DiagnosticEntryProps, 'processCode'> & { target: PublicationDiagnosticTarget }) {
  const { t } = useTranslation()
  const [dismissed, setDismissed] = useState(false)
  const status = useDiagnosticStatus(target, dirty)
  const canLocate = status === 'location'
  const locate = useDiagnosticLocation(target, graph, canLocate, dismissed)
  if (dismissed) return null
  return (
    <Alert
      type={canLocate ? 'info' : 'warning'}
      showIcon
      closable
      onClose={() => setDismissed(true)}
      title={t('designer.publicationDiagnostic.title', { problemCode: target.problemCode })}
      description={
        <>
          {t(`designer.publicationDiagnostic.${status}`, { nodeId: target.nodeId })}
          {canLocate && target.fieldPath && (
            <> · {t('process.preflightField', { fieldPath: target.fieldPath })}</>
          )}
        </>
      }
      action={
        canLocate && (
          <Button size="small" onClick={locate}>
            {t('designer.publicationDiagnostic.locate')}
          </Button>
        )
      }
    />
  )
}

/** Navigation context is not document content, a save intent, or a new validation result. */
export function PublicationDiagnosticNotice({ processCode, ...props }: DiagnosticEntryProps) {
  const { state, key } = useLocation()
  const target = readPublicationDiagnosticState(state, processCode)
  if (!target) return null
  return <DiagnosticNotice key={key} target={target} {...props} />
}
