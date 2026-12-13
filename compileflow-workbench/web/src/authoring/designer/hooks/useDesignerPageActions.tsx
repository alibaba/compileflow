import type { Graph } from '@antv/x6'
import { App } from 'antd'
import type { MessageInstance } from 'antd/es/message/interface'
import type { TFunction } from 'i18next'
import {
  type MutableRefObject,
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react'
import { useTranslation } from 'react-i18next'
import type { NavigateFunction } from 'react-router-dom'

import { useAppSelector } from '@/app/hooks'
import type { AppDispatch } from '@/app/store'
import { UndoActionCreators } from '@/app/store'
import { exportBoth } from '@/authoring/designer/canvas/canvasExport'
import { validateDesignerProcess } from '@/authoring/designer/validation/designerProcessValidation'
import { toError } from '@/shared/errors'
import { readUtf8File } from '@/shared/fileText'
import { createLogger } from '@/shared/logging/logger'
import {
  type DesignerEntryDescriptor,
  openDesignerFromWorkspaceProcess,
} from '@/shared/navigation/designerNavigation'
import { ROUTES } from '@/shared/navigation/routes'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import {
  createProcess,
  deleteProcess,
  replaceImportedProcess,
  saveProcess,
  updateProcessInfo,
} from '../store/editorSlice'
import {
  openRightPanelTab,
  selectHasPendingFieldDrafts,
  switchView,
  toggleGridlines,
  togglePanel,
} from '../store/uiSlice'

import type { BeginXmlReplacement } from './useXmlDraft'

interface UseDesignerPageActionsOptions {
  xmlForExport?: string
  beginXmlReplacement: BeginXmlReplacement
  currentProcess: UnifiedProcessDefinition | null
  graph: Graph | null
  dispatch: AppDispatch
  navigate: NavigateFunction
  copyNodes: (nodeIds: string[]) => void
  pasteNodes: () => void
  selectedNodeId: string | null
  entryPayload?: DesignerEntryDescriptor
  operateBinding?: { processCode: string; revision: string } | null
}

type OperateBinding = { processCode: string; revision: string } | null | undefined

const logger = createLogger('useDesignerPageActions')

function useMountedRef() {
  const mounted = useRef(false)
  useLayoutEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
    }
  }, [])
  return mounted
}

const flowXmlFileName = (flow: UnifiedProcessDefinition) =>
  `${flow.name || 'flow'}_${flow.type.toLowerCase()}.xml`

function downloadTextFile(content: string, filename: string, mimeType: string) {
  const blob = new Blob([content], { type: mimeType })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  document.body.appendChild(anchor)
  anchor.click()
  document.body.removeChild(anchor)
  URL.revokeObjectURL(url)
}

function resolveCanvasExportBackground(): string {
  return (
    getComputedStyle(document.documentElement).getPropertyValue('--color-bg-base').trim() ||
    '#ffffff'
  )
}

async function saveCurrentProcess(
  dispatch: AppDispatch,
  mounted: MutableRefObject<boolean>,
  t: TFunction,
  message: MessageInstance,
  isCurrentDraft: () => boolean
) {
  const { currentProcess, documentRequestId, operateBinding } = dispatch(
    (_dispatch, getState) => getState().editor.present
  )
  const ownsDocument = () =>
    mounted.current &&
    dispatch((_dispatch, getState) => {
      const editor = getState().editor.present
      return editor.documentRequestId === documentRequestId && !editor.isLoading
    })
  if (!currentProcess || !ownsDocument()) return false

  try {
    const saved = await dispatch(saveProcess({ createSnapshot: true })).unwrap()
    if (!ownsDocument()) return false
    const clean =
      dispatch((_dispatch, getState) => {
        const state = getState()
        const editor = state.editor.present
        return (
          editor.documentRequestId === saved.documentRequestId &&
          !editor.isModified &&
          !editor.isLoading &&
          !editor.isSaving &&
          !selectHasPendingFieldDrafts(state)
        )
      }) && isCurrentDraft()
    if (clean) {
      message.success(
        operateBinding ? t('designer.save.operateSuccess') : t('designer.save.workspaceSuccess')
      )
    } else {
      message.warning(t('designer.save.newerEdits'))
    }
    return clean
  } catch (error) {
    if (!ownsDocument()) return false
    logger.error('Failed to save designer flow', toError(error))
    // Incomplete executable configuration is allowed in a saved draft.
    message.error(t('designer.save.failed'))
    return false
  }
}

