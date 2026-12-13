import { createSlice, PayloadAction } from '@reduxjs/toolkit'

import type { DesignerViewMode } from '../types/designerView'

import type { GraphViewport, SavedDocumentPresentation } from './documentPresentation'

export interface UiState {
  selectedNodeId: string | null
  selectedEdgeId: string | null

  rightPanelTab: 'properties' | 'edge' | 'validation' | 'debug' | 'none'
  leftPanelCollapsed: boolean
  rightPanelCollapsed: boolean

  showShortcuts: boolean
  showHelpDocs: boolean
  showSearch: boolean
  showGridlines: boolean

  contextMenu: {
    visible: boolean
    position: { x: number; y: number } | null
    type: 'canvas' | 'node' | 'edge'
    targetId?: string
  }

  viewMode: DesignerViewMode
  explorerView: 'nodes' | 'outline'
  documentViewport: GraphViewport | null
  savedDocumentPresentations: SavedDocumentPresentation[]
  pendingFieldDrafts: Record<string, string>
}

interface UiRootState {
  ui: UiState
}

const initialState: UiState = {
  selectedNodeId: null,
  selectedEdgeId: null,
  rightPanelTab: 'none',
  leftPanelCollapsed: false,
  rightPanelCollapsed: false,
  showShortcuts: false,
  showHelpDocs: false,
  showSearch: false,
  showGridlines: true,
  contextMenu: {
    visible: false,
    position: null,
    type: 'canvas',
  },
  viewMode: 'visual',
  explorerView: 'nodes',
  documentViewport: null,
  savedDocumentPresentations: [],
  pendingFieldDrafts: {},
}

const uiSlice = createSlice({
  name: 'ui',
  initialState,
  reducers: {
    setPendingFieldDraft(
      state,
      action: PayloadAction<{ ownerId: string; documentRequestId: string; pending: boolean }>
    ) {
      const { ownerId, documentRequestId, pending } = action.payload
      if (pending) {
        state.pendingFieldDrafts[ownerId] = documentRequestId
      } else if (state.pendingFieldDrafts[ownerId] === documentRequestId) {
        delete state.pendingFieldDrafts[ownerId]
      }
    },

    selectNode(state, action: PayloadAction<string | null>) {
      state.selectedNodeId = action.payload
      state.selectedEdgeId = null
      if (action.payload) {
        state.rightPanelTab = 'properties'
      } else if (state.rightPanelTab === 'properties' || state.rightPanelTab === 'edge') {
        state.rightPanelTab = 'none'
      }
    },

    selectEdge(state, action: PayloadAction<string | null>) {
      state.selectedEdgeId = action.payload
      state.selectedNodeId = null
      if (action.payload) {
        state.rightPanelTab = 'edge'
      } else if (state.rightPanelTab === 'edge' || state.rightPanelTab === 'properties') {
        state.rightPanelTab = 'none'
      }
    },

    togglePanel(state, action: PayloadAction<'showShortcuts' | 'showHelpDocs' | 'showSearch'>) {
      state[action.payload] = !state[action.payload]
    },

    toggleLeftPanel(state) {
      state.leftPanelCollapsed = !state.leftPanelCollapsed
    },

    toggleRightPanel(state) {
      state.rightPanelCollapsed = !state.rightPanelCollapsed
    },

    setSidePanelsCollapsed(state, action: PayloadAction<{ left: boolean; right: boolean }>) {
      state.leftPanelCollapsed = action.payload.left
      state.rightPanelCollapsed = action.payload.right
    },

    setRightPanelTab(
      state,
      action: PayloadAction<'properties' | 'edge' | 'validation' | 'debug' | 'none'>
    ) {
      state.rightPanelTab = action.payload
    },

    openRightPanelTab(
      state,
      action: PayloadAction<{
        tab: 'properties' | 'edge' | 'validation' | 'debug'
        collapseLeft: boolean
      }>
    ) {
      state.rightPanelTab = action.payload.tab
      state.rightPanelCollapsed = false
      if (action.payload.collapseLeft) {
        state.leftPanelCollapsed = true
      }
    },

    showContextMenu(
      state,
      action: PayloadAction<{
        position: { x: number; y: number }
        type: 'canvas' | 'node' | 'edge'
        targetId?: string
      }>
    ) {
      state.contextMenu = {
        visible: true,
        position: action.payload.position,
        type: action.payload.type,
        targetId: action.payload.targetId,
      }
    },

    hideContextMenu(state) {
      state.contextMenu = {
        visible: false,
        position: null,
        type: 'canvas',
      }
    },

    toggleGridlines(state) {
      state.showGridlines = !state.showGridlines
    },

    setExplorerView(state, action: PayloadAction<'nodes' | 'outline'>) {
      state.explorerView = action.payload
    },

    switchView(state, action: PayloadAction<DesignerViewMode>) {
      state.viewMode = action.payload
    },
  },
})

export const {
  setPendingFieldDraft,
  selectNode,
  selectEdge,
  togglePanel,
  setRightPanelTab,
  openRightPanelTab,
  showContextMenu,
  hideContextMenu,
  toggleGridlines,
  switchView,
  setExplorerView,
  toggleLeftPanel,
  toggleRightPanel,
  setSidePanelsCollapsed,
} = uiSlice.actions

export default uiSlice.reducer

export const selectHasPendingFieldDrafts = (
  state: UiRootState & { editor: { present: { documentRequestId: string | null } } }
) => {
  const documentRequestId = state.editor.present.documentRequestId
  return (
    documentRequestId !== null &&
    Object.values(state.ui.pendingFieldDrafts).includes(documentRequestId)
  )
}

export const selectSelectedNodeId = (state: UiRootState) => state.ui.selectedNodeId
export const selectSelectedEdgeId = (state: UiRootState) => state.ui.selectedEdgeId
export const selectRightPanelTab = (state: UiRootState) => state.ui.rightPanelTab
export const selectShowShortcuts = (state: UiRootState) => state.ui.showShortcuts
export const selectShowHelpDocs = (state: UiRootState) => state.ui.showHelpDocs
export const selectShowSearch = (state: UiRootState) => state.ui.showSearch
export const selectShowGridlines = (state: UiRootState) => state.ui.showGridlines
export const selectContextMenu = (state: UiRootState) => state.ui.contextMenu
export const selectViewMode = (state: UiRootState) => state.ui.viewMode
export const selectLeftPanelCollapsed = (state: UiRootState) => state.ui.leftPanelCollapsed
export const selectRightPanelCollapsed = (state: UiRootState) => state.ui.rightPanelCollapsed
