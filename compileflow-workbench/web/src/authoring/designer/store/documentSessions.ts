import { createAction } from '@reduxjs/toolkit'
import type { StateWithHistory } from 'redux-undo'

import type { EditorState } from './editorSlice'

const MAX_INACTIVE_DOCUMENTS = 7
const MAX_ARCHIVED_ELEMENTS = 60_000

export interface DocumentIdentity {
  key: string
  owner: 'local' | 'operate'
  id: string
  modelType: 'BPMN' | 'TBBPM'
  name: string
  revision: string
}

type ContentSnapshot = Pick<
  EditorState,
  'currentProcess' | 'connectionScope' | 'changeToken' | 'warnings'
>

export interface DocumentSession extends DocumentIdentity {
  savedChangeToken: string | null
  past: ContentSnapshot[]
  future: ContentSnapshot[]
}

export interface SessionEditorHistory extends StateWithHistory<EditorState> {
  sessions: DocumentSession[]
  documentOrder: string[]
}

export const dismissDocumentSession = createAction<string>('editor/dismissDocumentSession')

export function identifyDocument(state: EditorState): DocumentIdentity | null {
  const flow = state.currentProcess
  if (!flow) return null
  const owner = state.operateBinding ? 'operate' : 'local'
  const id = state.operateBinding?.processCode ?? flow.id
  const revision = state.operateBinding?.revision ?? state.localRevision
  if (!revision) return null
  return {
    key: JSON.stringify([owner, id, flow.type]),
    owner,
    id,
    modelType: flow.type,
    name: flow.name || flow.code || id,
    revision,
  }
}

function snapshot(state: EditorState): ContentSnapshot {
  return {
    currentProcess: state.currentProcess,
    connectionScope: state.connectionScope,
    changeToken: state.changeToken,
    warnings: state.warnings,
  }
}

function snapshotCost(entry: ContentSnapshot): number {
  return (
    1 + (entry.currentProcess?.nodes.length ?? 0) + (entry.currentProcess?.connections.length ?? 0)
  )
}

function withinBudget(sessions: DocumentSession[]): DocumentSession[] {
  let available = MAX_ARCHIVED_ELEMENTS
  return sessions.slice(0, MAX_INACTIVE_DOCUMENTS).map((session) => {
    const cost = [...session.past, ...session.future].reduce(
      (total, entry) => total + snapshotCost(entry),
      0
    )
    if (cost > available) return { ...session, past: [], future: [] }
    available -= cost
    return session
  })
}

/**
 * Retain only clean, explicitly persisted content. A dirty, conflicted or saving
 * document must never be restored from memory after a user leaves it.
 */
function archive(state: SessionEditorHistory, identity: DocumentIdentity): DocumentSession | null {
  const { present, past, future } = state
  if (present.isModified || present.isSaving || present.conflict) return null
  const belongsToDocument = (entry: EditorState) =>
    entry.documentRequestId === present.documentRequestId
  return {
    ...identity,
    savedChangeToken: present.savedChangeToken,
    past: past.filter(belongsToDocument).map(snapshot),
    future: future.filter(belongsToDocument).map(snapshot),
  }
}

function restore(
  next: StateWithHistory<EditorState>,
  cached: DocumentSession
): StateWithHistory<EditorState> {
  // Always keep the newly loaded content and CAS/request identities authoritative.
  const present = {
    ...next.present,
    changeToken: cached.savedChangeToken,
    savedChangeToken: cached.savedChangeToken,
    isModified: false,
  }
  const bind = (content: ContentSnapshot): EditorState => ({
    ...present,
    ...content,
    isModified: content.changeToken !== present.savedChangeToken,
  })
  const past = cached.past.map(bind)
  const future = cached.future.map(bind)
  return {
    ...next,
    past,
    present,
    future,
    group: null,
    _latestUnfiltered: present,
    index: past.length,
    limit: past.length + future.length + 1,
  }
}

function reconcileDocumentOrder(
  previous: SessionEditorHistory,
  sessions: DocumentSession[],
  entering: DocumentIdentity | null
): string[] {
  const keys = new Set([
    ...sessions.map((session) => session.key),
    ...(entering ? [entering.key] : []),
  ])
  const ordered = previous.documentOrder.filter((key) => keys.delete(key))
  return [...ordered, ...keys]
}

/** Called only after the reducer accepts a new document lifetime. */
export function transitionDocumentHistory(
  previous: SessionEditorHistory,
  cleared: StateWithHistory<EditorState>,
  policy: { retainPrevious: boolean; restoreLoaded: boolean }
): SessionEditorHistory {
  const leaving = identifyDocument(previous.present)
  const entering = identifyDocument(cleared.present)
  const cache = previous.sessions
  const differentDocument = leaving?.key !== entering?.key
  const cached =
    policy.restoreLoaded && differentDocument && entering
      ? cache.find((entry) => entry.key === entering.key && entry.revision === entering.revision)
      : undefined

  const sessions = cache.filter(
    (entry) => entry.key !== leaving?.key && entry.key !== entering?.key
  )
  if (differentDocument && policy.retainPrevious && leaving) {
    const saved = archive(previous, leaving)
    if (saved) sessions.unshift(saved)
  }
  const bounded = withinBudget(sessions)
  const documentOrder = reconcileDocumentOrder(previous, bounded, entering)
  return {
    ...(cached ? restore(cleared, cached) : cleared),
    sessions: bounded,
    documentOrder,
  }
}
