import type { Graph } from '@antv/x6'
import { App } from 'antd'
import { useCallback, useEffect, useRef } from 'react'
import { useTranslation } from 'react-i18next'
import { useStore } from 'react-redux'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import type { RootState } from '@/app/store'
import { generateId } from '@/authoring/designer/identifiers'
import { toError } from '@/shared/errors'
import { logger } from '@/shared/logging/logger'
import { BPMN_NODE_SIZES } from '@/shared/processes/types/bpmnNodeTypes'
import type { BaseNode, UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { findEnclosingTbbpmLoop, TBBPM_NODE_SIZES } from '@/shared/processes/types/tbbpm'
import { isBpmnNode, isNodeCopyable, isTbbpmNode } from '@/shared/processes/types/typeGuards'

import { readGraphViewport } from '../canvas/graphViewport'
import { buildScopeIndex, scopeForNode } from '../canvas/scopeNavigation'
import { addGraph, selectCurrentProcess } from '../store/editorSlice'
import { selectNode } from '../store/uiSlice'

import { type ClipboardData, isClipboardDataFresh } from './clipboardData'
import {
  clearDesignerClipboard,
  readDesignerClipboard,
  writeDesignerClipboard,
} from './clipboardStorage'

const PASTE_OFFSET = 50

type ClipboardSelection =
  { status: 'empty' } | { status: 'protected' } | { status: 'ready'; data: ClipboardData }

function isDesignerNodeCopyable(node: BaseNode): boolean {
  if (isTbbpmNode(node)) return isNodeCopyable(node)
  if (isBpmnNode(node)) {
    return node.type !== 'bpmn:StartEvent' && node.type !== 'bpmn:EndEvent'
  }
  return false
}

function collectClipboardSelection(
  currentProcess: UnifiedProcessDefinition,
  nodeIds: string[]
): ClipboardSelection {
  const selectedIds = new Set(nodeIds)
  const nodesToCopy = currentProcess.nodes.filter((node) => selectedIds.has(node.id))
  if (nodesToCopy.length === 0) return { status: 'empty' }

  const validNodes = nodesToCopy.filter(isDesignerNodeCopyable)
  if (validNodes.length === 0) return { status: 'protected' }

  const copiedIds = new Set(validNodes.map((node) => node.id))
  const children = new Map<string, string[]>()
  for (const node of currentProcess.nodes) {
    if (!node.parentId) continue
    const ids = children.get(node.parentId) ?? []
    ids.push(node.id)
    children.set(node.parentId, ids)
  }
  // Iterative traversal also handles deeply nested, child-first imported definitions.
  for (const id of copiedIds) {
    for (const childId of children.get(id) ?? []) copiedIds.add(childId)
  }
  const nodes = currentProcess.nodes
    .filter((node) => copiedIds.has(node.id))
    .map((node) => ({
      ...node,
      parentId: node.parentId && copiedIds.has(node.parentId) ? node.parentId : undefined,
    }))
  const messageIds = new Set(
    nodes.map((node) => (isBpmnNode(node) ? node.properties.messageRef : undefined))
  )
  return {
    status: 'ready',
    data: {
      modelType: currentProcess.type,
      nodes,
      connections: currentProcess.connections.filter(
        (edge) => copiedIds.has(edge.sourceId) && copiedIds.has(edge.targetId)
      ),
      messages: (currentProcess.messages ?? []).filter((message) => messageIds.has(message.id)),
      timestamp: Date.now(),
    },
  }
}

type Translation = { x: number; y: number }

function nodeSize(node: BaseNode) {
  if (node.size) return node.size
  if (isTbbpmNode(node)) return TBBPM_NODE_SIZES[node.type]
  if (isBpmnNode(node)) return BPMN_NODE_SIZES[node.type]
  return { width: 100, height: 80 }
}

function pasteOffset(nodes: BaseNode[], existing: BaseNode[], anchor?: Translation): Translation {
  const occupied = new Set(existing.map(({ position: { x, y } }) => JSON.stringify([x, y])))
  // Test every origin, including nested children, without relaying out the copied graph.
  const base = anchor ?? { x: 0, y: 0 }
  for (let step = anchor ? 0 : 1; step <= 20; step++) {
    const offset = { x: base.x + step * PASTE_OFFSET, y: base.y + step * PASTE_OFFSET }
    if (
      !nodes.some(({ position: { x, y } }) =>
        occupied.has(JSON.stringify([x + offset.x, y + offset.y]))
      )
    )
      return offset
  }
  const right = existing.reduce(
    (max, node) => Math.max(max, node.position.x + nodeSize(node).width),
    0
  )
  const left = nodes.reduce((min, node) => Math.min(min, node.position.x), right)
  const x = right - left + PASTE_OFFSET
  return { x, y: anchor?.y ?? x }
}

function planPasteOffset(
  nodes: BaseNode[],
  existing: BaseNode[],
  canvas: Graph | null,
  scope?: BaseNode
): Translation {
  const ordinary = pasteOffset(nodes, existing)
  const first = nodes.find((node) => !node.parentId)
  if (!first) return ordinary
  const size = nodeSize(first)
  const center = { x: first.position.x + size.width / 2, y: first.position.y + size.height / 2 }
  const viewport = canvas && readGraphViewport(canvas)
  if (canvas && viewport) {
    const area = canvas.getGraphArea()
    const x = center.x + ordinary.x
    const y = center.y + ordinary.y
    const visible =
      x >= area.x && x <= area.x + area.width && y >= area.y && y <= area.y + area.height
    if (scope || !visible) {
      return pasteOffset(nodes, existing, {
        x: Math.round(viewport.centerX - center.x),
        y: Math.round(viewport.centerY - center.y),
      })
    }
  }
  if (scope) {
    return pasteOffset(nodes, existing, {
      x: scope.position.x + PASTE_OFFSET - first.position.x,
      y: scope.position.y + nodeSize(scope).height + PASTE_OFFSET - first.position.y,
    })
  }
  return ordinary
}

function cloneClipboardGraph(
  clipboardData: ClipboardData,
  pasteSuffix: string,
  existing: BaseNode[],
  rootParents?: ReadonlyMap<string, string | undefined>,
  translation?: Translation
) {
  const offset = translation ?? pasteOffset(clipboardData.nodes, existing)
  const nodeIds = new Map(clipboardData.nodes.map((node) => [node.id, generateId()]))
  const connectionIds = new Map(clipboardData.connections.map((edge) => [edge.id, generateId()]))
  const messageIds = new Map(clipboardData.messages.map((message) => [message.id, generateId()]))
  const nodes = clipboardData.nodes.map((node) => {
    const cloned: BaseNode = {
      ...node,
      id: nodeIds.get(node.id)!,
      parentId: node.parentId ? nodeIds.get(node.parentId) : rootParents?.get(node.id),
      name: node.name ? `${node.name}${pasteSuffix}` : node.name,
      position: {
        x: node.position.x + offset.x,
        y: node.position.y + offset.y,
      },
      properties: structuredClone(node.properties),
    }
    if (isBpmnNode(cloned)) {
      const loop = cloned.properties.loopCharacteristics
      if (loop && typeof loop.id === 'string' && loop.id) loop.id = generateId()
      if (typeof cloned.properties.default === 'string' && cloned.properties.default)
        cloned.properties.default = connectionIds.get(cloned.properties.default)
      if (cloned.properties.messageRef) {
        cloned.properties.messageRef =
          messageIds.get(cloned.properties.messageRef) ?? cloned.properties.messageRef
      }
    }
    return cloned
  })
  return {
    nodes,
    connections: clipboardData.connections.map((edge) => ({
      ...edge,
      id: connectionIds.get(edge.id)!,
      sourceId: nodeIds.get(edge.sourceId)!,
      targetId: nodeIds.get(edge.targetId)!,
      waypoints: edge.waypoints?.map((point) => ({
        x: point.x + offset.x,
        y: point.y + offset.y,
      })),
    })),
    messages: clipboardData.messages.map((message) => ({
      ...message,
      id: messageIds.get(message.id)!,
    })),
  }
}

function placementIssue(
  graph: ReturnType<typeof cloneClipboardGraph>,
  current: UnifiedProcessDefinition
): 'designer.clipboard.loopScopeRequired' | 'designer.clipboard.pasteFailed' | undefined {
  // A portable selection may have depended on an enclosing loop that was not copied.
  // Other invalid draft properties remain editable and are diagnosed by validation.
  const controls = graph.nodes
    .filter(isTbbpmNode)
    .filter((node) => node.type === 'break' || node.type === 'continue')
  if (controls.length) {
    const allNodes = new Map(
      [...current.nodes, ...graph.nodes].filter(isTbbpmNode).map((node) => [node.id, node])
    )
    if (controls.some((node) => !findEnclosingTbbpmLoop(node, allNodes))) {
      return 'designer.clipboard.loopScopeRequired'
    }
  }
  if (
    graph.nodes.some(
      ({ position }) => !Number.isFinite(position.x) || !Number.isFinite(position.y)
    ) ||
    graph.connections.some((edge) =>
      edge.waypoints?.some(({ x, y }) => !Number.isFinite(x) || !Number.isFinite(y))
    )
  )
    return 'designer.clipboard.pasteFailed'
  return undefined
}

interface InsertedSelection {
  canvas: Graph
  documentRequestId: string | null
  nodeIds: string[]
}

function useInsertedSelection(
  canvas: Graph | null,
  currentProcess: UnifiedProcessDefinition | null
) {
  const dispatch = useAppDispatch()
  const store = useStore<RootState>()
  const pending = useRef<InsertedSelection | null>(null)

  // Child canvas effects reconcile inserted cells before this parent effect selects the group.
  useEffect(() => {
    const request = pending.current
    pending.current = null
    if (!request || request.canvas !== canvas) return
    const state = store.getState()
    if (
      state.editor.present.isLoading ||
      state.editor.present.documentRequestId !== request.documentRequestId ||
      selectCurrentProcess(state) !== currentProcess ||
      state.ui.selectedNodeId !== request.nodeIds[0]
    )
      return
    const currentIds = new Set(currentProcess?.nodes.map((node) => node.id))
    if (!request.nodeIds.every((id) => currentIds.has(id))) return
    const cells = request.nodeIds.map((id) => request.canvas.getCellById(id))
    if (cells.every((cell) => cell?.isNode())) request.canvas.resetSelection(cells)
  }, [canvas, currentProcess, store])

  return useCallback(
    (nodes: BaseNode[]) => {
      const copiedIds = new Set(nodes.map((node) => node.id))
      const roots = nodes.filter((node) => !node.parentId || !copiedIds.has(node.parentId))
      const first = roots[0]
      pending.current =
        canvas && roots.length > 1
          ? {
              canvas,
              documentRequestId: store.getState().editor.present.documentRequestId,
              nodeIds: roots.map((node) => node.id),
            }
          : null
      if (first) dispatch(selectNode(first.id))
    },
    [canvas, dispatch, store]
  )
}

export function useClipboard(canvas: Graph | null = null) {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const currentProcess = useAppSelector(selectCurrentProcess)
  const store = useStore<RootState>()
  const selectInsertedNodes = useInsertedSelection(canvas, currentProcess)
  const insertCopies = useCallback(
    (
      data: ClipboardData,
      rootParents?: ReadonlyMap<string, string | undefined>,
      scopeId?: string
    ) => {
      // Consecutive paste commands may run before React has rendered the first copy.
      const state = store.getState()
      const current = selectCurrentProcess(state)
      if (!current || state.editor.present.isLoading || current.type !== data.modelType) return
      const scope = scopeId ? current.nodes.find((node) => node.id === scopeId) : undefined
      if (
        scopeId &&
        (!scope || scopeForNode(buildScopeIndex(current.nodes), scopeId) !== scopeId)
      ) {
        message.warning(t('designer.clipboard.scopeUnavailable'))
        return
      }
      const parents = scope
        ? new Map(data.nodes.filter((node) => !node.parentId).map((node) => [node.id, scope.id]))
        : rootParents
      const graph = cloneClipboardGraph(
        data,
        t('designer.clipboard.pasteSuffix'),
        current.nodes,
        parents,
        rootParents ? undefined : planPasteOffset(data.nodes, current.nodes, canvas, scope)
      )
      const issue = placementIssue(graph, current)
      if (issue) {
        message.warning(t(issue))
        return
      }
      dispatch(addGraph(graph))
      selectInsertedNodes(graph.nodes)
      message.success(t('designer.clipboard.pasted', { count: graph.nodes.length }))
    },
    [canvas, dispatch, message, selectInsertedNodes, store, t]
  )

  const copyNodes = useCallback(
    (nodeIds: string[]) => {
      const state = store.getState()
      const current = selectCurrentProcess(state)
      if (!current || state.editor.present.isLoading) {
        message.warning(t('designer.clipboard.nothingToCopy'))
        return
      }

      const selection = collectClipboardSelection(current, nodeIds)
      if (selection.status === 'empty') {
        message.warning(t('designer.clipboard.selectNodeFirst'))
        return
      }
      if (selection.status === 'protected') {
        message.warning(t('designer.clipboard.cannotCopyStartEnd'))
        return
      }

      try {
        writeDesignerClipboard(selection.data)
        message.success(t('designer.clipboard.copied', { count: selection.data.nodes.length }))
      } catch (error) {
        message.error(t('designer.clipboard.copyFailed'))
        logger.error('Copy nodes failed:', {}, toError(error))
      }
    },
    [message, store, t]
  )

  const pasteTo = useCallback(
    (scopeId?: string) => {
      const state = store.getState()
      const current = selectCurrentProcess(state)
      if (!current || state.editor.present.isLoading) {
        message.warning(t('designer.clipboard.openProcessFirst'))
        return
      }

      const clipboardData = readDesignerClipboard()
      if (!clipboardData) {
        message.warning(t('designer.clipboard.empty'))
        return
      }

      try {
        if (!isClipboardDataFresh(clipboardData)) {
          message.warning(t('designer.clipboard.expired'))
          clearDesignerClipboard()
          return
        }

        if (clipboardData.modelType !== current.type) {
          message.warning(t('designer.clipboard.pasteFailed'))
          return
        }
        insertCopies(clipboardData, undefined, scopeId)
      } catch (error) {
        message.error(t('designer.clipboard.pasteFailed'))
        logger.error('Paste nodes failed:', {}, toError(error))
      }
    },
    [insertCopies, message, store, t]
  )
  const pasteNodes = useCallback(() => pasteTo(), [pasteTo])
  const pasteIntoScope = useCallback((scopeId: string) => pasteTo(scopeId), [pasteTo])

  const duplicateNodes = useCallback(
    (nodeIds: string[]) => {
      const current = selectCurrentProcess(store.getState())
      if (!current) return
      const selection = collectClipboardSelection(current, nodeIds)
      if (selection.status === 'empty') {
        message.warning(t('designer.clipboard.selectNodeFirst'))
        return
      }
      if (selection.status === 'protected') {
        message.warning(t('designer.clipboard.cannotCopyStartEnd'))
        return
      }
      // Duplicates stay beside their originals; portable clipboard data stays self-contained.
      const rootParents = new Map(current.nodes.map((node) => [node.id, node.parentId]))
      insertCopies(selection.data, rootParents)
    },
    [insertCopies, message, store, t]
  )

  return {
    copyNodes,
    duplicateNodes,
    pasteNodes,
    pasteIntoScope,
  }
}