function useSaveNavigationActions({
  dispatch,
  exitRoute,
  navigate,
  t,
}: {
  dispatch: AppDispatch
  exitRoute: string
  navigate: NavigateFunction
  t: TFunction
}) {
  const { message } = App.useApp()
  const mounted = useMountedRef()
  const handleSave = useCallback(
    (isCurrentDraft: () => boolean = () => true) =>
      saveCurrentProcess(dispatch, mounted, t, message, isCurrentDraft),
    [dispatch, message, mounted, t]
  )

  const handleBack = useCallback(() => {
    void navigate(exitRoute)
  }, [exitRoute, navigate])

  return { handleBack, handleSave }
}

function useClipboardActions({
  copyNodes,
  graph,
  pasteNodes,
  selectedNodeId,
  t,
}: Pick<UseDesignerPageActionsOptions, 'copyNodes' | 'graph' | 'pasteNodes' | 'selectedNodeId'> & {
  t: TFunction
}) {
  const { message } = App.useApp()
  const handleCopy = useCallback(() => {
    const selectedNodeIds =
      graph
        ?.getSelectedCells()
        .filter((cell) => cell.isNode())
        .map((cell) => cell.id) ?? []
    const nodeIds = graph ? selectedNodeIds : selectedNodeId ? [selectedNodeId] : []
    if (nodeIds.length === 0) {
      message.warning(t('designer.actions.selectNodeToCopy'))
      return
    }
    copyNodes(nodeIds)
  }, [copyNodes, graph, message, selectedNodeId, t])

  const handlePaste = useCallback(() => {
    pasteNodes()
  }, [pasteNodes])

  return { handleCopy, handlePaste }
}

function useMetadataActions(
  currentProcess: UnifiedProcessDefinition | null,
  dispatch: AppDispatch
) {
  const handleUpdateName = useCallback(
    (name: string) => {
      if (!currentProcess) return
      dispatch(updateProcessInfo({ name, updatedAt: Date.now() }))
    },
    [currentProcess, dispatch]
  )

  return { handleUpdateName }
}

function useFileActions({
  currentProcess,
  dispatch,
  graph,
  t,
  beginXmlReplacement,
  xmlForExport,
}: {
  xmlForExport?: string
  currentProcess: UnifiedProcessDefinition | null
  dispatch: AppDispatch
  graph: Graph | null
  t: TFunction
  beginXmlReplacement: UseDesignerPageActionsOptions['beginXmlReplacement']
}) {
  const { message } = App.useApp()
  const mounted = useMountedRef()
  const closeExportMessage = useRef<ReturnType<MessageInstance['success']> | null>(null)
  useEffect(
    () => () => {
      closeExportMessage.current?.()
      closeExportMessage.current = null
    },
    []
  )
  const handleExportXml = useCallback(() => {
    if (!currentProcess) {
      message.warning(t('designer.actions.noProcessToExport'))
      return
    }
    try {
      downloadTextFile(
        xmlForExport ?? generateProcessXml(currentProcess),
        flowXmlFileName(currentProcess),
        'application/xml;charset=utf-8'
      )
      closeExportMessage.current?.()
      closeExportMessage.current = message.success(t('designer.actions.exportXmlSuccess'))
    } catch (error) {
      logger.error('Failed to export XML', toError(error))
      message.error(t('designer.actions.exportXmlFailed'))
    }
  }, [currentProcess, message, t, xmlForExport])

  const handleImportXml = useCallback(() => {
    if (!currentProcess) return
    const replaceXml = beginXmlReplacement()
    if (!replaceXml) {
      message.warning(t('designer.xmlEditor.discardMessage'))
      dispatch(switchView('xml'))
      return
    }
    const { documentRequestId: documentId, changeToken } = dispatch(
      (_dispatch, getState) => getState().editor.present
    )
    const ownsDocument = () =>
      mounted.current &&
      dispatch((_dispatch, getState) => {
        const editor = getState().editor.present
        return editor.documentRequestId === documentId && !editor.isLoading
      })
    const input = document.createElement('input')
    input.type = 'file'
    input.accept = '.xml,.bpmn,.bpm'
    input.onchange = async (event: Event) => {
      const file = (event.target as HTMLInputElement).files?.[0]
      if (!file) return
      try {
        const xmlText = await readUtf8File(file)
        if (!ownsDocument()) return
        const changedWhileReading = dispatch((_dispatch, getState) => {
          const state = getState()
          return (
            state.editor.present.changeToken !== changeToken || selectHasPendingFieldDrafts(state)
          )
        })
        if (changedWhileReading) {
          message.warning(t('designer.actions.importXmlDraftChanged'))
          return
        }
        const replaced = replaceXml(() => {
          dispatch(
            replaceImportedProcess({
              xml: xmlText,
              type: currentProcess.type,
              documentRequestId: documentId,
              preferXmlName: true,
            })
          )
        })
        if (!ownsDocument()) return
        if (!replaced) {
          message.warning(t('designer.actions.importXmlDraftChanged'))
          return
        }
        message.success(t('designer.actions.importXmlSuccess'))
      } catch (error) {
        if (!ownsDocument()) return
        logger.error('Failed to import XML', toError(error))
        message.error(
          t('designer.actions.importXmlFailed', {
            message: toError(error, t('designer.actions.importXmlInvalid')).message,
          })
        )
      }
    }
    document.body.appendChild(input)
    input.click()
    document.body.removeChild(input)
  }, [beginXmlReplacement, currentProcess, dispatch, message, mounted, t])

  const handleExportImage = useCallback(async () => {
    if (!graph) {
      message.warning(t('designer.actions.canvasNotReady'))
      return
    }
    try {
      await exportBoth(graph, {
        filename: currentProcess?.name || `flow_${Date.now()}`,
        // Canvas fillStyle does not resolve CSS custom-property expressions. Pass the computed
        // color so PNG and standalone SVG exports match the active light/dark theme.
        backgroundColor: resolveCanvasExportBackground(),
      })
      message.success(t('designer.actions.exportImageSuccess'))
    } catch (error) {
      logger.error('Failed to export canvas image', toError(error))
      message.error(t('designer.actions.exportImageFailed'))
    }
  }, [currentProcess, graph, message, t])

  return { handleExportImage, handleExportXml, handleImportXml }
}

