import { App } from 'antd'
import { useTranslation } from 'react-i18next'
import { useStore } from 'react-redux'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import type { RootState } from '@/app/store'
import { nodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'

import {
  insertionBlockReason,
  insertableTypes,
  type InsertableNodeType,
} from '../canvas/connectionInsertion'
import { generateId } from '../identifiers'
import { insertNodeOnConnection } from '../store/editorSlice'
import { selectNode, openRightPanelTab } from '../store/uiSlice'

export function useConnectionInsertion(connectionId: string | undefined) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const store = useStore<RootState>()
  const dispatch = useAppDispatch()
  const editor = useAppSelector((state) => state.editor.present)
  const process = editor.currentProcess
  const reason =
    process && connectionId && !editor.isLoading
      ? insertionBlockReason(process, connectionId)
      : 'unavailable'
  const options =
    process && !reason
      ? insertableTypes(process.type).map((type) => ({ type, label: nodeDisplayLabel(t, type) }))
      : []
  const insert = (type: InsertableNodeType) => {
    if (reason || !connectionId || !options.some((option) => option.type === type)) return
    const nodeId = generateId()
    dispatch(
      insertNodeOnConnection({
        connectionId,
        nodeId,
        outgoingId: generateId('flow'),
        type,
        name: nodeDisplayLabel(t, type),
        documentRequestId: editor.documentRequestId,
        expectedChangeToken: editor.changeToken,
      })
    )
    const current = store.getState().editor.present
    if (
      current.documentRequestId !== editor.documentRequestId ||
      !current.currentProcess?.nodes.some((node) => node.id === nodeId)
    ) {
      message.warning(t('studio.insertUnavailable'))
      return
    }
    dispatch(selectNode(nodeId))
    dispatch(
      openRightPanelTab({
        tab: 'properties',
        collapseLeft: window.matchMedia('(max-width: 1200px)').matches,
      })
    )
  }
  return { options, reason, insert }
}
