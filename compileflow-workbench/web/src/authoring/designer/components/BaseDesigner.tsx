import type { Graph } from '@antv/x6'
import React, { ReactNode, Suspense, useCallback, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { generateId } from '@/authoring/designer/identifiers'
import type { NodePositionUpdate } from '@/shared/processes/types/graphTypes'

import { executeViewCommand } from '../canvas/viewCommands'
import { DesignerProvider } from '../context'
import { createCanvasShortcuts } from '../hooks/canvasShortcuts'
import { useClipboard } from '../hooks/useClipboard'
import { useKeyboardShortcuts } from '../hooks/useKeyboardShortcuts'
import {
  deleteConnection as deleteConnectionAction,
  deleteGraph,
  moveNodes,
  deleteNode as deleteNodeAction,
  addConnection,
  selectCurrentProcess,
} from '../store/editorSlice'
import {
  selectContextMenu,
  selectEdge,
  selectNode,
  selectSelectedNodeId,
  selectViewMode,
  togglePanel,
} from '../store/uiSlice'

import CanvasToolbar from './CanvasToolbar'
import CreateConnectionDialog from './CreateConnectionDialog'
import { DesignerErrorBoundary } from './DesignerErrorBoundary'
import { DesignerLayout } from './DesignerLayout'
import { SuspenseFallback } from './LoadingFeedback'
import { ScopeNavigator } from './ScopeNavigator'

export interface BaseDesignerProps {
  onGraphReady?: (graph: Graph | null) => void
  processVariablesDialog: {
    open: boolean
    onClose: () => void
  }
}

export interface BaseDesignerCoreProps extends BaseDesignerProps {
  layoutClassName: string
  renderPalette: (graph: Graph | null) => ReactNode
  renderCanvas: (onGraphReady: (graph: Graph) => void) => ReactNode
  renderPropertiesPanel: () => ReactNode
}

function useDesignerGraphActions(graph: Graph | null) {
  const dispatch = useAppDispatch()
  const { copyNodes, duplicateNodes, pasteNodes, pasteIntoScope } = useClipboard(graph)
  const selectedNodeId = useAppSelector(selectSelectedNodeId)
  const contextMenu = useAppSelector(selectContextMenu)
  const [connectionDialog, setConnectionDialog] = useState({
    open: false,
    initialNodeIds: [] as string[],
  })

  const duplicateSelection = useCallback(() => {
    duplicateNodes(
      graph
        ?.getSelectedCells()
        .filter((cell) => cell.isNode())
        .map((cell) => cell.id) ?? []
    )
  }, [duplicateNodes, graph])

  const deleteSelection = useCallback(() => {
    const selectedCells = graph?.getSelectedCells() ?? []
    if (selectedCells.length === 0) {
      if (selectedNodeId) dispatch(deleteNodeAction(selectedNodeId))
      return
    }
    dispatch(
      deleteGraph({
        nodeIds: selectedCells.filter((cell) => cell.isNode()).map((cell) => cell.id),
        connectionIds: selectedCells.filter((cell) => cell.isEdge()).map((cell) => cell.id),
      })
    )
    dispatch(selectNode(null))
    dispatch(selectEdge(null))
  }, [dispatch, graph, selectedNodeId])

  const applyLayout = useCallback(
    (positions: NodePositionUpdate[]) => dispatch(moveNodes(positions)),
    [dispatch]
  )

  const openConnectionDialog = useCallback(() => {
    const initialNodeIds =
      graph
        ?.getSelectedCells()
        .filter((cell) => cell.isNode())
        .map((cell) => cell.id) ?? []
    setConnectionDialog({ open: true, initialNodeIds })
  }, [graph])

  const createConnection = useCallback(
    (sourceId: string, targetId: string) => {
      const connection = { id: generateId(), sourceId, targetId, name: '' }
      dispatch(addConnection(connection))
      graph?.cleanSelection()
      dispatch(selectEdge(connection.id))
      setConnectionDialog({ open: false, initialNodeIds: [] })
    },
    [dispatch, graph]
  )

  const copyContextTarget = useCallback(() => {
    if (contextMenu.targetId) copyNodes([contextMenu.targetId])
  }, [contextMenu.targetId, copyNodes])

  const deleteContextTarget = useCallback(() => {
    if (!contextMenu.targetId) return
    if (contextMenu.type === 'node') dispatch(deleteNodeAction(contextMenu.targetId))
    if (contextMenu.type === 'edge') dispatch(deleteConnectionAction(contextMenu.targetId))
  }, [contextMenu.targetId, contextMenu.type, dispatch])

  return {
    applyLayout,
    closeConnectionDialog: () => setConnectionDialog({ open: false, initialNodeIds: [] }),
    connectionDialog,
    copyContextTarget,
    createConnection,
    deleteContextTarget,
    deleteSelection,
    duplicateSelection,
    openConnectionDialog,
    pasteNodes,
    pasteIntoScope,
  }
}

export function BaseDesignerCore({
  onGraphReady,
  layoutClassName,
  renderPalette,
  renderCanvas,
  renderPropertiesPanel,
  processVariablesDialog,
}: BaseDesignerCoreProps) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const currentProcess = useAppSelector(selectCurrentProcess)

  const canvasVisible = useAppSelector(selectViewMode) !== 'xml'
  const [graphInstance, setGraphInstance] = useState<Graph | null>(null)
  const actions = useDesignerGraphActions(graphInstance)

  const handleGraphReady = useCallback(
    (graph: Graph) => {
      setGraphInstance(graph)
      onGraphReady?.(graph)
    },
    [onGraphReady]
  )

  // Copy/paste shortcuts are registered at UnifiedDesigner page level to avoid duplicate handlers.
  const available = canvasVisible && Boolean(graphInstance)
  useKeyboardShortcuts(
    createCanvasShortcuts(
      {
        delete: actions.deleteSelection,
        duplicate: actions.duplicateSelection,
        search: () => dispatch(togglePanel('showSearch')),
        help: () => dispatch(togglePanel('showShortcuts')),
        'select-all': () => graphInstance?.select(graphInstance.getCells()),
        'zoom-in': () => executeViewCommand(graphInstance, 'zoom-in', available),
        'zoom-out': () => executeViewCommand(graphInstance, 'zoom-out', available),
        'zoom-fit': () => executeViewCommand(graphInstance, 'fit', available),
      },
      t,
      available
    )
  )

  return (
    <>
      <DesignerLayout
        layoutClassName={layoutClassName}
        palette={renderPalette(graphInstance)}
        canvas={
          <div
            className="studio-canvas-frame"
            style={{ display: 'flex', flexDirection: 'column', flex: 1, minHeight: 0 }}
          >
            {currentProcess && (
              <ScopeNavigator
                definition={currentProcess}
                graph={graphInstance}
                onPasteIntoScope={actions.pasteIntoScope}
              />
            )}
            <CanvasToolbar
              graph={graphInstance}
              onLayoutSelection={actions.applyLayout}
              onCreateConnection={actions.openConnectionDialog}
              onDuplicateSelection={actions.duplicateSelection}
              onDeleteSelection={actions.deleteSelection}
            />
            <div style={{ flex: 1, position: 'relative', overflow: 'hidden' }}>
              {renderCanvas(handleGraphReady)}
            </div>
          </div>
        }
        propertiesPanel={
          <Suspense fallback={<SuspenseFallback text={t('designer.loading.propertiesPanel')} />}>
            {renderPropertiesPanel()}
          </Suspense>
        }
        onCopy={actions.copyContextTarget}
        onPaste={actions.pasteNodes}
        onDelete={actions.deleteContextTarget}
        processVariablesDialog={processVariablesDialog}
      />
      {currentProcess && (
        <CreateConnectionDialog
          open={actions.connectionDialog.open}
          process={currentProcess}
          initialNodeIds={actions.connectionDialog.initialNodeIds}
          onCancel={actions.closeConnectionDialog}
          onCreate={actions.createConnection}
        />
      )}
    </>
  )
}

export function withDesignerWrapper(Core: React.ComponentType<BaseDesignerProps>) {
  return function DesignerWithErrorBoundary(props: BaseDesignerProps) {
    return (
      <DesignerErrorBoundary>
        <DesignerProvider>
          <Core {...props} />
        </DesignerProvider>
      </DesignerErrorBoundary>
    )
  }
}
