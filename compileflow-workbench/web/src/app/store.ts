import type { Reducer, UnknownAction } from '@reduxjs/toolkit'
import { combineReducers, configureStore } from '@reduxjs/toolkit'
import type { StateWithHistory } from 'redux-undo'
import undoable, { ActionCreators, ActionTypes } from 'redux-undo'

import {
  recordDocumentViewport,
  remapTransitionSelection,
  transitionDocumentPresentation,
  validViewport,
} from '@/authoring/designer/store/documentPresentation'
import {
  dismissDocumentSession,
  type SessionEditorHistory,
  transitionDocumentHistory,
} from '@/authoring/designer/store/documentSessions'
import editorReducer, {
  addConnection,
  addGraph,
  addNode,
  deleteConnection,
  deleteProcess,
  deleteGraph,
  deleteNode,
  loadOperateProcess,
  loadProcess,
  insertNodeOnConnection,
  moveExclusiveCondition,
  moveNodes,
  replaceImportedProcess,
  replaceContainerChildren,
  setBpmnDefaultConnection,
  updateConnection,
  updateProcessInfo,
  updateNode,
} from '@/authoring/designer/store/editorSlice'
import uiReducer, { selectEdge, selectNode } from '@/authoring/designer/store/uiSlice'
import { APP_BUILD_CONFIG } from '@/shared/config/buildConfig'
import { LIMITS } from '@/shared/constants'

const editorHistory = undoable(editorReducer, {
  limit: LIMITS.MAX_UNDO_HISTORY,
  filter: (action) => {
    // Process, node, and connection changes share one undo history.
    const undoableActions = new Set<string>([
      addGraph.type,
      addNode.type,
      updateNode.type,
      replaceContainerChildren.type,
      setBpmnDefaultConnection.type,
      updateProcessInfo.type,
      replaceImportedProcess.type,
      moveNodes.type,
      deleteNode.type,
      deleteGraph.type,
      addConnection.type,
      insertNodeOnConnection.type,
      updateConnection.type,
      moveExclusiveCondition.type,
      deleteConnection.type,
    ])
    return undoableActions.has(action.type)
  },
}) satisfies Reducer<StateWithHistory<import('@/authoring/designer/store/editorSlice').EditorState>>

const historyActions = new Set<string>([
  ActionTypes.UNDO,
  ActionTypes.REDO,
  ActionTypes.JUMP,
  ActionTypes.JUMP_TO_PAST,
  ActionTypes.JUMP_TO_FUTURE,
])
function inheritSessions(
  next: StateWithHistory<import('@/authoring/designer/store/editorSlice').EditorState>,
  previous: SessionEditorHistory
): SessionEditorHistory {
  return { ...next, sessions: previous.sessions, documentOrder: previous.documentOrder }
}

function restoreContent(
  previous: SessionEditorHistory,
  next: StateWithHistory<import('@/authoring/designer/store/editorSlice').EditorState>
): SessionEditorHistory {
  if (next.present === previous.present) return inheritSessions(next, previous)
  // History owns content, never persistence revisions or active request identities.
  if (next.present.documentRequestId !== previous.present.documentRequestId) return previous
  const present = {
    ...previous.present,
    currentProcess: next.present.currentProcess
      ? { ...next.present.currentProcess, updatedAt: previous.present.currentProcess?.updatedAt }
      : null,
    changeToken: next.present.changeToken,
    connectionScope: next.present.connectionScope,
    warnings: next.present.warnings,
    isModified: next.present.changeToken !== previous.present.savedChangeToken,
  }
  return inheritSessions({ ...next, present, _latestUnfiltered: present }, previous)
}

