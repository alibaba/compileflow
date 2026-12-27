import {
  createAsyncThunk,
  createSelector,
  createSlice,
  lruMemoize,
  nanoid,
  PayloadAction,
} from '@reduxjs/toolkit'
import type { StateWithHistory } from 'redux-undo'

import { generateCode, generateId } from '@/authoring/designer/identifiers'
import {
  mapDesignerToOperateUpdate,
  mapOperateDefinitionToUnified,
  parseProcessContractTimestamp,
} from '@/authoring/designer/integration/operateProcessBridge'
import {
  deleteProcess as deleteOperateProcess,
  getProcessByCode,
  updateProcess as updateOperateProcess,
} from '@/shared/api/processes'
import type { ProcessModelType } from '@/shared/contracts'
import { toError } from '@/shared/errors'
import { DEFAULT_BPMN_XML } from '@/shared/processes/bpmnTemplates'
import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type { ParseWarning } from '@/shared/processes/serialization/xmlTypes'
import { DEFAULT_TBBPM_XML } from '@/shared/processes/tbbpmTemplates'
import { messageIdIssue } from '@/shared/processes/types/bpmnIdentifiers'
import type {
  BaseConnection,
  BaseNode,
  BpmnConnection,
  BpmnNode,
  ProcessConnection,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'
import type { NodePositionUpdate } from '@/shared/processes/types/graphTypes'
import { isContainerChildCandidate } from '@/shared/processes/types/nodeHierarchy'
import {
  getTbbpmChildNodeTypes,
  type TbbpmConnection,
  type TbbpmNode,
} from '@/shared/processes/types/tbbpm'
import { isBpmnNode, isTbbpmNode } from '@/shared/processes/types/typeGuards'

import { processConflict, type ProcessConflict } from '../api/processConflict'
import type { NewStoredProcess, StoredProcess } from '../api/processStorageTypes'
import { planConnectionInsertion, type ConnectionInsertion } from '../canvas/connectionInsertion'

const IMPORTED_FLOW_NAME_FALLBACK = 'Imported flow'
type ReplaceImportedProcessInput = {
  xml: string
  type: ProcessModelType
  documentRequestId: string | null
  preferXmlName?: boolean
}
type NodeUpdates = Partial<Omit<BaseNode, 'id' | 'type'>>
type ConnectionUpdates = Partial<Omit<BaseConnection, 'id'>>
type ConnectionGeometryUpdate = Pick<BaseConnection, 'id' | 'waypoints'>

export function exclusiveConditionIds(process: UnifiedProcessDefinition, nodeId: string): string[] {
  const node = process.nodes.find((candidate) => candidate.id === nodeId)
  if (node?.type !== 'exclusive' && node?.type !== 'bpmn:ExclusiveGateway') return []
  const fallback = node.type === 'bpmn:ExclusiveGateway' ? node.properties.default : undefined
  return process.connections
    .filter((edge) => edge.sourceId === nodeId && edge.id !== fallback && edge.condition?.trim())
    .map((edge) => edge.id)
}

type ProcessInfoUpdates = Partial<
  Omit<UnifiedProcessDefinition, 'code' | 'connections' | 'id' | 'nodes' | 'type'>
>

interface ParsedProcessXml {
  data: UnifiedProcessDefinition
  warnings: ParseWarning[]
}

async function loadProcessStorage() {
  const { processStorage } = await import('../api/processStorage')
  return processStorage
}

function parseProcessXml(xml: string, type: ProcessModelType): ParsedProcessXml {
  const parseResult = type === 'BPMN' ? parseBpmnXml(xml) : parseTbbpmXml(xml)

  if (!parseResult.success || !parseResult.data) {
    throw new Error(parseResult.error?.message || 'Failed to parse XML')
  }

  return {
    data: parseResult.data,
    warnings: parseResult.warnings ?? [],
  }
}

function resolveImportedProcessName({
  currentProcess,
  parsedProcess,
  preferXmlName,
}: {
  currentProcess: UnifiedProcessDefinition | null
  parsedProcess: UnifiedProcessDefinition
  preferXmlName?: boolean
}) {
  if (preferXmlName) {
    return parsedProcess.name || currentProcess?.name || IMPORTED_FLOW_NAME_FALLBACK
  }
  return currentProcess?.name || parsedProcess.name || IMPORTED_FLOW_NAME_FALLBACK
}

function resolveImportedProcessIdentity({
  currentProcess,
  parsedProcess,
  preferXmlName,
  updatedAt,
}: {
  currentProcess: UnifiedProcessDefinition | null
  parsedProcess: UnifiedProcessDefinition
  preferXmlName?: boolean
  updatedAt: number
}): Pick<UnifiedProcessDefinition, 'code' | 'id' | 'name' | 'updatedAt'> {
  return {
    id: currentProcess?.id || parsedProcess.id || generateId(),
    code: currentProcess?.code || parsedProcess.code || generateCode(),
    name: resolveImportedProcessName({ currentProcess, parsedProcess, preferXmlName }),
    updatedAt,
  }
}

function inheritedImportedProcessMetadata(
  currentProcess: UnifiedProcessDefinition | null
): Partial<Pick<UnifiedProcessDefinition, 'category' | 'createdAt' | 'tags'>> {
  if (!currentProcess) return {}

  return {
    createdAt: currentProcess.createdAt,
    category: currentProcess.category,
    tags: currentProcess.tags,
  }
}

function mergeImportedProcess<Definition extends UnifiedProcessDefinition>({
  currentProcess,
  parsedProcess,
  preferXmlName,
  updatedAt,
}: {
  currentProcess: UnifiedProcessDefinition | null
  parsedProcess: Definition
  preferXmlName?: boolean
  updatedAt: number
}): Definition {
  return {
    ...parsedProcess,
    ...inheritedImportedProcessMetadata(currentProcess),
    ...resolveImportedProcessIdentity({
      currentProcess,
      parsedProcess,
      preferXmlName,
      updatedAt,
    }),
  }
}

export interface EditorState {
  currentProcess: UnifiedProcessDefinition | null
  isModified: boolean
  /** Unique identity of the latest user-visible content mutation. */
  changeToken: string | null
  savedChangeToken: string | null
  isLoading: boolean
  isSaving: boolean
  error: string | null
  warnings: ParseWarning[]
  /** When set, save persists to the operate flow API instead of IndexedDB. */
  operateBinding: { processCode: string; revision: string } | null
  /** Persistence metadata is never rewound by undo/redo. */
  localRevision: string | null
  conflict: ProcessConflict | null
  /** Latest content transition allowed to replace or clear the editor document. */
  activeContentRequestId: string | null
  /** Document identity shared by its edit history, including same-ID reloads. */
  documentRequestId: string | null
  /** TBBPM transition IDs are only unique within one parse of the document. */
  connectionScope: string | null
  /** Correlates cancellation failures, which have no thunk rejection payload. */
  activeSaveRequestId: string | null
}

interface EditorRootState {
  editor: StateWithHistory<EditorState>
}

// currentProcess starts as null; the UnifiedDesigner skeleton guard (if (!currentProcess)) requires this.
// All reducers that mutate currentProcess already have null-guards.
const initialState: EditorState = {
  currentProcess: null,
  isModified: false,
  changeToken: null,
  savedChangeToken: null,
  isLoading: false,
  isSaving: false,
  error: null,
  warnings: [],
  operateBinding: null,
  localRevision: null,
  conflict: null,
  activeContentRequestId: null,
  documentRequestId: null,
  connectionScope: null,
  activeSaveRequestId: null,
}

interface ChangeTokenMeta {
  changeToken: string
}

type ChangeAction<T> = PayloadAction<T, string, ChangeTokenMeta>

function prepareChange<T>(payload: T): { payload: T; meta: ChangeTokenMeta } {
  return { payload, meta: { changeToken: nanoid() } }
}

function markChanged(state: EditorState, token: string): void {
  state.changeToken = token
  state.isModified = true
}

function clearRemovedBpmnDefaultConnections(
  process: UnifiedProcessDefinition,
  removedConnectionIds: ReadonlySet<string>
): void {
  if (process.type !== 'BPMN' || removedConnectionIds.size === 0) return
  process.nodes.forEach((node) => {
    if (node.properties.default && removedConnectionIds.has(node.properties.default)) {
      delete node.properties.default
    }
  })
}

function removeGraphCells(
  process: UnifiedProcessDefinition,
  nodeIds: readonly string[],
  connectionIds: readonly string[] = []
): void {
  const removedNodeIds = new Set(nodeIds)
  let foundDescendant = true
  while (foundDescendant) {
    foundDescendant = false
    process.nodes.forEach((node) => {
      if (node.parentId && removedNodeIds.has(node.parentId) && !removedNodeIds.has(node.id)) {
        removedNodeIds.add(node.id)
        foundDescendant = true
      }
    })
  }
  const removedConnectionIds = new Set(connectionIds)
  process.connections.forEach((connection) => {
    if (removedNodeIds.has(connection.sourceId) || removedNodeIds.has(connection.targetId)) {
      removedConnectionIds.add(connection.id)
    }
  })
  for (let index = process.nodes.length - 1; index >= 0; index -= 1) {
    if (removedNodeIds.has(process.nodes[index].id)) process.nodes.splice(index, 1)
  }
  process.connections = process.connections.filter(
    (connection) => !removedConnectionIds.has(connection.id)
  )
  clearRemovedBpmnDefaultConnections(process, removedConnectionIds)
}

function moveConnectionWaypoints(
  connections: BaseConnection[],
  moved: ReadonlyMap<string, { x: number; y: number }>,
  updates: ConnectionGeometryUpdate[]
): boolean {
  const explicit = new Map(updates.map(({ id, waypoints }) => [id, waypoints ?? []]))
  let changed = false
  for (const edge of connections) {
    const next = explicit.get(edge.id)
    if (next) {
      const previous = edge.waypoints ?? []
      if (
        next.length !== previous.length ||
        next.some((point, index) => point.x !== previous[index].x || point.y !== previous[index].y)
      ) {
        edge.waypoints = next.length ? next.map(({ x, y }) => ({ x, y })) : undefined
        changed = true
      }
      continue
    }
    if (!edge.waypoints?.length) continue
    const from = moved.get(edge.sourceId)
    const to = moved.get(edge.targetId)
    if (from && to && from.x === to.x && from.y === to.y) {
      edge.waypoints = edge.waypoints.map((point) => ({
        x: point.x + from.x,
        y: point.y + from.y,
      }))
      changed = true
    }
  }
  return changed
}

function resetDocumentTracking(state: EditorState, requestId: string): void {
  state.documentRequestId = requestId
  state.connectionScope = requestId
  state.activeSaveRequestId = null
  state.isSaving = false
  state.isModified = false
  state.changeToken = null
  state.savedChangeToken = null
  state.conflict = null
}

export const createProcess = createAsyncThunk(
  'editor/createProcess',
  async (
    {
      type,
      name,
      definition: initialDefinition,
    }: {
      type: ProcessModelType
      name?: string
      definition?: string
    },
    { signal }
  ) => {
    const id = generateId()
    const code = generateCode()
    const definition = initialDefinition ?? (type === 'BPMN' ? DEFAULT_BPMN_XML : DEFAULT_TBBPM_XML)
    const parsedProcess = parseProcessXml(definition, type).data

    const baseName = name || `New ${type} Process`
    const processStorage = await loadProcessStorage()
    signal.throwIfAborted()
    const availableName = await processStorage.suggestAvailableProcessName(baseName, type)
    signal.throwIfAborted()
    const now = Date.now()

    const unified: UnifiedProcessDefinition = {
      ...parsedProcess,
      id,
      code,
      name: availableName,
      createdAt: now,
      updatedAt: now,
    }
    const flow: NewStoredProcess = {
      id,
      code,
      name: availableName,
      type,
      description: unified.description,
      definition: generateProcessXml(unified),
      createdAt: now,
      updatedAt: now,
    }

    const created = await processStorage.createProcess(flow)
    signal.throwIfAborted()

    return { flow: unified, revision: created.revision }
  }
)

// Clear the undo/redo stack after loadProcess so Ctrl+Z does not replay history from a previous flow.
export const loadProcess = createAsyncThunk(
  'editor/loadProcess',
  async (id: string, { signal }) => {
    const processStorage = await loadProcessStorage()
    signal.throwIfAborted()
    const flow = await processStorage.loadProcess(id)
    signal.throwIfAborted()
    if (!flow) {
      throw new Error(`Process not found: ${id}`)
    }

    const parseResult =
      flow.type === 'BPMN'
        ? parseBpmnXml(flow.definition || '')
        : parseTbbpmXml(flow.definition || '')

    if (!parseResult.success || !parseResult.data) {
      throw new Error(parseResult.error?.message || 'Failed to parse flow definition')
    }

    const unified: UnifiedProcessDefinition = {
      ...parseResult.data,
      id: flow.id,
      code: flow.code,
      name: flow.name,
      description: flow.description,
      createdAt: flow.createdAt,
      updatedAt: flow.updatedAt,
      category: flow.category,
      tags: flow.tags,
    }

    return {
      flow: unified,
      revision: flow.revision,
      warnings: parseResult.warnings ?? [],
    }
  }
)

export const loadOperateProcess = createAsyncThunk(
  'editor/loadOperateProcess',
  async (processCode: string, { signal }) => {
    const remote = await getProcessByCode(processCode, signal)
    const { flow, warnings } = mapOperateDefinitionToUnified(remote)

    return {
      flow,
      operateProcessCode: remote.code,
      revision: remote.revision,
      warnings,
    }
  }
)

// The thunk condition prevents a second save while one is already in progress.
export const saveProcess = createAsyncThunk<
  {
    id: string
    updatedAt: number
    operateRevision: string | null
    localRevision: string | null
    savedChangeToken: string | null
    documentRequestId: string | null
  },
  { createSnapshot?: boolean } | undefined,
  {
    rejectValue: {
      message: string
      documentRequestId: string | null
      conflict: ProcessConflict | null
    }
  }
>(
  'editor/saveProcess',
  async (options, { getState, rejectWithValue }) => {
    const state = getState() as EditorRootState
    const editorState = getEditorState(state)
    const currentProcess = editorState.currentProcess
    const savedChangeToken = editorState.changeToken
    const documentRequestId = editorState.documentRequestId

    try {
      if (!currentProcess) {
        throw new Error('No flow to save')
      }

      const { xml, error } = selectCurrentProcessXml(state)
      if (error) throw error

      if (editorState.operateBinding) {
        const updated = await updateOperateProcess(
          editorState.operateBinding.processCode,
          mapDesignerToOperateUpdate(currentProcess, xml, editorState.operateBinding.revision)
        )
        return {
          id: currentProcess.id,
          updatedAt: parseProcessContractTimestamp(updated.updatedAt, 'updatedAt'),
          operateRevision: updated.revision,
          localRevision: null,
          savedChangeToken,
          documentRequestId,
        }
      }

      const processStorage = await loadProcessStorage()

      // Generate the timestamp once and thread it through to avoid millisecond-level skew
      // between the stored record and the Redux state.
      const savedAt = Date.now()
      const flow: StoredProcess = {
        id: currentProcess.id,
        revision: editorState.localRevision ?? '',
        code: currentProcess.code,
        name: currentProcess.name,
        type: currentProcess.type,
        definition: xml,
        description: currentProcess.description,
        createdAt: currentProcess.createdAt || savedAt,
        updatedAt: savedAt,
        category: currentProcess.category,
        tags: currentProcess.tags,
      }

      const snapshot = options?.createSnapshot
        ? {
            id: generateId(),
            createdAt: savedAt,
          }
        : undefined
      const savedProcess = await processStorage.saveProcess(flow, snapshot)

      return {
        id: currentProcess.id,
        updatedAt: savedProcess.updatedAt,
        operateRevision: null,
        localRevision: savedProcess.revision,
        savedChangeToken,
        documentRequestId,
      }
    } catch (error) {
      return rejectWithValue({
        message: error instanceof Error ? error.message : String(error),
        documentRequestId,
        conflict: processConflict(error),
      })
    }
  },
  {
    condition: (_, { getState }) => {
      // Skip if a save is already in-flight; the ongoing thunk will settle first.
      const editor = getEditorState(getState() as EditorRootState)
      return !editor.isSaving && !editor.isLoading && !editor.conflict
    },
  }
)

/** Saves a recovery copy without replacing the document or discarding edits made while it saves. */
export const saveLocalCopy = createAsyncThunk(
  'editor/saveLocalCopy',
  async (suffix: string, { getState }) => {
    const current = getEditorState(getState() as EditorRootState).currentProcess
    if (!current) throw new Error('No flow to copy')
    const storage = await loadProcessStorage()
    const name = await storage.suggestAvailableProcessName(`${current.name}${suffix}`, current.type)
    const now = Date.now()
    const copy = {
      ...current,
      id: generateId(),
      code: generateCode(),
      name,
      createdAt: now,
      updatedAt: now,
    }
    return storage.createProcess({
      id: copy.id,
      code: copy.code,
      name,
      type: copy.type,
      definition: generateProcessXml(copy),
      createdAt: now,
      updatedAt: now,
      description: copy.description,
      category: copy.category,
      tags: copy.tags,
    })
  }
)

export const deleteProcess = createAsyncThunk<
  string,
  string,
  { rejectValue: { message: string; conflict: ProcessConflict | null } }
>(
  'editor/deleteProcess',
  async (id, { getState, rejectWithValue }) => {
    const editor = getEditorState(getState() as EditorRootState)
    try {
      if (editor.currentProcess?.id !== id) throw new Error('Draft is not the active document')
      if (editor.operateBinding) {
        await deleteOperateProcess(
          editor.operateBinding.processCode,
          editor.operateBinding.revision
        )
      } else {
        const storage = await loadProcessStorage()
        await storage.deleteProcess(id, editor.localRevision ?? '')
      }
      return id
    } catch (error) {
      return rejectWithValue({
        message: error instanceof Error ? error.message : String(error),
        conflict: processConflict(error),
      })
    }
  },
  {
    condition: (_, { getState }) => {
      const editor = getEditorState(getState() as EditorRootState)
      return !editor.isSaving && !editor.isLoading
    },
  }
)

const editorSlice = createSlice({
  name: 'editor',
  initialState,
  reducers: {
    addGraph: {
      reducer(
        state,
        action: ChangeAction<{
          nodes: BaseNode[]
          connections: BaseConnection[]
          messages: NonNullable<UnifiedProcessDefinition['messages']>
        }>
      ) {
        if (!state.currentProcess || action.payload.nodes.length === 0) return
        const { nodes, connections, messages } = action.payload
        if (state.currentProcess.type === 'BPMN' && nodes.every(isBpmnNode)) {
          state.currentProcess.nodes.push(...nodes)
          if (messages.length) {
            state.currentProcess.messages = [...(state.currentProcess.messages ?? []), ...messages]
          }
        } else if (state.currentProcess.type === 'TBBPM' && nodes.every(isTbbpmNode)) {
          state.currentProcess.nodes.push(...nodes)
        } else {
          throw new Error(`Cannot add graph to a ${state.currentProcess.type} process`)
        }
        state.currentProcess.connections.push(...connections)
        markChanged(state, action.meta.changeToken)
      },
      prepare: prepareChange,
    },
    addNode: {
      reducer(state, action: ChangeAction<TbbpmNode | BpmnNode>) {
        if (!state.currentProcess) return
        if (state.currentProcess.type === 'BPMN' && isBpmnNode(action.payload)) {
          state.currentProcess.nodes.push(action.payload)
        } else if (state.currentProcess.type === 'TBBPM' && isTbbpmNode(action.payload)) {
          state.currentProcess.nodes.push(action.payload)
        } else {
          throw new Error(
            `Cannot add ${action.payload.type} to a ${state.currentProcess.type} process`
          )
        }
        markChanged(state, action.meta.changeToken)
      },
      prepare: prepareChange,
    },

    updateNode: {
      reducer(
        state,
        action: ChangeAction<{ id: string; documentRequestId: string | null; updates: NodeUpdates }>
      ) {
        const { id, documentRequestId, updates } = action.payload
        if (!state.currentProcess || state.documentRequestId !== documentRequestId) return
        const node = state.currentProcess.nodes.find((candidate) => candidate.id === id)
        if (node) {
          // Property editors submit a field patch, never a replacement from an old render.
          // Nested semantic values (action, loop, deadline policy) remain atomic.
          const { properties, ...fields } = updates
          Object.assign(node, fields)
          if (properties !== undefined) Object.assign(node.properties, properties)
          // Commit the reference and its declaration as one history entry. Invalid
          // input stays editable on the task and never poisons the global table.
          const ref = properties?.messageRef
          const flow = state.currentProcess
          if (
            node.type === 'bpmn:ReceiveTask' &&
            flow.type === 'BPMN' &&
            typeof ref === 'string' &&
            ref &&
            !messageIdIssue(flow, ref) &&
            !flow.messages?.some((message) => message.id === ref)
          ) {
            flow.messages ??= []
            flow.messages.push({ id: ref, name: ref })
          }
          markChanged(state, action.meta.changeToken)
        }
      },
      prepare: prepareChange,
    },

    replaceContainerChildren: {
      reducer(state, action: ChangeAction<{ parentId: string; childIds: string[] }>) {
        if (!state.currentProcess) return
        const { parentId, childIds } = action.payload
        const nodesById = new Map(state.currentProcess.nodes.map((node) => [node.id, node]))
        const parent = nodesById.get(parentId)
        if (
          !parent ||
          (isBpmnNode(parent)
            ? parent.type !== 'bpmn:SubProcess'
            : !getTbbpmChildNodeTypes(parent.type))
        ) {
          return
        }
        const selected = new Set(childIds)
        // Recheck the current graph, not the property panel's potentially stale options.
        for (const childId of selected) {
          const child = nodesById.get(childId)
          if (!child || !isContainerChildCandidate(parent, child, nodesById)) return
        }
        let changed = false
        state.currentProcess.nodes.forEach((node) => {
          if (selected.has(node.id) && node.parentId !== parentId) {
            node.parentId = parentId
            changed = true
          } else if (!selected.has(node.id) && node.parentId === parentId) {
            node.parentId = parent.parentId
            changed = true
          }
        })
        if (changed) markChanged(state, action.meta.changeToken)
      },
      prepare: prepareChange,
    },

    moveNodes: {
      reducer(
        state,
        action: ChangeAction<{
          positions: NodePositionUpdate[]
          connections: ConnectionGeometryUpdate[]
        }>
      ) {
        if (!state.currentProcess) return
        const nodesById = new Map(state.currentProcess.nodes.map((node) => [node.id, node]))
        const offsets = new Map<string, { x: number; y: number }>()
        for (const { id, x, y } of action.payload.positions) {
          const node = nodesById.get(id)
          if (node) offsets.set(id, { x: x - node.position.x, y: y - node.position.y })
        }

        const moved = new Map<string, { x: number; y: number }>()
        for (const node of state.currentProcess.nodes) {
          let ancestor = nodesById.get(node.id)
          const visited = new Set<string>()
          while (ancestor && !visited.has(ancestor.id)) {
            const offset = offsets.get(ancestor.id)
            if (offset) {
              if (offset.x !== 0 || offset.y !== 0) {
                node.position = { x: node.position.x + offset.x, y: node.position.y + offset.y }
                moved.set(node.id, offset)
              }
              break
            }
            visited.add(ancestor.id)
            ancestor = ancestor.parentId ? nodesById.get(ancestor.parentId) : undefined
          }
        }
        const geometryChanged = moveConnectionWaypoints(
          state.currentProcess.connections,
          moved,
          action.payload.connections
        )
        if (moved.size || geometryChanged) markChanged(state, action.meta.changeToken)
      },
      prepare(positions: NodePositionUpdate[], connections: ConnectionGeometryUpdate[] = []) {
        return prepareChange({ positions, connections })
      },
    },

    deleteNode: {
      reducer(state, action: ChangeAction<string>) {
        if (!state.currentProcess) return
        removeGraphCells(state.currentProcess, [action.payload])
        markChanged(state, action.meta.changeToken)
      },
      prepare: prepareChange,
    },

    deleteGraph: {
      reducer(state, action: ChangeAction<{ nodeIds: string[]; connectionIds: string[] }>) {
        if (!state.currentProcess) return
        const { nodeIds, connectionIds } = action.payload
        if (nodeIds.length === 0 && connectionIds.length === 0) return
        removeGraphCells(state.currentProcess, nodeIds, connectionIds)
        markChanged(state, action.meta.changeToken)
      },
      prepare: prepareChange,
    },

    insertNodeOnConnection: {
      reducer(
        state,
        action: ChangeAction<
          ConnectionInsertion & {
            documentRequestId: string | null
            expectedChangeToken: string | null
          }
        >
      ) {
        const process = state.currentProcess
        if (
          !process ||
          state.isLoading ||
          state.documentRequestId !== action.payload.documentRequestId ||
          state.changeToken !== action.payload.expectedChangeToken
        )
          return
        const edit = planConnectionInsertion(process, action.payload)
        if (!edit) return
        const index = process.connections.findIndex((edge) => edge.id === edit.incoming.id)
        if (process.type === 'BPMN' && isBpmnNode(edit.node)) process.nodes.push(edit.node)
        else if (process.type === 'TBBPM' && isTbbpmNode(edit.node)) process.nodes.push(edit.node)
        else return
        process.connections[index] = edit.incoming
        process.connections.push(edit.outgoing)
        markChanged(state, action.meta.changeToken)
      },
      prepare: prepareChange,
    },

    addConnection: {
      reducer(state, action: ChangeAction<ProcessConnection>) {
        if (!state.currentProcess) return
        state.currentProcess.connections.push(action.payload)
        markChanged(state, action.meta.changeToken)
      },
      prepare: prepareChange,
    },

    updateConnection: {
      reducer(
        state,
        action: ChangeAction<{
          id: string
          updates: ConnectionUpdates
          expectedScope?: string | null
        }>
      ) {
        if (!state.currentProcess) return
        if (
          action.payload.expectedScope !== undefined &&
          action.payload.expectedScope !== state.connectionScope
        )
          return
        const { id, updates } = action.payload
        const connection = state.currentProcess.connections.find((candidate) => candidate.id === id)
        if (connection) {
          const previousSourceId = connection.sourceId
          Object.assign(connection, updates)
          if (state.currentProcess.type === 'BPMN' && previousSourceId !== connection.sourceId) {
            const previousSource = state.currentProcess.nodes.find(
              (node) => node.id === previousSourceId
            )
            if (previousSource?.properties.default === id) {
              delete previousSource.properties.default
            }
          }
          markChanged(state, action.meta.changeToken)
        }
      },
      prepare: prepareChange,
    },

    moveExclusiveCondition: {
      reducer(state, action: ChangeAction<{ connectionId: string; offset: -1 | 1 }>) {
        const process = state.currentProcess
        if (!process) return
        const { connectionId, offset } = action.payload
        const edges = process.connections
        const index = edges.findIndex((edge) => edge.id === connectionId)
        if (index < 0) return
        const conditions = exclusiveConditionIds(process, edges[index].sourceId)
        const position = conditions.indexOf(connectionId)
        if (position < 0) return
        const neighbor = conditions[position + offset]
        if (!neighbor) return
        const other = edges.findIndex((edge) => edge.id === neighbor)
        ;[edges[index], edges[other]] = [edges[other], edges[index]]
        markChanged(state, action.meta.changeToken)
      },
      prepare: prepareChange,
    },

    setBpmnDefaultConnection: {
      reducer(
        state,
        action: ChangeAction<{
          nodeId: string
          connectionId: string | undefined
          expectedScope?: string | null
        }>
      ) {
        if (state.currentProcess?.type !== 'BPMN') return
        if (
          action.payload.expectedScope !== undefined &&
          action.payload.expectedScope !== state.connectionScope
        )
          return
        const { nodeId, connectionId } = action.payload
        const node = state.currentProcess.nodes.find((candidate) => candidate.id === nodeId)
        if (
          !node ||
          (node.type !== 'bpmn:ExclusiveGateway' && node.type !== 'bpmn:InclusiveGateway')
        ) {
          return
        }
        if (connectionId) {
          const connection = state.currentProcess.connections.find(
            (candidate) => candidate.id === connectionId && candidate.sourceId === nodeId
          )
          if (!connection) return
          if (node.properties.default === connectionId && connection.condition === undefined) return
          connection.condition = undefined
          node.properties.default = connectionId
        } else {
          if (node.properties.default === undefined) return
          delete node.properties.default
        }
        markChanged(state, action.meta.changeToken)
      },
      prepare: prepareChange,
    },

    deleteConnection: {
      reducer(state, action: ChangeAction<string>) {
        if (!state.currentProcess) return
        state.currentProcess.connections = state.currentProcess.connections.filter(
          (c) => c.id !== action.payload
        )
        clearRemovedBpmnDefaultConnections(state.currentProcess, new Set([action.payload]))
        markChanged(state, action.meta.changeToken)
      },
      prepare: prepareChange,
    },

    updateProcessInfo: {
      reducer(state, action: ChangeAction<ProcessInfoUpdates>) {
        if (state.currentProcess) {
          // Use Object.assign for precise Immer tracking instead of spread-replace.
          // A spread creates a new currentProcess object on every call — even renaming one
          // field invalidates all selectCurrentProcess-derived selectors. Object.assign
          // lets Immer track only the touched keys, so unchanged selectors stay stable.
          Object.assign(state.currentProcess, action.payload)
          markChanged(state, action.meta.changeToken)
        }
      },
      prepare: prepareChange,
    },

    replaceImportedProcess: {
      reducer(
        state,
        action: ChangeAction<{
          documentRequestId: string | null
          parsedProcess: UnifiedProcessDefinition
          preferXmlName?: boolean
          updatedAt: number
          warnings: ParseWarning[]
        }>
      ) {
        if (!state.currentProcess || state.documentRequestId !== action.payload.documentRequestId) {
          return
        }
        if (state.currentProcess.type !== action.payload.parsedProcess.type) {
          throw new Error(
            `Cannot import ${action.payload.parsedProcess.type} XML into a ${state.currentProcess.type} process`
          )
        }
        state.connectionScope = action.meta.changeToken
        state.currentProcess = mergeImportedProcess({
          currentProcess: state.currentProcess,
          parsedProcess: action.payload.parsedProcess,
          preferXmlName: action.payload.preferXmlName,
          updatedAt: action.payload.updatedAt,
        })
        state.warnings = action.payload.warnings
        state.error = null
        markChanged(state, action.meta.changeToken)
      },
      prepare({ xml, type, documentRequestId, preferXmlName }: ReplaceImportedProcessInput) {
        const parsed = parseProcessXml(xml, type)
        return {
          payload: {
            documentRequestId,
            parsedProcess: parsed.data,
            preferXmlName,
            updatedAt: Date.now(),
            warnings: parsed.warnings,
          },
          meta: { changeToken: nanoid() },
        }
      },
    },

    setProcessConflict(
      state,
      action: PayloadAction<{ documentRequestId: string | null; conflict: ProcessConflict }>
    ) {
      if (state.documentRequestId === action.payload.documentRequestId)
        state.conflict = action.payload.conflict
    },

    clearWarnings(state) {
      state.warnings = []
    },
  },
  extraReducers: (builder) => {
    builder.addCase(createProcess.pending, (state, action) => {
      state.isLoading = true
      state.error = null
      state.activeContentRequestId = action.meta.requestId
    })
    builder.addCase(createProcess.fulfilled, (state, action) => {
      if (state.activeContentRequestId !== action.meta.requestId) return
      state.activeContentRequestId = null
      state.isLoading = false
      state.currentProcess = action.payload.flow
      state.localRevision = action.payload.revision
      resetDocumentTracking(state, action.meta.requestId)
      state.warnings = []
      state.operateBinding = null
    })
    builder.addCase(createProcess.rejected, (state, action) => {
      if (state.activeContentRequestId !== action.meta.requestId) return
      state.activeContentRequestId = null
      state.isLoading = false
      state.error = action.error.message || 'Failed to create flow'
    })

    builder.addCase(loadProcess.pending, (state, action) => {
      state.isLoading = true
      state.error = null
      state.activeContentRequestId = action.meta.requestId
    })
    builder.addCase(loadProcess.fulfilled, (state, action) => {
      if (state.activeContentRequestId !== action.meta.requestId) return
      state.isLoading = false
      state.activeContentRequestId = null
      state.currentProcess = action.payload.flow
      state.localRevision = action.payload.revision
      state.warnings = action.payload.warnings
      state.operateBinding = null
      resetDocumentTracking(state, action.meta.requestId)
    })
    builder.addCase(loadProcess.rejected, (state, action) => {
      if (state.activeContentRequestId !== action.meta.requestId) return
      state.isLoading = false
      state.activeContentRequestId = null
      state.error = action.error.message || 'Failed to load flow'
    })

    builder.addCase(saveProcess.pending, (state, action) => {
      state.isSaving = true
      state.activeSaveRequestId = action.meta.requestId
      state.error = null
    })
    builder.addCase(saveProcess.fulfilled, (state, action) => {
      if (state.documentRequestId !== action.payload.documentRequestId) return
      state.isSaving = false
      state.activeSaveRequestId = null
      // Only clear isModified when the saved flow is still the active flow.
      if (state.currentProcess && state.currentProcess.id === action.payload.id) {
        state.currentProcess.updatedAt = action.payload.updatedAt
        if (state.operateBinding && action.payload.operateRevision !== null) {
          state.operateBinding.revision = action.payload.operateRevision
        }
        state.localRevision = action.payload.localRevision
        state.conflict = null
        state.isModified = state.changeToken !== action.payload.savedChangeToken
        state.savedChangeToken = action.payload.savedChangeToken
      }
    })
    builder.addCase(saveProcess.rejected, (state, action) => {
      if (action.payload) {
        if (state.documentRequestId !== action.payload.documentRequestId) return
      } else if (state.activeSaveRequestId !== action.meta.requestId) {
        return
      }
      state.isSaving = false
      state.activeSaveRequestId = null
      state.error = action.payload?.message || action.error.message || 'Failed to save flow'
      state.conflict = action.payload?.conflict ?? null
    })

    builder.addCase(deleteProcess.pending, (state, action) => {
      // Show loading state while delete is in progress; prevents double-delete race.
      state.isLoading = true
      state.error = null
      state.activeContentRequestId = action.meta.requestId
    })
    builder.addCase(deleteProcess.fulfilled, (state, action) => {
      if (state.activeContentRequestId !== action.meta.requestId) return
      state.activeContentRequestId = null
      state.isLoading = false
      state.currentProcess = null
      state.localRevision = null
      resetDocumentTracking(state, action.meta.requestId)
      state.operateBinding = null
    })
    // Surface deleteProcess rejection in Redux state so the UI can show an error.
    builder.addCase(deleteProcess.rejected, (state, action) => {
      if (state.activeContentRequestId !== action.meta.requestId) return
      state.activeContentRequestId = null
      state.isLoading = false
      state.error = action.payload?.message || action.error.message || 'Failed to delete flow'
      state.conflict = action.payload?.conflict ?? null
    })

    builder.addCase(loadOperateProcess.pending, (state, action) => {
      state.isLoading = true
      state.error = null
      state.activeContentRequestId = action.meta.requestId
    })
    builder.addCase(loadOperateProcess.fulfilled, (state, action) => {
      if (state.activeContentRequestId !== action.meta.requestId) return
      state.isLoading = false
      state.activeContentRequestId = null
      state.currentProcess = action.payload.flow
      state.warnings = action.payload.warnings
      state.localRevision = null
      state.operateBinding = {
        processCode: action.payload.operateProcessCode,
        revision: action.payload.revision,
      }
      resetDocumentTracking(state, action.meta.requestId)
    })
    builder.addCase(loadOperateProcess.rejected, (state, action) => {
      if (state.activeContentRequestId !== action.meta.requestId) return
      state.isLoading = false
      state.activeContentRequestId = null
      state.error = action.error.message || 'Failed to load operate flow'
    })
  },
})

export const {
  addGraph,
  addNode,
  updateNode,
  replaceContainerChildren,
  moveNodes,
  deleteNode,
  deleteGraph,
  addConnection,
  insertNodeOnConnection,
  updateConnection,
  moveExclusiveCondition,
  setBpmnDefaultConnection,
  deleteConnection,
  updateProcessInfo,
  replaceImportedProcess,
  clearWarnings,
  setProcessConflict,
} = editorSlice.actions

export default editorSlice.reducer

const getEditorState = (state: EditorRootState): EditorState => state.editor.present

export const selectCurrentProcess = (state: EditorRootState) => getEditorState(state).currentProcess

// The immutable editor snapshot is the authority for visual preview and persistence.
// Keep only its latest derived representation, rather than retaining XML for every undo entry.
export const serializeEditorProcess = lruMemoize(
  (flow: UnifiedProcessDefinition | null): { xml: string; error: Error | null } => {
    if (!flow) return { xml: '', error: null }
    try {
      return { xml: generateProcessXml(flow), error: null }
    } catch (error) {
      return { xml: '', error: toError(error) }
    }
  }
)

export const selectCurrentProcessXml = (state: EditorRootState) =>
  serializeEditorProcess(selectCurrentProcess(state))

// createSelector stabilises empty-state fallbacks ([] and {}) to prevent unnecessary re-renders.
export const selectNodes = createSelector([selectCurrentProcess], (flow) => flow?.nodes ?? [])
export const selectBpmnNodes = createSelector([selectCurrentProcess], (flow): BpmnNode[] =>
  flow?.type === 'BPMN' ? flow.nodes : []
)
export const selectBpmnConnections = createSelector(
  [selectCurrentProcess],
  (flow): BpmnConnection[] => (flow?.type === 'BPMN' ? flow.connections : [])
)
export const selectTbbpmNodes = createSelector([selectCurrentProcess], (flow): TbbpmNode[] =>
  flow?.type === 'TBBPM' ? flow.nodes : []
)
export const selectTbbpmConnections = createSelector(
  [selectCurrentProcess],
  (flow): TbbpmConnection[] => (flow?.type === 'TBBPM' ? flow.connections : [])
)
export const selectIsModified = (state: EditorRootState) => getEditorState(state).isModified
export const selectIsSaving = (state: EditorRootState) => getEditorState(state).isSaving
export const selectWarnings = (state: EditorRootState) => getEditorState(state).warnings
export const selectOperateBinding = (state: EditorRootState) => getEditorState(state).operateBinding

export const selectCanUndo = (state: EditorRootState) =>
  state.editor.past && state.editor.past.length > 0
export const selectCanRedo = (state: EditorRootState) =>
  state.editor.future && state.editor.future.length > 0
