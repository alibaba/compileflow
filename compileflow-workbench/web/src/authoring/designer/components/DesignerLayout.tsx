import {
  AppstoreOutlined,
  CodeOutlined,
  LeftOutlined,
  NodeIndexOutlined,
  RightOutlined,
  SafetyCertificateOutlined,
} from '@ant-design/icons'
import type { Edge, Graph } from '@antv/x6'
import { App, Layout, Segmented, Tooltip } from 'antd'
import type { CSSProperties, RefObject } from 'react'
import {
  lazy,
  ReactNode,
  Suspense,
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import type { AppDispatch } from '@/app/store'
import type { ProcessSimulationEngine } from '@/authoring/designer/simulation/ProcessSimulationEngine'
import { createSimulationEngine } from '@/authoring/designer/simulation/ProcessSimulationEngine'
import { useTheme } from '@/shared/contexts/ThemeContext'
import { useCompactContainer } from '@/shared/hooks/useCompactContainer'
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'
import type {
  ProcessConnection,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'

import type { DesignerContextValue } from '../context'
import { useDesignerContext } from '../context'
import { useConnectionInsertion } from '../hooks/useConnectionInsertion'
import { selectCurrentProcess } from '../store/editorSlice'
import type { UiState } from '../store/uiSlice'
import {
  hideContextMenu,
  openRightPanelTab,
  selectContextMenu,
  selectEdge,
  setExplorerView as changeExplorerView,
  selectLeftPanelCollapsed,
  selectNode,
  selectRightPanelCollapsed,
  selectRightPanelTab,
  selectSelectedEdgeId,
  selectSelectedNodeId,
  selectShowHelpDocs,
  selectShowSearch,
  selectShowShortcuts,
  setSidePanelsCollapsed,
  setRightPanelTab,
  toggleLeftPanel,
  togglePanel,
  toggleRightPanel,
} from '../store/uiSlice'

import { CanvasMap } from './CanvasMap'
import ContextMenu from './ContextMenu'
import emptyCanvasUrl from './emptyCanvas.svg?no-inline'
import { EmptyFlowAction } from './EmptyFlowAction'
import { FlowOverview } from './FlowOverview'
import { SuspenseFallback } from './LoadingFeedback'
import {
  DockResizeHandle,
  StudioOutline,
  StudioFocusButton,
  type StudioExplorerView,
  useDockWidth,
} from './StudioDock'
import { allocateDockBudget, type DockSide } from './studioLayoutPolicy'

import './ProcessDebuggerPanel.css'
import './StudioDock.css'
import './ValidationResultPanel.css'

const ValidationResultPanel = lazy(() => import('./ValidationResultPanel'))
const ProcessDebuggerPanel = lazy(() => import('./ProcessDebuggerPanel'))
const FlowPresentation = lazy(() => import('./FlowPresentation'))
const EdgePropertiesPanel = lazy(() => import('./EdgePropertiesPanel'))
const KeyboardShortcutsModal = lazy(() => import('./KeyboardShortcutsModal'))
const ProcessVariablesDialog = lazy(() => import('./ProcessVariablesDialog'))
const HelpDocumentation = lazy(() => import('./HelpDocumentation'))
const NodeSearch = lazy(() => import('./NodeSearch'))

const { Sider } = Layout

type RightPanelTab = UiState['rightPanelTab']
type RightTab = Exclude<RightPanelTab, 'edge' | 'none'>
type ContextMenuState = UiState['contextMenu']
type GraphRef = DesignerContextValue['graphRef']
type IdleHandle = number

export interface DesignerLayoutProps {
  layoutClassName: string
  palette: ReactNode
  canvas: ReactNode
  propertiesPanel: ReactNode
  onCopy: () => void
  onPaste: () => void
  onDelete: () => void
  processVariablesDialog: {
    open: boolean
    onClose: () => void
  }
}

interface LayoutState {
  contextMenu: ContextMenuState
  currentProcess: UnifiedProcessDefinition | null
  leftPanelCollapsed: boolean
  rightPanelCollapsed: boolean
  rightPanelTab: RightPanelTab
  selectedEdge: ProcessConnection | null
  selectedNodeId: string | null
  showHelpDocs: boolean
  showSearch: boolean
  showShortcuts: boolean
}

interface LeftSiderProps {
  collapsed: boolean
  layoutClassName: string
  onToggle: (keyboard: boolean) => void
  palette: ReactNode
  width: number
  maxWidth: number
  onResize: (width: number) => void
  compact: boolean
}

interface ContentAreaProps {
  canvas: ReactNode
  emptyCanvas: boolean
  contextMenuActions: ContextMenuActions
  contextMenuState: ContextMenuState
  layoutClassName: string
  leftPanelCollapsed: boolean
  onToggleLeftPanel: (keyboard: boolean) => void
  onToggleRightPanel: (keyboard: boolean) => void
  rightPanelCollapsed: boolean
  onFocus: () => void
}

interface RightSiderProps {
  emptyPanel: boolean
  flowDefinition: UnifiedProcessDefinition
  graphHighlights: GraphHighlightHandlers
  layoutClassName: string
  onToggleRightPanel: (keyboard: boolean) => void
  propertiesPanel: ReactNode
  rightPanelCollapsed: boolean
  rightPanelTab: RightPanelTab
  selectedEdge: ProcessConnection | null
  selectedNodeId: string | null
  segmentedValue: RightTab
  simulationEngine: ProcessSimulationEngine
  width: number
  maxWidth: number
  onResize: (width: number) => void
  compact: boolean
}

interface DesignerModalsProps {
  collapseLeft: boolean
  showHelpDocs: boolean
  showSearch: boolean
  showShortcuts: boolean
  processVariablesDialog: DesignerLayoutProps['processVariablesDialog']
}

interface ContextMenuActions {
  onBreakpoint: () => void
  onClose: () => void
  onCopy: () => void
  onDelete: () => void
  onEdit: () => void
  onPaste: () => void
  onSelectAll: () => void
}

interface GraphHighlightHandlers {
  onDebugHighlightConnection: (connectionId: string | null) => void
  onDebugHighlightNode: (nodeId: string | null) => void
  onHighlightValidationConnections: (connectionIds: string[], reveal?: boolean) => void
  onHighlightValidationNodes: (nodeIds: string[]) => void
}

const requestIdle =
  typeof requestIdleCallback !== 'undefined'
    ? requestIdleCallback
    : (callback: IdleRequestCallback) => window.setTimeout(callback, 0)

const cancelIdle =
  typeof cancelIdleCallback !== 'undefined'
    ? cancelIdleCallback
    : (id: IdleHandle) => window.clearTimeout(id)

const VALIDATION_NODE_COLOR = 'var(--color-error, #ff4d4f)'
const DEBUG_NODE_COLOR = 'var(--color-primary, #6b57ff)'

const nodeHighlightOptions = (color: string) => ({
  highlighter: {
    name: 'stroke',
    args: { padding: 4, attrs: { stroke: color, 'stroke-width': 2 } },
  },
})

const resetNodeStyle = (graph: Graph, nodeId: string, color: string) => {
  const cell = graph.getCellById(nodeId)
  if (cell?.isNode()) {
    graph.findViewByCell(cell)?.unhighlight(null, nodeHighlightOptions(color))
  }
}

type EdgeHighlightStyles = Map<
  Edge,
  Pick<ReturnType<Edge['getAttrs']>[string], 'stroke' | 'strokeWidth'>
>

const resetEdgeStyle = (graph: Graph, edgeId: string, originalStyles: EdgeHighlightStyles) => {
  const edge = graph.getCellById(edgeId)
  if (!edge?.isEdge()) return
  const original = originalStyles.get(edge)
  if (!original) return
  for (const property of ['stroke', 'strokeWidth'] as const) {
    const value = original[property]
    if (value === undefined) edge.removeAttrByPath(['line', property])
    else edge.setAttrByPath(['line', property], value)
  }
  originalStyles.delete(edge)
}

const highlightNodeStyle = (graph: Graph, nodeId: string, color: string) => {
  const cell = graph.getCellById(nodeId)
  if (cell?.isNode()) {
    // React shapes render HTML in a foreignObject, so they have no SVG body to style.
    graph.findViewByCell(cell)?.highlight(null, nodeHighlightOptions(color))
    return cell
  }
  return null
}

const highlightEdgeStyle = (
  graph: Graph,
  edgeId: string,
  color: string,
  originalStyles: EdgeHighlightStyles
) => {
  const edge = graph.getCellById(edgeId)
  if (edge?.isEdge()) {
    // Capture once per actual cell; repeated highlights must not replace its original style.
    if (!originalStyles.has(edge)) {
      const line = edge.getAttrs().line ?? {}
      originalStyles.set(edge, { stroke: line.stroke, strokeWidth: line.strokeWidth })
    }
    edge.setAttrs({ line: { stroke: color, strokeWidth: 2 } })
  }
}

function requireCurrentProcess(
  currentProcess: UnifiedProcessDefinition | null
): UnifiedProcessDefinition {
  if (!currentProcess) throw new Error('Designer layout requires an initialized process')
  return currentProcess
}

const resolveSegmentedValue = (rightPanelTab: RightPanelTab): RightTab => {
  if (rightPanelTab === 'validation') return 'validation'
  if (rightPanelTab === 'debug') return 'debug'
  return 'properties'
}

function useLayoutState(): LayoutState {
  const currentProcess = useAppSelector(selectCurrentProcess)
  const selectedEdgeId = useAppSelector(selectSelectedEdgeId)
  return {
    contextMenu: useAppSelector(selectContextMenu),
    currentProcess,
    leftPanelCollapsed: useAppSelector(selectLeftPanelCollapsed),
    rightPanelCollapsed: useAppSelector(selectRightPanelCollapsed),
    rightPanelTab: useAppSelector(selectRightPanelTab),
    selectedEdge:
      currentProcess?.connections.find((connection) => connection.id === selectedEdgeId) ?? null,
    selectedNodeId: useAppSelector(selectSelectedNodeId),
    showHelpDocs: useAppSelector(selectShowHelpDocs),
    showSearch: useAppSelector(selectShowSearch),
    showShortcuts: useAppSelector(selectShowShortcuts),
  }
}

function useSimulationEngine(flowDefinition: UnifiedProcessDefinition) {
  return useMemo(() => createSimulationEngine(flowDefinition), [flowDefinition])
}

function useRightPanelTabs(dispatch: AppDispatch) {
  const { t } = useTranslation()
  const tabs = useMemo(
    (): { label: ReactNode; value: RightTab; icon: ReactNode }[] => [
      {
        label: t('designer.layout.tabProperties'),
        value: 'properties',
        icon: <AppstoreOutlined />,
      },
      {
        label: t('designer.layout.tabValidation'),
        value: 'validation',
        icon: <SafetyCertificateOutlined />,
      },
      { label: t('designer.layout.tabDebug'), value: 'debug', icon: <CodeOutlined /> },
    ],
    [t]
  )

  const handleTabChange = useCallback(
    (value: RightTab) => dispatch(setRightPanelTab(value)),
    [dispatch]
  )

  return { handleTabChange, tabs }
}

function useGraphHighlights(
  graphRef: GraphRef,
  flowDefinition: UnifiedProcessDefinition,
  tab: RightPanelTab
): GraphHighlightHandlers {
  const originalEdgeStylesRef = useRef<EdgeHighlightStyles>(new Map())
  const prevHighlightedNodesRef = useRef<Set<string>>(new Set())
  const prevHighlightedEdgesRef = useRef<Set<string>>(new Set())
  const prevDebugHighlightedNodeRef = useRef<string | null>(null)
  const prevDebugHighlightedEdgeRef = useRef<string | null>(null)
  const highlightNodesIdleHandle = useRef<IdleHandle>(0)
  const highlightEdgesIdleHandle = useRef<IdleHandle>(0)

  const onHighlightValidationNodes = useCallback(
    (nodeIds: string[]) => {
      const graph = graphRef.current
      if (!graph) return
      if (highlightNodesIdleHandle.current) cancelIdle(highlightNodesIdleHandle.current)

      const highlightSet = new Set(nodeIds)
      highlightNodesIdleHandle.current = requestIdle(() => {
        const currentGraph = graphRef.current
        if (currentGraph !== graph) return
        currentGraph.startBatch('highlight-nodes')
        prevHighlightedNodesRef.current.forEach((id) =>
          resetNodeStyle(currentGraph, id, VALIDATION_NODE_COLOR)
        )
        nodeIds.forEach((nodeId) => highlightNodeStyle(currentGraph, nodeId, VALIDATION_NODE_COLOR))
        currentGraph.stopBatch('highlight-nodes')
        prevHighlightedNodesRef.current = highlightSet

        const firstCell = nodeIds.length ? currentGraph.getCellById(nodeIds[0]) : null
        if (firstCell) currentGraph.centerCell(firstCell)
      })
    },
    [graphRef]
  )

  const onHighlightValidationConnections = useCallback(
    (connectionIds: string[], reveal = false) => {
      const graph = graphRef.current
      if (!graph) return
      if (highlightEdgesIdleHandle.current) cancelIdle(highlightEdgesIdleHandle.current)

      const highlightSet = new Set(connectionIds)
      highlightEdgesIdleHandle.current = requestIdle(() => {
        const currentGraph = graphRef.current
        if (currentGraph !== graph) return
        currentGraph.startBatch('highlight-edges')
        prevHighlightedEdgesRef.current.forEach((id) =>
          resetEdgeStyle(currentGraph, id, originalEdgeStylesRef.current)
        )
        connectionIds.forEach((connectionId) =>
          highlightEdgeStyle(
            currentGraph,
            connectionId,
            'var(--color-error, #ff4d4f)',
            originalEdgeStylesRef.current
          )
        )
        currentGraph.stopBatch('highlight-edges')
        prevHighlightedEdgesRef.current = highlightSet
        if (reveal) {
          const firstEdge = connectionIds
            .map((id) => currentGraph.getCellById(id))
            .find((cell) => cell?.isEdge())
          if (firstEdge) currentGraph.centerCell(firstEdge)
        }
      })
    },
    [graphRef]
  )

  const onDebugHighlightNode = useCallback(
    (nodeId: string | null) => {
      const graph = graphRef.current
      if (!graph) return
      const previousNodeId = prevDebugHighlightedNodeRef.current
      if (previousNodeId && previousNodeId !== nodeId)
        resetNodeStyle(graph, previousNodeId, DEBUG_NODE_COLOR)
      if (nodeId) {
        const cell = highlightNodeStyle(graph, nodeId, DEBUG_NODE_COLOR)
        if (cell) graph.centerCell(cell)
      }
      prevDebugHighlightedNodeRef.current = nodeId
    },
    [graphRef]
  )

  const onDebugHighlightConnection = useCallback(
    (connectionId: string | null) => {
      const graph = graphRef.current
      if (!graph) return
      const previousConnectionId = prevDebugHighlightedEdgeRef.current
      if (previousConnectionId && previousConnectionId !== connectionId)
        resetEdgeStyle(graph, previousConnectionId, originalEdgeStylesRef.current)
      if (connectionId)
        highlightEdgeStyle(
          graph,
          connectionId,
          'var(--color-primary, #6b57ff)',
          originalEdgeStylesRef.current
        )
      prevDebugHighlightedEdgeRef.current = connectionId
    },
    [graphRef]
  )

  useLayoutEffect(
    () => () => {
      cancelIdle(highlightNodesIdleHandle.current)
      cancelIdle(highlightEdgesIdleHandle.current)
      const graph = graphRef.current
      if (graph) {
        prevHighlightedNodesRef.current.forEach((id) =>
          resetNodeStyle(graph, id, VALIDATION_NODE_COLOR)
        )
        prevHighlightedEdgesRef.current.forEach((id) =>
          resetEdgeStyle(graph, id, originalEdgeStylesRef.current)
        )
        if (prevDebugHighlightedNodeRef.current)
          resetNodeStyle(graph, prevDebugHighlightedNodeRef.current, DEBUG_NODE_COLOR)
        if (prevDebugHighlightedEdgeRef.current)
          resetEdgeStyle(graph, prevDebugHighlightedEdgeRef.current, originalEdgeStylesRef.current)
      }
      originalEdgeStylesRef.current.clear()
      prevHighlightedNodesRef.current.clear()
      prevHighlightedEdgesRef.current.clear()
      prevDebugHighlightedNodeRef.current = null
      prevDebugHighlightedEdgeRef.current = null
    },
    [graphRef, flowDefinition, tab]
  )

  return {
    onDebugHighlightConnection,
    onDebugHighlightNode,
    onHighlightValidationConnections,
    onHighlightValidationNodes,
  }
}

function useContextMenuActions({
  collapseLeftWhenOpeningPanel,
  contextMenu,
  currentProcess,
  dispatch,
  graphRef,
  onCopy,
  onDelete,
  onPaste,
  simulationEngine,
}: {
  collapseLeftWhenOpeningPanel: boolean
  contextMenu: ContextMenuState
  currentProcess: UnifiedProcessDefinition
  dispatch: AppDispatch
  graphRef: GraphRef
  onCopy: () => void
  onDelete: () => void
  onPaste: () => void
  simulationEngine: ProcessSimulationEngine
}): ContextMenuActions {
  const { message } = App.useApp()
  const { t } = useTranslation()

  const onEdit = useCallback(() => {
    if (contextMenu.type === 'node' && contextMenu.targetId) {
      dispatch(selectNode(contextMenu.targetId))
      dispatch(openRightPanelTab({ tab: 'properties', collapseLeft: collapseLeftWhenOpeningPanel }))
      return
    }

    if (contextMenu.type === 'edge' && contextMenu.targetId) {
      const edge = currentProcess.connections.find(
        (connection) => connection.id === contextMenu.targetId
      )
      if (edge) {
        dispatch(selectNode(null))
        dispatch(selectEdge(edge.id))
        dispatch(openRightPanelTab({ tab: 'edge', collapseLeft: collapseLeftWhenOpeningPanel }))
      }
    }
  }, [
    collapseLeftWhenOpeningPanel,
    contextMenu.targetId,
    contextMenu.type,
    currentProcess,
    dispatch,
  ])

  const onBreakpoint = useCallback(() => {
    if (contextMenu.type !== 'node' || !contextMenu.targetId) return
    simulationEngine.addBreakpoint(contextMenu.targetId)
    message.success(t('designer.layout.breakpointSet', { nodeId: contextMenu.targetId }))
    dispatch(openRightPanelTab({ tab: 'debug', collapseLeft: collapseLeftWhenOpeningPanel }))
  }, [
    collapseLeftWhenOpeningPanel,
    contextMenu.targetId,
    contextMenu.type,
    dispatch,
    message,
    simulationEngine,
    t,
  ])

  const onSelectAll = useCallback(() => {
    const graph = graphRef.current
    if (graph) graph.select(graph.getNodes())
  }, [graphRef])

  const onDeleteTarget = useCallback(() => {
    if (contextMenu.targetId) onDelete()
  }, [contextMenu.targetId, onDelete])

  const onClose = useCallback(() => {
    dispatch(hideContextMenu())
  }, [dispatch])

  return {
    onBreakpoint,
    onClose,
    onCopy,
    onDelete: onDeleteTarget,
    onEdit,
    onPaste,
    onSelectAll,
  }
}

function CollapseTrigger({
  collapsed,
  direction,
  onClick,
  title,
}: {
  collapsed: boolean
  direction: 'left' | 'right'
  onClick: (keyboard: boolean) => void
  title: string
}) {
  return (
    <button
      type="button"
      className={`sider-collapse-trigger sider-collapse-trigger--${direction}`}
      onClick={(event) => onClick(event.detail === 0)}
      aria-label={title}
      title={title}
    >
      {direction === 'left' ? (
        collapsed ? (
          <RightOutlined />
        ) : (
          <LeftOutlined />
        )
      ) : collapsed ? (
        <LeftOutlined />
      ) : (
        <RightOutlined />
      )}
    </button>
  )
}

function DesignerLeftSider({
  collapsed,
  layoutClassName,
  onToggle,
  palette,
  width,
  maxWidth,
  onResize,
  compact,
}: LeftSiderProps) {
  const { t } = useTranslation()
  const { theme } = useTheme()
  const title = collapsed
    ? t('designer.layout.expandPalette')
    : t('designer.layout.collapsePalette')

  return (
    <Sider
      id="studio-dock-left"
      tabIndex={-1}
      width="var(--designer-palette-width)"
      collapsedWidth={0}
      collapsed={collapsed}
      collapsible
      trigger={null}
      theme={theme === 'dark' ? 'dark' : 'light'}
      className={`${layoutClassName}-left-sider${collapsed ? '' : ' sider-visible'}`}
      aria-hidden={collapsed}
      inert={collapsed ? true : undefined}
    >
      {palette}
      {!collapsed && !compact && (
        <DockResizeHandle side="left" width={width} maxWidth={maxWidth} onResize={onResize} />
      )}
      <CollapseTrigger collapsed={collapsed} direction="left" onClick={onToggle} title={title} />
    </Sider>
  )
}

function FloatingSiderTriggers({
  leftPanelCollapsed,
  onToggleLeftPanel,
  onToggleRightPanel,
  rightPanelCollapsed,
}: Pick<
  ContentAreaProps,
  'leftPanelCollapsed' | 'onToggleLeftPanel' | 'onToggleRightPanel' | 'rightPanelCollapsed'
>) {
  const { t } = useTranslation()

  return (
    <>
      {leftPanelCollapsed && (
        <button
          type="button"
          className="sider-float-trigger sider-float-trigger--left"
          onClick={(event) => onToggleLeftPanel(event.detail === 0)}
          aria-label={t('designer.layout.expandPalette')}
          title={t('designer.layout.expandPalette')}
        >
          <RightOutlined />
        </button>
      )}
      {rightPanelCollapsed && (
        <button
          type="button"
          className="sider-float-trigger sider-float-trigger--right"
          onClick={(event) => onToggleRightPanel(event.detail === 0)}
          aria-label={t('designer.layout.expandProperties')}
          title={t('designer.layout.expandProperties')}
        >
          <LeftOutlined />
        </button>
      )}
    </>
  )
}

function DesignerContextMenu({
  actions,
  contextMenu,
}: {
  actions: ContextMenuActions
  contextMenu: ContextMenuState
}) {
  const insertion = useConnectionInsertion(
    contextMenu.type === 'edge' ? contextMenu.targetId : undefined
  )
  return (
    contextMenu.visible &&
    contextMenu.position && (
      <ContextMenu
        visible={contextMenu.visible}
        position={contextMenu.position}
        menuType={contextMenu.type}
        onClose={actions.onClose}
        onEdit={actions.onEdit}
        onCopy={actions.onCopy}
        onPaste={actions.onPaste}
        onDelete={actions.onDelete}
        onBreakpoint={actions.onBreakpoint}
        onSelectAll={actions.onSelectAll}
        insertOptions={insertion.options}
        onInsert={insertion.insert}
      />
    )
  )
}

function ContentArea({
  canvas,
  emptyCanvas,
  contextMenuActions,
  contextMenuState,
  layoutClassName,
  leftPanelCollapsed,
  onToggleLeftPanel,
  onToggleRightPanel,
  rightPanelCollapsed,
  onFocus,
}: ContentAreaProps) {
  const { t } = useTranslation()
  return (
    <div className={`${layoutClassName}-content`}>
      <FloatingSiderTriggers
        leftPanelCollapsed={leftPanelCollapsed}
        rightPanelCollapsed={rightPanelCollapsed}
        onToggleLeftPanel={onToggleLeftPanel}
        onToggleRightPanel={onToggleRightPanel}
      />
      {canvas}
      <div className="studio-view-tools">
        {!emptyCanvas && (
          <Suspense fallback={null}>
            <FlowPresentation />
          </Suspense>
        )}
        {!emptyCanvas && <CanvasMap />}
        <StudioFocusButton active={leftPanelCollapsed && rightPanelCollapsed} onClick={onFocus} />
      </div>
      {emptyCanvas && (
        <div className="designer-empty-canvas">
          <img src={emptyCanvasUrl} alt="" width="280" height="133" />
          <strong>{t('designer.layout.emptyCanvasTitle')}</strong>
          <span>
            {t(
              leftPanelCollapsed
                ? 'designer.layout.emptyCanvasCollapsed'
                : 'designer.layout.emptyCanvasHint'
            )}
          </span>
          <EmptyFlowAction />
        </div>
      )}
      <DesignerContextMenu actions={contextMenuActions} contextMenu={contextMenuState} />
    </div>
  )
}

function RightPanelTabs({
  onChange,
  tabs,
  value,
  collapseTrigger,
}: {
  collapseTrigger: ReactNode
  onChange: (value: RightTab) => void
  tabs: { label: ReactNode; value: RightTab; icon: ReactNode }[]
  value: RightTab
}) {
  const { t } = useTranslation()
  return (
    <div className="right-panel-tabs">
      <Segmented<RightTab>
        size="small"
        value={value}
        onChange={onChange}
        aria-label={t('designer.layout.rightPanelTabs')}
        options={tabs.map((tab) => ({
          label: (
            <Tooltip title={tab.label} mouseEnterDelay={0.5}>
              <span className="right-panel-tab-label">
                {tab.icon}
                <span className="right-panel-tab-text">{tab.label}</span>
              </span>
            </Tooltip>
          ),
          value: tab.value,
        }))}
      />
      {collapseTrigger}
    </div>
  )
}

function RightPanelContent({
  compact,
  onToggleRightPanel,
  emptyPanel,
  flowDefinition,
  graphHighlights,
  layoutClassName,
  propertiesPanel,
  rightPanelTab,
  selectedEdge,
  selectedNodeId,
  simulationEngine,
}: Omit<
  RightSiderProps,
  'rightPanelCollapsed' | 'segmentedValue' | 'width' | 'maxWidth' | 'onResize'
>) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const contentRef = useRef<HTMLDivElement>(null)
  const documentRequestId = useAppSelector((state) => state.editor.present.documentRequestId)
  const inspectedElement =
    rightPanelTab === 'properties' || rightPanelTab === 'edge'
      ? selectedNodeId
        ? `node:${selectedNodeId}`
        : selectedEdge
          ? `edge:${selectedEdge.id}`
          : null
      : null

  useLayoutEffect(() => {
    if (contentRef.current) contentRef.current.scrollTop = 0
  }, [documentRequestId, rightPanelTab, inspectedElement])
  const showEdgeProperties =
    selectedEdge && !selectedNodeId && (rightPanelTab === 'edge' || rightPanelTab === 'properties')

  return (
    <Suspense fallback={<SuspenseFallback text={t('designer.loading.rightPanel')} />}>
      <div ref={contentRef} className="right-panel-content">
        {selectedNodeId && rightPanelTab === 'properties' && propertiesPanel}
        {showEdgeProperties && (
          <EdgePropertiesPanel edge={selectedEdge} onClose={() => dispatch(selectEdge(null))} />
        )}
        {rightPanelTab === 'validation' && (
          <ValidationResultPanel
            flowDefinition={flowDefinition}
            onHighlightNodes={graphHighlights.onHighlightValidationNodes}
            onHighlightConnections={graphHighlights.onHighlightValidationConnections}
            onLocateIssue={compact ? () => onToggleRightPanel(true) : undefined}
            onInspectConnection={(connectionId) => {
              if (!flowDefinition.connections.some((connection) => connection.id === connectionId))
                return
              dispatch(selectNode(null))
              dispatch(selectEdge(connectionId))
              dispatch(openRightPanelTab({ tab: 'edge', collapseLeft: compact }))
            }}
          />
        )}
        {rightPanelTab === 'debug' && (
          <ProcessDebuggerPanel
            flowDefinition={flowDefinition}
            simulationEngine={simulationEngine}
            onHighlightNode={graphHighlights.onDebugHighlightNode}
            onHighlightConnection={graphHighlights.onDebugHighlightConnection}
          />
        )}
        {emptyPanel && (
          <FlowOverview definition={flowDefinition} layoutClassName={layoutClassName} />
        )}
      </div>
    </Suspense>
  )
}

function DesignerRightSider({
  emptyPanel,
  flowDefinition,
  graphHighlights,
  layoutClassName,
  onToggleRightPanel,
  propertiesPanel,
  rightPanelCollapsed,
  rightPanelTab,
  selectedEdge,
  selectedNodeId,
  segmentedValue,
  simulationEngine,
  width,
  maxWidth,
  onResize,
  compact,
}: RightSiderProps) {
  const { t } = useTranslation()
  const { theme } = useTheme()
  const dispatch = useAppDispatch()
  const { handleTabChange, tabs } = useRightPanelTabs(dispatch)
  const collapseTitle = rightPanelCollapsed
    ? t('designer.layout.expandProperties')
    : t('designer.layout.collapseProperties')

  return (
    <Sider
      id="studio-dock-right"
      tabIndex={-1}
      width="var(--designer-inspector-width)"
      collapsedWidth={0}
      collapsed={rightPanelCollapsed}
      collapsible
      trigger={null}
      theme={theme === 'dark' ? 'dark' : 'light'}
      className={`${layoutClassName}-right-sider${rightPanelCollapsed ? '' : ' sider-visible'}`}
      aria-hidden={rightPanelCollapsed}
      inert={rightPanelCollapsed ? true : undefined}
    >
      {!rightPanelCollapsed && !compact && (
        <DockResizeHandle side="right" width={width} maxWidth={maxWidth} onResize={onResize} />
      )}
      <RightPanelTabs
        tabs={tabs}
        value={segmentedValue}
        onChange={handleTabChange}
        collapseTrigger={
          <CollapseTrigger
            collapsed={rightPanelCollapsed}
            direction="right"
            onClick={onToggleRightPanel}
            title={collapseTitle}
          />
        }
      />
      <RightPanelContent
        compact={compact}
        onToggleRightPanel={onToggleRightPanel}
        emptyPanel={emptyPanel}
        flowDefinition={flowDefinition}
        graphHighlights={graphHighlights}
        layoutClassName={layoutClassName}
        propertiesPanel={propertiesPanel}
        rightPanelTab={rightPanelTab}
        selectedEdge={selectedEdge}
        selectedNodeId={selectedNodeId}
        simulationEngine={simulationEngine}
      />
    </Sider>
  )
}

function DesignerModals({
  collapseLeft,
  showHelpDocs,
  showSearch,
  showShortcuts,
  processVariablesDialog,
}: DesignerModalsProps) {
  const dispatch = useAppDispatch()

  return (
    <Suspense fallback={null}>
      <DeferredMount active={showShortcuts}>
        <KeyboardShortcutsModal
          open={showShortcuts}
          onClose={() => dispatch(togglePanel('showShortcuts'))}
        />
      </DeferredMount>
      <DeferredMount active={processVariablesDialog.open}>
        <ProcessVariablesDialog
          open={processVariablesDialog.open}
          onClose={processVariablesDialog.onClose}
        />
      </DeferredMount>
      <DeferredMount active={showHelpDocs}>
        <HelpDocumentation
          open={showHelpDocs}
          onClose={() => dispatch(togglePanel('showHelpDocs'))}
        />
      </DeferredMount>
      <DeferredMount active={showSearch}>
        <NodeSearch collapseLeft={collapseLeft} />
      </DeferredMount>
    </Suspense>
  )
}

function DeferredMount({ active, children }: { active: boolean; children: ReactNode }) {
  const [mounted, setMounted] = useState(active)

  useEffect(() => {
    if (active) setMounted(true)
  }, [active])

  return mounted ? children : null
}

function useStudioExplorerState() {
  const dispatch = useAppDispatch()
  const explorerView = useAppSelector((state) => state.ui.explorerView)
  const setExplorerView = (value: StudioExplorerView) => dispatch(changeExplorerView(value))
  return { explorerView, setExplorerView }
}

function useStudioDockToggles(
  layoutState: Pick<LayoutState, 'leftPanelCollapsed' | 'rightPanelCollapsed'>,
  singlePanel: boolean,
  containerRef: RefObject<HTMLDivElement | null>
) {
  const dispatch = useAppDispatch()
  const pendingFocus = useRef<DockSide | null>(null)
  useLayoutEffect(() => {
    const side = pendingFocus.current
    if (!side) return
    pendingFocus.current = null
    const collapsed =
      side === 'left' ? layoutState.leftPanelCollapsed : layoutState.rightPanelCollapsed
    const target = collapsed ? `.sider-float-trigger--${side}` : `#studio-dock-${side}`
    containerRef.current?.querySelector<HTMLElement>(target)?.focus({ preventScroll: true })
  }, [containerRef, layoutState.leftPanelCollapsed, layoutState.rightPanelCollapsed])

  const handleToggleLeftPanel = useCallback(
    (keyboard: boolean) => {
      if (keyboard) pendingFocus.current = 'left'
      if (singlePanel && layoutState.leftPanelCollapsed) {
        dispatch(setSidePanelsCollapsed({ left: false, right: true }))
        return
      }
      dispatch(toggleLeftPanel())
    },
    [dispatch, singlePanel, layoutState.leftPanelCollapsed]
  )
  const handleToggleRightPanel = useCallback(
    (keyboard: boolean) => {
      if (keyboard) pendingFocus.current = 'right'
      if (singlePanel && layoutState.rightPanelCollapsed) {
        dispatch(setSidePanelsCollapsed({ left: true, right: false }))
        return
      }
      dispatch(toggleRightPanel())
    },
    [dispatch, singlePanel, layoutState.rightPanelCollapsed]
  )
  return { handleToggleLeftPanel, handleToggleRightPanel }
}

function useResponsiveDockPanels(
  layoutState: LayoutState,
  isMobile: boolean,
  singlePanel: boolean
) {
  const dispatch = useAppDispatch()
  const previousMode = useRef<'compact' | 'single' | 'wide' | null>(null)
  const beforeCompact = useRef<{ left: boolean; right: boolean } | null>(null)
  const previousSelectionRef = useRef<string | null>(null)
  const enteringCompact = useRef(false)
  useEffect(() => {
    const mode = isMobile ? 'compact' : singlePanel ? 'single' : 'wide'
    const previous = previousMode.current
    if (previous === mode) return
    previousMode.current = mode
    // Inspecting an XML draft opens the tool before ResizeObserver reports the split canvas.
    // Preserve the command's panel, but never reopen a tool the user has already collapsed.
    const inspecting =
      !layoutState.rightPanelCollapsed &&
      (layoutState.rightPanelTab === 'validation' || layoutState.rightPanelTab === 'debug')
    if (mode === 'compact') {
      enteringCompact.current = true
      if (previous !== null)
        beforeCompact.current = {
          left: layoutState.leftPanelCollapsed,
          right: layoutState.rightPanelCollapsed,
        }
      dispatch(setSidePanelsCollapsed({ left: true, right: !inspecting }))
    } else if (previous === 'compact') {
      const saved = beforeCompact.current ?? { left: false, right: mode === 'single' }
      beforeCompact.current = null
      dispatch(setSidePanelsCollapsed(inspecting ? { left: saved.left, right: false } : saved))
    }
  }, [
    dispatch,
    isMobile,
    singlePanel,
    layoutState.leftPanelCollapsed,
    layoutState.rightPanelCollapsed,
    layoutState.rightPanelTab,
  ])

  // On a laptop or split editor, never reserve width for two docked panels.
  // Explicit validation/debug/property commands take precedence over the explorer.
  useEffect(() => {
    if (
      !singlePanel ||
      isMobile ||
      layoutState.leftPanelCollapsed ||
      layoutState.rightPanelCollapsed
    )
      return
    const inspect = layoutState.rightPanelTab !== 'none'
    dispatch(setSidePanelsCollapsed({ left: inspect, right: !inspect }))
  }, [
    dispatch,
    isMobile,
    singlePanel,
    layoutState.leftPanelCollapsed,
    layoutState.rightPanelCollapsed,
    layoutState.rightPanelTab,
  ])

  useEffect(() => {
    const selection = layoutState.selectedNodeId
      ? `node:${layoutState.selectedNodeId}`
      : layoutState.selectedEdge
        ? `edge:${layoutState.selectedEdge.id}`
        : null
    const previousSelection = previousSelectionRef.current
    previousSelectionRef.current = selection
    // Do not undo the compact transition using the previous render's open docks.
    if (enteringCompact.current) {
      enteringCompact.current = false
      return
    }
    if (!isMobile) return

    if (
      selection !== null &&
      (selection !== previousSelection ||
        (!layoutState.leftPanelCollapsed && !layoutState.rightPanelCollapsed))
    ) {
      dispatch(setSidePanelsCollapsed({ left: true, right: layoutState.rightPanelCollapsed }))
    } else if (
      selection === null &&
      previousSelection !== null &&
      layoutState.rightPanelTab === 'none'
    ) {
      dispatch(setSidePanelsCollapsed({ left: layoutState.leftPanelCollapsed, right: true }))
    }
  }, [
    dispatch,
    isMobile,
    layoutState.leftPanelCollapsed,
    layoutState.rightPanelCollapsed,
    layoutState.rightPanelTab,
    layoutState.selectedEdge?.id,
    layoutState.selectedNodeId,
  ])
}

function useStudioDockState(
  layoutState: LayoutState,
  isMobile: boolean,
  singlePanel: boolean,
  containerWidth: number,
  containerRef: RefObject<HTMLDivElement | null>
) {
  const dispatch = useAppDispatch()
  const { explorerView, setExplorerView } = useStudioExplorerState()
  const [leftPreferred, setLeftPreferred] = useDockWidth('left', 228)
  const [rightPreferred, setRightPreferred] = useDockWidth('right', 312)
  const { leftWidth, rightWidth, leftMax, rightMax } = allocateDockBudget(
    containerWidth,
    isMobile,
    leftPreferred,
    rightPreferred,
    layoutState.leftPanelCollapsed,
    layoutState.rightPanelCollapsed
  )
  const setLeftWidth = (width: number) => {
    if (!layoutState.rightPanelCollapsed && rightWidth !== rightPreferred)
      setRightPreferred(rightWidth)
    setLeftPreferred(width)
  }
  const setRightWidth = (width: number) => {
    if (!layoutState.leftPanelCollapsed && leftWidth !== leftPreferred) setLeftPreferred(leftWidth)
    setRightPreferred(width)
  }
  useResponsiveDockPanels(layoutState, isMobile, singlePanel)
  const { handleToggleLeftPanel, handleToggleRightPanel } = useStudioDockToggles(
    layoutState,
    singlePanel,
    containerRef
  )

  const beforeFocus = useRef<{ left: boolean; right: boolean } | null>(null)
  const focus = () => {
    if (layoutState.leftPanelCollapsed && layoutState.rightPanelCollapsed) {
      dispatch(setSidePanelsCollapsed(beforeFocus.current ?? { left: false, right: false }))
      beforeFocus.current = null
    } else {
      beforeFocus.current = {
        left: layoutState.leftPanelCollapsed,
        right: layoutState.rightPanelCollapsed,
      }
      dispatch(setSidePanelsCollapsed({ left: true, right: true }))
    }
  }
  const dockStyle = {
    height: '100%',
    '--studio-left-width': `${leftWidth}px`,
    '--studio-right-width': `${rightWidth}px`,
  } as CSSProperties
  return {
    explorerView,
    setExplorerView,
    leftWidth,
    rightWidth,
    leftMax,
    rightMax,
    setLeftWidth,
    setRightWidth,
    handleToggleLeftPanel,
    handleToggleRightPanel,
    focus,
    dockStyle,
  }
}

function StudioExplorer({
  palette,
  view,
  onView,
  definition,
  compact,
}: {
  palette: ReactNode
  view: StudioExplorerView
  onView: (view: StudioExplorerView) => void
  definition: UnifiedProcessDefinition
  compact: boolean
}) {
  const { t } = useTranslation()
  return (
    <div className="studio-explorer">
      <div className="studio-explorer-tabs" role="group" aria-label={t('studio.tools')}>
        <button type="button" aria-pressed={view === 'nodes'} onClick={() => onView('nodes')}>
          <AppstoreOutlined aria-hidden="true" /> <span>{t('studio.nodes')}</span>
        </button>
        <button type="button" aria-pressed={view === 'outline'} onClick={() => onView('outline')}>
          <NodeIndexOutlined aria-hidden="true" /> <span>{t('studio.outline')}</span>
        </button>
      </div>
      <div className="studio-explorer-body" hidden={view !== 'nodes'}>
        {palette}
      </div>
      {view === 'outline' && <StudioOutline definition={definition} compact={compact} />}
    </div>
  )
}

export function DesignerLayout({
  layoutClassName,
  palette,
  canvas,
  propertiesPanel,
  onCopy,
  onPaste,
  onDelete,
  processVariablesDialog,
}: DesignerLayoutProps) {
  const dispatch = useAppDispatch()
  const { containerRef, width: containerWidth, compact: isMobile } = useCompactContainer(960)
  const narrowViewport = useMediaQuery('(max-width: 1200px)')
  const singlePanel =
    isMobile || (containerWidth === undefined ? narrowViewport : containerWidth <= 1200)
  const { graphRef } = useDesignerContext()
  const layoutState = useLayoutState()
  const flowDefinition = requireCurrentProcess(layoutState.currentProcess)
  const simulationEngine = useSimulationEngine(flowDefinition)
  const graphHighlights = useGraphHighlights(graphRef, flowDefinition, layoutState.rightPanelTab)
  const segmentedValue = resolveSegmentedValue(layoutState.rightPanelTab)
  const emptyPanel =
    !layoutState.selectedNodeId &&
    !layoutState.selectedEdge &&
    layoutState.rightPanelTab !== 'validation' &&
    layoutState.rightPanelTab !== 'debug'
  const contextMenuActions = useContextMenuActions({
    collapseLeftWhenOpeningPanel: singlePanel,
    contextMenu: layoutState.contextMenu,
    currentProcess: flowDefinition,
    dispatch,
    graphRef,
    onCopy,
    onDelete,
    onPaste,
    simulationEngine,
  })
  const dock = useStudioDockState(
    layoutState,
    isMobile,
    singlePanel,
    containerWidth ?? (typeof window === 'undefined' ? 1440 : window.innerWidth),
    containerRef
  )
  const {
    explorerView,
    setExplorerView,
    leftWidth,
    rightWidth,
    leftMax,
    rightMax,
    setLeftWidth,
    setRightWidth,
    handleToggleLeftPanel,
    handleToggleRightPanel,
    focus,
    dockStyle,
  } = dock
  return (
    <Layout
      ref={containerRef}
      className={`${layoutClassName} studio-editor${isMobile ? ' studio-compact' : ''}`}
      style={dockStyle}
    >
      <DesignerLeftSider
        collapsed={layoutState.leftPanelCollapsed}
        layoutClassName={layoutClassName}
        onToggle={handleToggleLeftPanel}
        palette={
          <StudioExplorer
            palette={palette}
            view={explorerView}
            onView={setExplorerView}
            definition={flowDefinition}
            compact={singlePanel}
          />
        }
        width={leftWidth}
        maxWidth={leftMax}
        onResize={setLeftWidth}
        compact={isMobile}
      />
      <ContentArea
        canvas={canvas}
        emptyCanvas={flowDefinition.nodes.length === 0}
        contextMenuActions={contextMenuActions}
        contextMenuState={layoutState.contextMenu}
        layoutClassName={layoutClassName}
        leftPanelCollapsed={layoutState.leftPanelCollapsed}
        rightPanelCollapsed={layoutState.rightPanelCollapsed}
        onToggleLeftPanel={handleToggleLeftPanel}
        onToggleRightPanel={handleToggleRightPanel}
        onFocus={focus}
      />
      <DesignerRightSider
        emptyPanel={emptyPanel}
        flowDefinition={flowDefinition}
        graphHighlights={graphHighlights}
        layoutClassName={layoutClassName}
        onToggleRightPanel={handleToggleRightPanel}
        propertiesPanel={propertiesPanel}
        rightPanelCollapsed={layoutState.rightPanelCollapsed}
        rightPanelTab={layoutState.rightPanelTab}
        selectedEdge={layoutState.selectedEdge}
        selectedNodeId={layoutState.selectedNodeId}
        segmentedValue={segmentedValue}
        simulationEngine={simulationEngine}
        width={rightWidth}
        maxWidth={rightMax}
        onResize={setRightWidth}
        compact={isMobile}
      />
      <DesignerModals
        collapseLeft={singlePanel}
        showHelpDocs={layoutState.showHelpDocs}
        showSearch={layoutState.showSearch}
        showShortcuts={layoutState.showShortcuts}
        processVariablesDialog={processVariablesDialog}
      />
    </Layout>
  )
}