const editorWithHistory: Reducer<SessionEditorHistory> = (state, action) => {
  if (state && dismissDocumentSession.match(action)) {
    return {
      ...state,
      sessions: state.sessions.filter((entry) => entry.key !== action.payload),
      documentOrder: state.documentOrder.filter((key) => key !== action.payload),
    }
  }
  const next = editorHistory(state, action)
  if (!state) return { ...next, sessions: [], documentOrder: [] }
  if (next === state) return state
  if (historyActions.has(action.type)) return restoreContent(state, next)
  if (next.present.documentRequestId !== state.present.documentRequestId) {
    // Same-document reloads intentionally establish a fresh baseline. Returning to
    // a different saved document can recover only history for the exact loaded revision.
    const cleared = editorHistory(next, ActionCreators.clearHistory())
    return transitionDocumentHistory(state, cleared, {
      retainPrevious: !deleteProcess.fulfilled.match(action),
      restoreLoaded:
        loadProcess.fulfilled.match(action) || loadOperateProcess.fulfilled.match(action),
    })
  }
  return inheritSessions(next, state)
}

const combinedReducer = combineReducers({ editor: editorWithHistory, ui: uiReducer })
type CombinedState = ReturnType<typeof combinedReducer>

function clearRemovedSelection(state: CombinedState): CombinedState {
  const flow = state.editor.present.currentProcess
  const { selectedNodeId, selectedEdgeId } = state.ui
  if (selectedNodeId && !flow?.nodes.some((node) => node.id === selectedNodeId)) {
    return { ...state, ui: uiReducer(state.ui, selectNode(null)) }
  }
  if (selectedEdgeId && !flow?.connections.some((edge) => edge.id === selectedEdgeId)) {
    return { ...state, ui: uiReducer(state.ui, selectEdge(null)) }
  }
  return state
}

function rootReducer(state: CombinedState | undefined, action: UnknownAction): CombinedState {
  if (state && recordDocumentViewport.match(action)) {
    const { documentRequestId, viewport } = action.payload
    if (state.editor.present.documentRequestId !== documentRequestId || !validViewport(viewport))
      return state
    const previous = state.ui.documentViewport
    if (
      previous &&
      previous.scale === viewport.scale &&
      previous.centerX === viewport.centerX &&
      previous.centerY === viewport.centerY
    )
      return state
    return { ...state, ui: { ...state.ui, documentViewport: viewport } }
  }
  const next = combinedReducer(state, action)
  if (!state) return next
  if (next.editor.present.documentRequestId !== state.editor.present.documentRequestId) {
    return {
      ...next,
      ui: transitionDocumentPresentation(
        state.ui,
        state.editor,
        next.editor,
        loadProcess.fulfilled.match(action) || loadOperateProcess.fulfilled.match(action)
      ),
    }
  }
  if (dismissDocumentSession.match(action)) {
    return {
      ...next,
      ui: {
        ...next.ui,
        savedDocumentPresentations: next.ui.savedDocumentPresentations.filter(
          (entry) => entry.key !== action.payload
        ),
      },
    }
  }
  if (next.editor.present.currentProcess === state.editor.present.currentProcess) return next
  const ui = remapTransitionSelection(next.ui, state.editor, next.editor)
  return clearRemovedSelection(ui === next.ui ? next : { ...next, ui })
}

export const store = configureStore({
  reducer: rootReducer,
  middleware: (getDefaultMiddleware) =>
    getDefaultMiddleware({
      serializableCheck: {
        ignoredPaths: [
          'editor.past', // Ignore the entire past array (all history entries)
          'editor.future', // Ignore the entire future array (all redo entries)
        ],
      },
    }),
})

export { ActionCreators as UndoActionCreators }

declare global {
  interface Window {
    __COMPILEFLOW_DEBUG__?: unknown
  }
}

if (
  typeof window !== 'undefined' &&
  APP_BUILD_CONFIG.buildMode === 'development' &&
  APP_BUILD_CONFIG.enableDebug
) {
  window.__COMPILEFLOW_DEBUG__ = {
    store,
    getState: () => store.getState(),
    dispatch: (action: Parameters<typeof store.dispatch>[0]) => store.dispatch(action),
  }
}

export type RootState = ReturnType<typeof store.getState>
export type AppDispatch = typeof store.dispatch
