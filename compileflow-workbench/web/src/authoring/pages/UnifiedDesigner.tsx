import { ApartmentOutlined, CodeOutlined, SplitCellsOutlined } from '@ant-design/icons'
import type { Graph } from '@antv/x6'
import { Alert, App, Button, Result, Skeleton, Tabs } from 'antd'
import { type ReactNode, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { flushSync } from 'react-dom'
import { useTranslation } from 'react-i18next'
import { useStore } from 'react-redux'
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import type { RootState } from '@/app/store'
import {
  clearWarnings,
  replaceImportedProcess,
  selectCanRedo,
  selectCanUndo,
  selectCurrentProcess,
  selectCurrentProcessXml,
  selectIsModified,
  selectIsSaving,
  selectOperateBinding,
  selectWarnings,
} from '@/authoring/designer/store/editorSlice'
import {
  openRightPanelTab,
  selectHasPendingFieldDrafts,
  selectNode,
  selectSelectedNodeId,
  selectShowGridlines,
  selectViewMode,
  switchView,
} from '@/authoring/designer/store/uiSlice'
import { type DesignerViewMode, isDesignerViewMode } from '@/authoring/designer/types/designerView'
import { preloadMonacoEditor } from '@/shared/components/LazyMonacoEditor'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { createLogger } from '@/shared/logging/logger'
import {
  type DesignerEntryDescriptor,
  parseDesignerEntryDescriptor,
} from '@/shared/navigation/designerNavigation'
import { ROUTES } from '@/shared/navigation/routes'
import { translateParseWarning } from '@/shared/processes/serialization/xmlParseWarningI18n'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { revealGraphCell } from '../designer/canvas/graphViewport'
import BpmnDesigner from '../designer/components/BpmnDesigner'
import DesignerHeader from '../designer/components/DesignerHeader'
import { DesignerJavaAction } from '../designer/components/DesignerJavaAction'
import DesignerStatusBar from '../designer/components/DesignerStatusBar'
import { DocumentSessionBar } from '../designer/components/DocumentSessionBar'
import LocalSnapshotsModal from '../designer/components/LocalSnapshotsModal'
import { ProcessConflictAlert } from '../designer/components/ProcessConflictAlert'
import { PublicationDiagnosticNotice } from '../designer/components/PublicationDiagnosticNotice'
import TbbpmDesigner from '../designer/components/TbbpmDesigner'
import { XmlCodeEditorPanel } from '../designer/components/XmlCodeEditorPanel'
import { useAutoSave } from '../designer/hooks/useAutoSave'
import { useClipboard } from '../designer/hooks/useClipboard'
import { useDesignerPageActions } from '../designer/hooks/useDesignerPageActions'
import {
  createDesignerShortcuts,
  useKeyboardShortcuts,
} from '../designer/hooks/useKeyboardShortcuts'
import { usePendingFieldDraft } from '../designer/hooks/usePendingFieldDraft'
import { useProcessXmlProjection } from '../designer/hooks/useProcessXmlProjection'
import { useUnsavedChangesGuard } from '../designer/hooks/useUnsavedChangesGuard'
import { useXmlDraft } from '../designer/hooks/useXmlDraft'
import { useProcessInitialization } from '../hooks/useProcessInitialization'

import { requestedExampleNode } from './exampleNodeSelection'

import './UnifiedDesigner.css'
import './DesignerPage.css'

declare const __COMPILEFLOW_STANDALONE__: boolean
const standalone =
  typeof __COMPILEFLOW_STANDALONE__ === 'boolean' ? __COMPILEFLOW_STANDALONE__ : isStandaloneMode()

const log = createLogger('UnifiedDesigner')

type DesignerPageActionsResult = ReturnType<typeof useDesignerPageActions>
type DesignerActions = DesignerPageActionsResult['actions']
type ProcessVariablesDialogState = DesignerPageActionsResult['processVariablesDialog']
type ProcessInitializationState = ReturnType<typeof useProcessInitialization>
type ParseWarnings = ReturnType<typeof selectWarnings>

function useCurrentXml(
  process: UnifiedProcessDefinition | null,
  documentId: string | null,
  eager: boolean
) {
  const { xml, error, exportXml } = useProcessXmlProjection(process, documentId, eager)
  useEffect(() => {
    if (error) log.error('XML generation failed', error)
  }, [error])
  return { xml, error: error?.message ?? null, exportXml }
}

function DesignerLoadingState({
  flowInit,
  onBack,
}: {
  flowInit: ProcessInitializationState
  onBack: () => void
}) {
  const { t } = useTranslation()

  if (flowInit.status === 'error') {
    return (
      <div className="unified-designer-loading">
        <Result
          status="error"
          title={t('designer.flowInit.errorTitle')}
          subTitle={flowInit.errorMessage ?? t('designer.flowInit.errorGeneric')}
          extra={[
            <Button key="retry" type="primary" onClick={flowInit.retry}>
              {t('designer.flowInit.retry')}
            </Button>,
            <Button key="back" onClick={onBack}>
              {t(
                flowInit.exitRoute === ROUTES.LEARN_EXAMPLES
                  ? 'designer.flowInit.backToExamples'
                  : flowInit.exitRoute === ROUTES.OPERATE_PROCESSES
                    ? 'designer.header.backToOperate'
                    : 'designer.flowInit.backToWorkspace'
              )}
            </Button>,
          ]}
        />
      </div>
    )
  }

  return (
    <div className="unified-designer-loading">
      <Skeleton.Input active className="loading-header-skeleton" />
      <div className="loading-body-skeleton">
        <Skeleton.Input active className="loading-left-skeleton" />
        <Skeleton active className="loading-center-skeleton" paragraph={{ rows: 8 }} />
        <Skeleton.Input active className="loading-right-skeleton" />
      </div>
    </div>
  )
}

function DesignerHeaderBar({
  actions,
  canRedo,
  canUndo,
  currentProcess,
  isModified,
  isSaving,
  operateProcessCode,
  onShowLocalSnapshots,
  showGridlines,
}: {
  actions: DesignerActions
  canRedo: boolean
  canUndo: boolean
  currentProcess: UnifiedProcessDefinition
  isModified: boolean
  isSaving: boolean
  operateProcessCode: string | null
  onShowLocalSnapshots: () => void
  showGridlines: boolean
}) {
  const documentRequestId = useAppSelector((state) => state.editor.present.documentRequestId)
  const [pendingName, setPendingName] = useState(false)
  usePendingFieldDraft(documentRequestId, pendingName)
  return (
    <DesignerHeader
      currentProcess={currentProcess}
      isModified={isModified}
      isSaving={isSaving}
      canUndo={canUndo}
      canRedo={canRedo}
      onBack={actions.onBack}
      onSave={actions.onSave}
      onUndo={actions.onUndo}
      onRedo={actions.onRedo}
      onCopy={actions.onCopy}
      onPaste={actions.onPaste}
      onUpdateName={actions.onUpdateName}
      onNameDraftChange={setPendingName}
      onExportXml={actions.onExportXml}
      onImportXml={actions.onImportXml}
      onExportImage={actions.onExportImage}
      onDuplicate={actions.onDuplicate}
      onDelete={actions.onDelete}
      onValidate={actions.onValidate}
      onDebug={actions.onDebug}
      onToggleGrid={actions.onToggleGrid}
      showGridlines={showGridlines}
      onSearch={actions.onSearch}
      onShowShortcuts={actions.onShowShortcuts}
      onShowVariables={actions.onShowVariables}
      onShowHelp={actions.onShowHelp}
      onShowXmlEditor={actions.onShowXmlEditor}
      onShowLocalSnapshots={onShowLocalSnapshots}
      operateProcessCode={operateProcessCode}
    />
  )
}

function DesignerWarnings({
  onDismiss,
  warnings,
}: {
  onDismiss: () => void
  warnings: ParseWarnings
}) {
  const { t } = useTranslation()

  if (warnings.length === 0) return null

  return (
    <Alert
      type="warning"
      showIcon
      closable
      className="unified-designer-warnings"
      title={t('designer.warnings.title')}
      description={
        <ul className="unified-designer-warnings-list">
          {warnings.map((warning, index) => (
            <li key={`${warning.code}-${warning.location ?? index}`}>
              {translateParseWarning(warning, t)}
            </li>
          ))}
        </ul>
      }
      onClose={onDismiss}
      closeText={t('designer.warnings.dismiss')}
    />
  )
}

function XmlGenerationErrorAlert({ error }: { error: string | null }) {
  const { t } = useTranslation()

  if (!error) return null

  return (
    <Alert
      type="error"
      showIcon
      className="unified-designer-warnings"
      title={t('designer.save.incomplete')}
      description={error}
    />
  )
}

function DesignerViewTabs({
  onChange,
  viewMode,
}: {
  onChange: (viewMode: DesignerViewMode) => void
  viewMode: DesignerViewMode
}) {
  const { t } = useTranslation()

  return (
    <Tabs
      activeKey={viewMode}
      onChange={(key) => {
        if (!isDesignerViewMode(key)) return
        if (key !== 'visual') preloadMonacoEditor()
        onChange(key)
      }}
      data-testid="designer-view-tabs"
      aria-label={t('designer.view.tabsLabel')}
      tabBarGutter={0}
      items={[
        {
          key: 'visual',
          icon: <ApartmentOutlined aria-hidden="true" />,
          label: <span data-testid="designer-tab-visual">{t('designer.view.visual')}</span>,
        },
        {
          key: 'xml',
          icon: <CodeOutlined aria-hidden="true" />,
          label: (
            <span data-testid="designer-tab-xml" onPointerDown={preloadMonacoEditor}>
              {t('designer.view.code')}
            </span>
          ),
        },
        {
          key: 'split',
          icon: <SplitCellsOutlined aria-hidden="true" />,
          label: (
            <span data-testid="designer-tab-split" onPointerDown={preloadMonacoEditor}>
              {t('designer.view.preview')}
            </span>
          ),
        },
      ]}
      styles={{ header: { margin: 0 } }}
      size="small"
    />
  )
}

function StudioDocumentChrome({
  action,
  dirty,
  viewMode,
  onChange,
}: {
  action?: ReactNode
  dirty: boolean
  viewMode: DesignerViewMode
  onChange: (mode: DesignerViewMode) => void
}) {
  return (
    <div className="studio-document-chrome">
      <DocumentSessionBar dirty={dirty} />
      <DesignerViewTabs viewMode={viewMode} onChange={onChange} />
      {action}
    </div>
  )
}

function DesignerCanvas({
  modelType,
  onGraphReady,
  processVariablesDialog,
}: {
  modelType: UnifiedProcessDefinition['type']
  onGraphReady: (graph: Graph | null) => void
  processVariablesDialog: ProcessVariablesDialogState
}) {
  const documentId = useAppSelector((state) => state.editor.present.documentRequestId)
  if (modelType === 'BPMN') {
    return (
      <BpmnDesigner
        key={documentId}
        onGraphReady={onGraphReady}
        processVariablesDialog={processVariablesDialog}
      />
    )
  }

  return (
    <TbbpmDesigner
      key={documentId}
      onGraphReady={onGraphReady}
      processVariablesDialog={processVariablesDialog}
    />
  )
}

function DesignerBody({
  graph,
  process,
  children,
  xmlDraft,
  viewMode,
}: {
  graph: Graph | null
  process: UnifiedProcessDefinition
  children: React.ReactNode
  xmlDraft: ReturnType<typeof useXmlDraft>
  viewMode: DesignerViewMode
}) {
  const showXml = viewMode === 'xml' || viewMode === 'split'
  const dispatch = useAppDispatch()
  const selectedId = useAppSelector(selectSelectedNodeId)
  const [pendingJump, setPendingJump] = useState<string | null>(null)
  const locate = useCallback(
    (id: string) => {
      dispatch(switchView('split'))
      dispatch(selectNode(id))
      setPendingJump(id)
    },
    [dispatch]
  )
  useLayoutEffect(() => {
    if (!pendingJump || !graph || viewMode !== 'split') return
    // On a jump from Code, let the scroller measure its newly visible pane.
    const frame = requestAnimationFrame(() => {
      const cell = graph.getCellById(pendingJump)
      if (cell?.isNode() && selectedId === pendingJump) {
        graph.resetSelection(cell)
        revealGraphCell(graph, cell)
      }
      setPendingJump(null)
    })
    return () => cancelAnimationFrame(frame)
  }, [graph, pendingJump, viewMode, selectedId])
  const [hasOpenedXml, setHasOpenedXml] = useState(showXml)
  useEffect(() => {
    if (showXml) setHasOpenedXml(true)
  }, [showXml])

  return (
    <div
      className={`unified-designer-body${viewMode === 'split' ? ' unified-designer-body--split' : ''}`}
    >
      <div
        className={`unified-designer-canvas-pane${viewMode === 'xml' ? ' unified-designer-canvas-pane--hidden' : ''}`}
        aria-hidden={viewMode === 'xml'}
      >
        {children}
      </div>

      {(showXml || hasOpenedXml) && (
        <div
          className="unified-designer-xml-pane"
          style={{ display: showXml ? undefined : 'none' }}
          aria-hidden={!showXml}
        >
          <XmlCodeEditorPanel
            editor={xmlDraft}
            navigation={showXml ? { nodes: process.nodes, selectedId, locate } : undefined}
          />
        </div>
      )}
    </div>
  )
}

function useDocumentCommands({
  actions,
  canPersistDocument,
  dispatch,
  viewMode,
  xmlDraft,
}: {
  actions: DesignerActions
  canPersistDocument: boolean
  dispatch: ReturnType<typeof useAppDispatch>
  viewMode: DesignerViewMode
  xmlDraft: ReturnType<typeof useXmlDraft>
}) {
  const revealXmlDraft = useCallback(() => dispatch(switchView('xml')), [dispatch])
  const applyXmlDraft = useCallback(() => {
    const applied = xmlDraft.handleApply()
    if (!applied) revealXmlDraft()
    return applied
  }, [revealXmlDraft, xmlDraft.handleApply])
  const saveDocument = useCallback(
    async () => canPersistDocument && xmlDraft.save(actions.onSave, revealXmlDraft),
    [canPersistDocument, revealXmlDraft, xmlDraft.save, actions.onSave]
  )
  const duplicateDocument = useCallback(async () => {
    if (applyXmlDraft()) await actions.onDuplicate()
  }, [actions.onDuplicate, applyXmlDraft])

  const inspectDocument = useCallback(
    (inspect: () => void) => {
      if (!applyXmlDraft()) return
      if (viewMode === 'xml') dispatch(switchView('split'))
      inspect()
    },
    [applyXmlDraft, dispatch, viewMode]
  )
  const saveDocumentRef = useRef(saveDocument)
  useLayoutEffect(() => {
    saveDocumentRef.current = saveDocument
  }, [saveDocument])
  const saveFromKeyboard = useCallback(() => {
    const focused = document.activeElement
    const commitsOnBlur =
      focused instanceof HTMLElement &&
      focused.matches('input, textarea, select, [contenteditable]') &&
      !focused.closest('.monaco-editor')
    // Property fields may commit on blur. Flush that update before selecting the
    // latest save command, including its XML/canvas conflict check.
    if (commitsOnBlur) flushSync(() => focused.blur())
    void saveDocumentRef.current()
    if (commitsOnBlur && focused.isConnected) focused.focus({ preventScroll: true })
  }, [])

  return { applyXmlDraft, saveDocument, duplicateDocument, inspectDocument, saveFromKeyboard }
}

function useDesignerDocumentXml(
  currentProcess: UnifiedProcessDefinition | null,
  documentId: string | null,
  viewMode: DesignerViewMode,
  persistenceBlocked: boolean
) {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const {
    xml: currentXml,
    error: xmlGenerationError,
    exportXml,
  } = useCurrentXml(currentProcess, documentId, viewMode !== 'visual' || persistenceBlocked)
  const readSourceXml = useCallback(
    () => dispatch((_dispatch, getState) => selectCurrentProcessXml(getState()).xml),
    [dispatch]
  )
  const handleApplyXmlFromEditor = useCallback(
    (xml: string) => {
      if (!currentProcess) throw new Error('No flow to edit')
      dispatch(
        replaceImportedProcess({
          xml,
          type: currentProcess.type,
          documentRequestId: documentId,
        })
      )
      message.success(t('designer.xmlEditor.applySuccess'))
    },
    [currentProcess, dispatch, documentId, message, t]
  )
  const xmlDraft = useXmlDraft({
    sourceXml: currentXml,
    readSourceXml,
    documentId,
    onApply: handleApplyXmlFromEditor,
  })
  return { xmlDraft, xmlGenerationError, exportXml }
}

function useDocumentShortcuts(actions: DesignerActions, onSave: () => void) {
  useKeyboardShortcuts(
    createDesignerShortcuts({
      onSave,
      onUndo: actions.onUndo,
      onRedo: actions.onRedo,
      onCopy: actions.onCopy,
      onPaste: actions.onPaste,
    })
  )
}

function useOwnedGraph(documentId: string | null) {
  const [graphSession, setGraphSession] = useState<{
    documentId: string | null
    graph: Graph | null
  } | null>(null)
  const graph = graphSession?.documentId === documentId ? (graphSession?.graph ?? null) : null
  const handleGraphReady = useCallback(
    (nextGraph: Graph | null) => setGraphSession({ documentId, graph: nextGraph }),
    [documentId]
  )
  return { graph, handleGraphReady }
}

function useDocumentPersistence({
  documentId,
  isModified,
  isSaving,
  canPersistDocument,
  xmlGenerationError,
  xmlDraftDirty,
  saveDocument,
}: {
  documentId: string | null
  isModified: boolean
  isSaving: boolean
  canPersistDocument: boolean
  xmlGenerationError: string | null
  xmlDraftDirty: boolean
  saveDocument: () => Promise<boolean>
}) {
  const dispatch = useAppDispatch()
  const hasPendingFieldDrafts = useAppSelector(selectHasPendingFieldDrafts)
  const hasUnsavedChanges = isModified || xmlDraftDirty || hasPendingFieldDrafts
  const { dialog: unsavedChangesDialog, navigationPending } = useUnsavedChangesGuard(
    hasUnsavedChanges,
    saveDocument
  )
  const { autoSavePending } = useAutoSave({
    documentId,
    isModified,
    isSaving,
    canSave:
      canPersistDocument &&
      !navigationPending &&
      !xmlGenerationError &&
      !xmlDraftDirty &&
      !hasPendingFieldDrafts,
    dispatch,
  })
  return { hasUnsavedChanges, unsavedChangesDialog, autoSavePending }
}

function useDesignerEntry(entryPayload: DesignerEntryDescriptor, graph: Graph | null) {
  const dispatch = useAppDispatch()
  const store = useStore<RootState>()
  const location = useLocation()
  const pendingExample = useRef<{ documentId: string; nodeId: string } | null>(null)
  const flowInit = useProcessInitialization({
    entryPayload,
    onExampleCreated(exampleId, documentId) {
      // The example URL is replaced with a workspace URL. Only the new copy may
      // consume this selection, even if a different draft has the same node IDs.
      const nodeId = requestedExampleNode(exampleId, location)
      if (nodeId) pendingExample.current = { documentId, nodeId }
    },
  })

  useLayoutEffect(() => {
    const target = pendingExample.current
    if (!target || !graph || flowInit.status !== 'ready') return
    pendingExample.current = null
    const {
      editor: { present },
      ui,
    } = store.getState()
    if (
      target.documentId !== present.documentRequestId ||
      entryPayload.source !== 'workspaceProcess' ||
      !present.currentProcess ||
      entryPayload.processId !== present.currentProcess.id ||
      present.operateBinding ||
      ui.selectedNodeId ||
      ui.selectedEdgeId ||
      ui.viewMode !== 'visual'
    )
      return
    if (!present.currentProcess.nodes.some((node) => node.id === target.nodeId)) return
    const node = graph.getCellById(target.nodeId)
    if (!node?.isNode()) return
    dispatch(selectNode(node.id))
    dispatch(
      openRightPanelTab({
        tab: 'properties',
        collapseLeft: window.matchMedia('(max-width: 1200px)').matches,
      })
    )
    revealGraphCell(graph, node)
  }, [dispatch, entryPayload.processId, entryPayload.source, flowInit.status, graph, store])
  return flowInit
}

function UnifiedDesignerContent({ entryPayload }: { entryPayload: DesignerEntryDescriptor }) {
  const navigate = useNavigate()
  const dispatch = useAppDispatch()
  const currentProcess = useAppSelector(selectCurrentProcess)
  usePageTitle('pageTitle.build', currentProcess?.name)
  const selectedNodeId = useAppSelector(selectSelectedNodeId)
  const isModified = useAppSelector(selectIsModified)
  const isSaving = useAppSelector(selectIsSaving)
  const persistenceBlocked = useAppSelector(
    (state) => Boolean(state.editor.present.conflict) || state.editor.present.isLoading
  )
  const canUndo = useAppSelector(selectCanUndo)
  const canRedo = useAppSelector(selectCanRedo)
  const viewMode = useAppSelector(selectViewMode)
  const showGridlines = useAppSelector(selectShowGridlines)
  const operateBinding = useAppSelector(selectOperateBinding)
  const warnings = useAppSelector(selectWarnings)
  const documentId = useAppSelector((state) => state.editor.present.documentRequestId)

  const { graph, handleGraphReady } = useOwnedGraph(documentId)
  const flowInit = useDesignerEntry(entryPayload, graph)
  const { copyNodes, pasteNodes } = useClipboard(graph)
  const [localSnapshotsOpen, setLocalSnapshotsOpen] = useState(false)

  const { xmlDraft, xmlGenerationError, exportXml } = useDesignerDocumentXml(
    currentProcess,
    documentId,
    viewMode,
    persistenceBlocked
  )
  const { actions, processVariablesDialog } = useDesignerPageActions({
    currentProcess,
    graph,
    dispatch,
    navigate,
    copyNodes,
    pasteNodes,
    selectedNodeId,
    entryPayload,
    operateBinding,
    beginXmlReplacement: xmlDraft.beginReplacement,
    xmlForExport: xmlDraft.isDirty ? xmlDraft.draft : exportXml,
  })
  const canPersistDocument =
    flowInit.status === 'ready' && Boolean(currentProcess) && !persistenceBlocked
  const { applyXmlDraft, saveDocument, duplicateDocument, inspectDocument, saveFromKeyboard } =
    useDocumentCommands({ actions, canPersistDocument, dispatch, viewMode, xmlDraft })
  useDocumentShortcuts(actions, saveFromKeyboard)
  const { hasUnsavedChanges, unsavedChangesDialog, autoSavePending } = useDocumentPersistence({
    documentId,
    isModified,
    isSaving,
    canPersistDocument,
    xmlGenerationError,
    xmlDraftDirty: xmlDraft.isDirty,
    saveDocument,
  })

  const handleBackToWorkspace = useCallback(() => {
    void navigate(flowInit.exitRoute ?? ROUTES.BUILD)
  }, [flowInit.exitRoute, navigate])

  if (flowInit.status !== 'ready' || !currentProcess) {
    return (
      <>
        <DesignerLoadingState flowInit={flowInit} onBack={handleBackToWorkspace} />
        {unsavedChangesDialog}
      </>
    )
  }

  return (
    <div className="unified-designer-container" data-type={currentProcess.type.toLowerCase()}>
      <DesignerHeaderBar
        key={documentId}
        actions={{
          ...actions,
          onSave: saveDocument,
          onDuplicate: duplicateDocument,
          onValidate: () => inspectDocument(actions.onValidate),
          onDebug: () => inspectDocument(actions.onDebug),
        }}
        canRedo={canRedo}
        canUndo={canUndo}
        currentProcess={currentProcess}
        isModified={hasUnsavedChanges}
        isSaving={isSaving}
        operateProcessCode={operateBinding?.processCode ?? null}
        onShowLocalSnapshots={() => setLocalSnapshotsOpen(true)}
        showGridlines={showGridlines}
      />
      <ProcessConflictAlert
        xml={xmlDraft.isDirty || !xmlGenerationError ? xmlDraft.draft : null}
        applyXml={applyXmlDraft}
      />
      <DesignerWarnings warnings={warnings} onDismiss={() => dispatch(clearWarnings())} />
      <XmlGenerationErrorAlert error={xmlGenerationError} />
      <PublicationDiagnosticNotice
        processCode={entryPayload.processCode}
        graph={graph}
        dirty={hasUnsavedChanges}
      />
      <StudioDocumentChrome
        action={
          standalone && (
            <DesignerJavaAction
              key={documentId}
              flow={currentProcess}
              graph={graph}
              dirtyXml={xmlDraft.isDirty}
              blocked={persistenceBlocked}
              onValidate={() => inspectDocument(actions.onValidate)}
            />
          )
        }
        dirty={hasUnsavedChanges}
        viewMode={viewMode}
        onChange={(nextViewMode) => dispatch(switchView(nextViewMode))}
      />
      <DesignerBody
        key={`body:${documentId}`}
        graph={graph}
        process={currentProcess}
        xmlDraft={xmlDraft}
        viewMode={viewMode}
      >
        <DesignerCanvas
          modelType={currentProcess.type}
          onGraphReady={handleGraphReady}
          processVariablesDialog={processVariablesDialog}
        />
      </DesignerBody>
      <DesignerStatusBar
        graph={graph}
        isModified={hasUnsavedChanges}
        isSaving={isSaving}
        autoSavePending={autoSavePending}
      />
      <LocalSnapshotsModal
        open={localSnapshotsOpen}
        onClose={() => setLocalSnapshotsOpen(false)}
        beginXmlReplacement={xmlDraft.beginReplacement}
      />
      {unsavedChangesDialog}
    </div>
  )
}

function InvalidDesignerEntry() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  usePageTitle('pageTitle.build')

  return (
    <div className="unified-designer-loading">
      <Result
        status="warning"
        title={t('designer.flowInit.invalidEntry')}
        extra={
          <Button type="primary" onClick={() => navigate(ROUTES.BUILD)}>
            {t('designer.flowInit.backToWorkspace')}
          </Button>
        }
      />
    </div>
  )
}

export default function UnifiedDesigner() {
  const [searchParams] = useSearchParams()

  try {
    return <UnifiedDesignerContent entryPayload={parseDesignerEntryDescriptor(searchParams)} />
  } catch {
    return <InvalidDesignerEntry />
  }
}
