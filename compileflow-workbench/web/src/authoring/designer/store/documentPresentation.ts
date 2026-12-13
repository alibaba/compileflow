import { createAction } from '@reduxjs/toolkit'

import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import type { TbbpmConnection } from '@/shared/processes/types/tbbpm'

import { MAX_GRAPH_SCALE, MIN_GRAPH_SCALE } from '../canvas/graphScale'

import type { SessionEditorHistory } from './documentSessions'
import { identifyDocument } from './documentSessions'
import type { UiState } from './uiSlice'

export interface GraphViewport {
  scale: number
  centerX: number
  centerY: number
}

export interface DocumentPresentation {
  selectedNodeId: string | null
  selectedEdgeId: string | null
  leftPanelCollapsed: boolean
  rightPanelCollapsed: boolean
  rightPanelTab: 'properties' | 'edge' | 'none'
  viewMode: UiState['viewMode']
  showGridlines: boolean
  explorerView: 'nodes' | 'outline'
  viewport: GraphViewport | null
}

export interface SavedDocumentPresentation {
  key: string
  revision: string
  transition?: TbbpmConnection
  value: DocumentPresentation
}

export const recordDocumentViewport = createAction<{
  documentRequestId: string
  viewport: GraphViewport
}>('ui/recordDocumentViewport')

export function validViewport(viewport: GraphViewport): boolean {
  return (
    Number.isFinite(viewport.scale) &&
    viewport.scale >= MIN_GRAPH_SCALE &&
    viewport.scale <= MAX_GRAPH_SCALE &&
    Number.isFinite(viewport.centerX) &&
    Number.isFinite(viewport.centerY)
  )
}

function snapshotPresentation(ui: UiState): DocumentPresentation {
  const tab = ui.rightPanelTab
  return {
    selectedNodeId: ui.selectedNodeId,
    selectedEdgeId: ui.selectedEdgeId,
    leftPanelCollapsed: ui.leftPanelCollapsed,
    rightPanelCollapsed: ui.rightPanelCollapsed,
    rightPanelTab: tab === 'properties' || tab === 'edge' ? tab : 'none',
    viewMode: ui.viewMode,
    showGridlines: ui.showGridlines,
    explorerView: ui.explorerView,
    viewport: ui.documentViewport,
  }
}

function defaultPresentation(ui: UiState): DocumentPresentation {
  return {
    selectedNodeId: null,
    selectedEdgeId: null,
    rightPanelTab: 'none',
    leftPanelCollapsed: false,
    rightPanelCollapsed: false,
    viewMode: 'visual',
    showGridlines: ui.showGridlines,
    explorerView: 'nodes',
    viewport: null,
  }
}

// TBBPM XML stores the transitions themselves, never their generated IDs.
// Match the business fields in both directions. Parallel edges can share both
// endpoints, and identical branches have no safe identity across parses.
function uniqueTransition(flow: UnifiedProcessDefinition | null, edge?: TbbpmConnection) {
  if (!edge || flow?.type !== 'TBBPM') return
  const matches = flow.connections.filter(
    (candidate) =>
      candidate.sourceId === edge.sourceId &&
      candidate.targetId === edge.targetId &&
      candidate.condition === edge.condition &&
      candidate.name === edge.name
  )
  return matches.length === 1 ? matches[0] : undefined
}

function selectedTransition(editor: SessionEditorHistory, id: string | null) {
  const flow = editor.present.currentProcess
  if (!id || flow?.type !== 'TBBPM') return
  return uniqueTransition(
    flow,
    flow.connections.find((edge) => edge.id === id)
  )
}

export function remapTransitionSelection(
  ui: UiState,
  previous: SessionEditorHistory,
  next: SessionEditorHistory
): UiState {
  const flow = next.present.currentProcess
  if (flow?.type !== 'TBBPM' || previous.present.connectionScope === next.present.connectionScope)
    return ui
  const selectedEdgeId =
    uniqueTransition(flow, selectedTransition(previous, ui.selectedEdgeId))?.id ?? null
  return {
    ...ui,
    selectedEdgeId,
    rightPanelTab: ui.rightPanelTab === 'edge' && !selectedEdgeId ? 'none' : ui.rightPanelTab,
    contextMenu: { visible: false, position: null, type: 'canvas' },
  }
}

function restoredPresentation(
  restored: SavedDocumentPresentation | undefined,
  flow: UnifiedProcessDefinition | null
) {
  if (!restored || flow?.type !== 'TBBPM') return restored?.value
  return {
    ...restored.value,
    selectedEdgeId: uniqueTransition(flow, restored.transition)?.id ?? null,
  }
}

function validatedSelection(value: DocumentPresentation, editor: SessionEditorHistory) {
  const flow = editor.present.currentProcess
  const selectedNodeId = flow?.nodes.some((node) => node.id === value.selectedNodeId)
    ? value.selectedNodeId
    : null
  const selectedEdgeId =
    !selectedNodeId && flow?.connections.some((edge) => edge.id === value.selectedEdgeId)
      ? value.selectedEdgeId
      : null
  const rightPanelTab: DocumentPresentation['rightPanelTab'] =
    value.rightPanelTab === 'properties' && selectedNodeId
      ? 'properties'
      : value.rightPanelTab === 'edge' && selectedEdgeId
        ? 'edge'
        : 'none'
  return { selectedNodeId, selectedEdgeId, rightPanelTab }
}

function restorePresentation(
  ui: UiState,
  value: DocumentPresentation | undefined,
  editor: SessionEditorHistory
): UiState {
  const saved = value ?? defaultPresentation(ui)
  const { viewport, ...presentation } = saved
  return {
    ...ui,
    ...presentation,
    ...validatedSelection(saved, editor),
    documentViewport: viewport,
    contextMenu: { visible: false, position: null, type: 'canvas' },
    showSearch: false,
    showHelpDocs: false,
    showShortcuts: false,
  }
}

/** The accepted document load establishes presentation authority as well as content authority. */
export function transitionDocumentPresentation(
  ui: UiState,
  previous: SessionEditorHistory,
  next: SessionEditorHistory,
  restoreLoaded: boolean
): UiState {
  const leaving = identifyDocument(previous.present),
    entering = identifyDocument(next.present)
  const different = leaving?.key !== entering?.key
  const old = ui.savedDocumentPresentations
  const restored =
    restoreLoaded && different && entering
      ? old.find(
          (entry) =>
            entry.key === entering.key &&
            entry.revision === entering.revision &&
            previous.sessions.some(
              (session) => session.key === entry.key && session.revision === entry.revision
            )
        )
      : undefined
  const allowed = next.sessions
  const cached = old.filter(
    (entry) =>
      entry.key !== leaving?.key &&
      allowed.some((session) => session.key === entry.key && session.revision === entry.revision)
  )
  // Use the history reducer's archive decision, rather than inventing a second dirty/save policy.
  if (
    different &&
    leaving &&
    allowed.some((session) => session.key === leaving.key && session.revision === leaving.revision)
  ) {
    cached.unshift({
      key: leaving.key,
      revision: leaving.revision,
      transition: selectedTransition(previous, ui.selectedEdgeId),
      value: snapshotPresentation(ui),
    })
  }
  // An explicit reload must clear stale graph/selection authority, but does not
  // take the user out of the code or split view they were deliberately using.
  const fresh =
    restoreLoaded && !different && entering
      ? { ...defaultPresentation(ui), viewMode: ui.viewMode }
      : restoredPresentation(restored, next.present.currentProcess)
  return { ...restorePresentation(ui, fresh, next), savedDocumentPresentations: cached }
}