function useProcessLifecycleActions({
  currentProcess,
  dispatch,
  navigate,
  operateBinding,
  t,
}: {
  currentProcess: UnifiedProcessDefinition | null
  dispatch: AppDispatch
  navigate: NavigateFunction
  operateBinding: OperateBinding
  t: TFunction
}) {
  const { message } = App.useApp()
  const mounted = useMountedRef()
  // A confirmation retains the document that created its callback.
  const documentRequestId = useAppSelector((state) => state.editor.present.documentRequestId)
  const ownsDocument = useCallback(
    (documentRequestId: string | null) =>
      mounted.current &&
      dispatch((_dispatch, getState) => {
        const editor = getState().editor.present
        return editor.documentRequestId === documentRequestId && !editor.isLoading
      }),
    [dispatch, mounted]
  )
  const handleDuplicate = useCallback(async () => {
    const process = dispatch((_dispatch, getState) => getState().editor.present.currentProcess)
    if (!process || !ownsDocument(documentRequestId)) return
    if (operateBinding) {
      message.warning(t('designer.actions.duplicateOperateUnavailable'))
      return
    }

    try {
      const xml = generateProcessXml(process)
      const creating = dispatch(
        createProcess({
          type: process.type,
          name: `${process.name}${t('designer.actions.duplicateSuffix')}`,
          definition: xml,
        })
      )
      const duplicate = await creating.unwrap()
      if (!ownsDocument(creating.requestId)) return
      openDesignerFromWorkspaceProcess(
        navigate,
        {
          processId: duplicate.flow.id,
          modelType: duplicate.flow.type,
        },
        { replace: true }
      )
      message.success(t('designer.actions.duplicateSuccess'))
    } catch (error) {
      if (!ownsDocument(documentRequestId)) return
      logger.error('Failed to duplicate flow', toError(error))
      message.error(t('designer.actions.duplicateFailed'))
    }
  }, [dispatch, documentRequestId, message, navigate, operateBinding, ownsDocument, t])

  const handleDelete = useCallback(async () => {
    if (!ownsDocument(documentRequestId)) return
    if (!currentProcess?.id) return
    try {
      const deleting = dispatch(deleteProcess(currentProcess.id))
      await deleting.unwrap()
      if (!ownsDocument(deleting.requestId)) return
      message.success(
        t(operateBinding ? 'designer.delete.operateSuccess' : 'designer.actions.deleteSuccess')
      )
      void navigate(operateBinding ? ROUTES.OPERATE_PROCESSES : ROUTES.BUILD)
    } catch (error) {
      if (!ownsDocument(documentRequestId)) return
      logger.error('Failed to delete designer flow', toError(error))
      message.error(t('designer.actions.deleteFailed'))
    }
  }, [
    currentProcess,
    dispatch,
    documentRequestId,
    message,
    navigate,
    operateBinding,
    ownsDocument,
    t,
  ])

  return { handleDelete, handleDuplicate }
}

function usePanelActions({ dispatch, t }: { dispatch: AppDispatch; t: TFunction }) {
  const { message } = App.useApp()
  const collapseLeftForRightPanel = () => window.innerWidth <= 768
  const handleValidate = useCallback(() => {
    dispatch(
      openRightPanelTab({
        tab: 'validation',
        collapseLeft: collapseLeftForRightPanel(),
      })
    )
    const flow = dispatch((_dispatch, getState) => getState().editor.present.currentProcess)
    if (!flow) return
    const result = validateDesignerProcess(flow)
    if (result.valid && result.issues.length === 0) {
      message.success(t('designer.validation.toast.passed'))
    } else if (result.errorCount > 0) {
      message.error(t('designer.validation.toast.errors', { count: result.errorCount }))
    } else {
      message.warning(t('designer.validation.toast.warnings', { count: result.warningCount }))
    }
  }, [dispatch, message, t])

  const handleDebug = useCallback(() => {
    dispatch(
      openRightPanelTab({
        tab: 'debug',
        collapseLeft: collapseLeftForRightPanel(),
      })
    )
  }, [dispatch])

  const handleToggleGrid = useCallback(() => {
    dispatch(toggleGridlines())
  }, [dispatch])

  const handleSearch = useCallback(() => {
    dispatch(togglePanel('showSearch'))
  }, [dispatch])

  const handleShowShortcuts = useCallback(() => {
    dispatch(togglePanel('showShortcuts'))
  }, [dispatch])

  const handleShowHelp = useCallback(() => {
    dispatch(togglePanel('showHelpDocs'))
  }, [dispatch])

  return {
    handleDebug,
    handleSearch,
    handleShowHelp,
    handleShowShortcuts,
    handleToggleGrid,
    handleValidate,
  }
}

function useProcessVariablesDialog() {
  const [open, setOpen] = useState(false)
  const handleOpen = useCallback(() => setOpen(true), [])
  const handleClose = useCallback(() => setOpen(false), [])

  const state = useMemo(
    () => ({
      open,
      onOpen: handleOpen,
      onClose: handleClose,
    }),
    [handleClose, handleOpen, open]
  )

  return { handleShowVariables: handleOpen, processVariablesDialog: state }
}

export function useDesignerPageActions({
  currentProcess,
  graph,
  dispatch,
  navigate,
  copyNodes,
  pasteNodes,
  selectedNodeId,
  entryPayload,
  operateBinding,
  beginXmlReplacement,
  xmlForExport,
}: UseDesignerPageActionsOptions) {
  const { t } = useTranslation()
  const exitRoute =
    entryPayload?.source === 'operateProcessCode' ? ROUTES.OPERATE_PROCESSES : ROUTES.BUILD

  const { handleBack, handleSave } = useSaveNavigationActions({
    dispatch,
    exitRoute,
    navigate,
    t,
  })
  const { handleCopy, handlePaste } = useClipboardActions({
    copyNodes,
    graph,
    pasteNodes,
    selectedNodeId,
    t,
  })
  const { handleUpdateName } = useMetadataActions(currentProcess, dispatch)
  const { handleExportImage, handleExportXml, handleImportXml } = useFileActions({
    currentProcess,
    dispatch,
    graph,
    t,
    beginXmlReplacement,
    xmlForExport,
  })
  const { handleDelete, handleDuplicate } = useProcessLifecycleActions({
    currentProcess,
    dispatch,
    navigate,
    operateBinding,
    t,
  })
  const {
    handleDebug,
    handleSearch,
    handleShowHelp,
    handleShowShortcuts,
    handleToggleGrid,
    handleValidate,
  } = usePanelActions({ dispatch, t })
  const handleShowXmlEditor = useCallback(() => {
    dispatch(switchView('xml'))
  }, [dispatch])
  const { handleShowVariables, processVariablesDialog } = useProcessVariablesDialog()

  const handleUndo = useCallback(() => {
    dispatch(UndoActionCreators.undo())
  }, [dispatch])

  const handleRedo = useCallback(() => {
    dispatch(UndoActionCreators.redo())
  }, [dispatch])

  const actions = useMemo(
    () => ({
      onBack: handleBack,
      onSave: handleSave,
      onUndo: handleUndo,
      onRedo: handleRedo,
      onCopy: handleCopy,
      onPaste: handlePaste,
      onUpdateName: handleUpdateName,
      onExportXml: handleExportXml,
      onImportXml: handleImportXml,
      onExportImage: handleExportImage,
      onDuplicate: handleDuplicate,
      onDelete: handleDelete,
      onValidate: handleValidate,
      onDebug: handleDebug,
      onToggleGrid: handleToggleGrid,
      onSearch: handleSearch,
      onShowShortcuts: handleShowShortcuts,
      onShowVariables: handleShowVariables,
      onShowHelp: handleShowHelp,
      onShowXmlEditor: handleShowXmlEditor,
    }),
    [
      handleBack,
      handleCopy,
      handleDebug,
      handleDelete,
      handleDuplicate,
      handleExportImage,
      handleExportXml,
      handleImportXml,
      handleRedo,
      handleSave,
      handleSearch,
      handleShowHelp,
      handleShowShortcuts,
      handleShowVariables,
      handleShowXmlEditor,
      handleToggleGrid,
      handleUndo,
      handleUpdateName,
      handleValidate,
      handlePaste,
    ]
  )

  return {
    actions,
    processVariablesDialog,
  }
}
