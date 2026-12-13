import { describe, expect, it } from 'vitest'

import { store } from '@/app/store'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { recordDocumentViewport } from '../documentPresentation'
import { dismissDocumentSession } from '../documentSessions'
import {
  addConnection,
  addNode,
  deleteConnection,
  deleteGraph,
  deleteNode,
  loadProcess,
  loadOperateProcess,
  replaceImportedProcess,
  updateProcessInfo,
} from '../editorSlice'
import {
  openRightPanelTab,
  selectEdge,
  selectNode,
  setExplorerView,
  setSidePanelsCollapsed,
  switchView,
  togglePanel,
} from '../uiSlice'

let serial = 0
function load(id: string, revision: string, remote = false, withNode = true) {
  const request = 'view-request-' + ++serial
  const flow: UnifiedProcessDefinition = {
    id,
    code: id,
    name: id,
    type: 'TBBPM',
    nodes: withNode
      ? [
          {
            id: 'task',
            type: 'scriptTask',
            name: 'Task',
            position: { x: 80, y: 100 },
            properties: {},
          },
        ]
      : [],
    connections: [],
  }
  if (remote) {
    store.dispatch(loadOperateProcess.pending(request, id))
    store.dispatch(
      loadOperateProcess.fulfilled(
        { flow, operateProcessCode: id, revision, warnings: [] },
        request,
        id
      )
    )
  } else {
    store.dispatch(loadProcess.pending(request, id))
    store.dispatch(loadProcess.fulfilled({ flow, revision, warnings: [] }, request, id))
  }
  return request
}

function loadConnectedGraph(id: string) {
  const request = load(id, 'r1')
  store.dispatch(
    addNode({
      id: 'end',
      type: 'end',
      name: 'End',
      position: { x: 300, y: 100 },
      properties: {},
    })
  )
  store.dispatch(addConnection({ id: 'edge', sourceId: 'task', targetId: 'end' }))
  return request
}

const cameraA = { scale: 1.7, centerX: 123, centerY: 456 }
const cameraB = { scale: 0.8, centerX: 789, centerY: 101 }

describe('revision-scoped document presentation', () => {
  it('restores each saved document independently without changing the definition or revision', () => {
    const a = load('presentation-a', 'a1')
    store.dispatch(selectNode('task'))
    store.dispatch(setExplorerView('outline'))
    store.dispatch(setSidePanelsCollapsed({ left: false, right: true }))
    store.dispatch(switchView('split'))
    store.dispatch(recordDocumentViewport({ documentRequestId: a, viewport: cameraA }))
    const b = load('presentation-b', 'b1')
    expect(store.getState().ui).toMatchObject({
      selectedNodeId: null,
      viewMode: 'visual',
      explorerView: 'nodes',
      documentViewport: null,
    })
    store.dispatch(recordDocumentViewport({ documentRequestId: b, viewport: cameraB }))
    const loaded = load('presentation-a', 'a1')
    expect(store.getState().ui).toMatchObject({
      selectedNodeId: 'task',
      rightPanelTab: 'properties',
      rightPanelCollapsed: true,
      viewMode: 'split',
      explorerView: 'outline',
      documentViewport: cameraA,
    })
    expect(store.getState().editor.present).toMatchObject({
      documentRequestId: loaded,
      localRevision: 'a1',
      isModified: false,
    })
    expect(store.getState().editor.past).toHaveLength(0)
    load('presentation-b', 'b1')
    expect(store.getState().ui.documentViewport).toEqual(cameraB)
  })

  it.each([0.01, 0.035, 4])(
    'restores a document camera at scale %s without changing content or history',
    (scale) => {
      const id = 'presentation-scale-' + scale
      const request = load(id, 'r1')
      const viewport = { scale, centerX: 14_850, centerY: 920 }
      store.dispatch(recordDocumentViewport({ documentRequestId: request, viewport }))
      expect(store.getState().ui.documentViewport).toEqual(viewport)

      load(id + '-other', 'r1')
      load(id, 'r1')

      expect(store.getState().ui.documentViewport).toEqual(viewport)
      expect(store.getState().editor.present.isModified).toBe(false)
      expect(store.getState().editor.past).toHaveLength(0)
    }
  )

  it('keeps the last valid camera when a viewport is outside the supported range', () => {
    const request = load('presentation-invalid-scale', 'r1')
    store.dispatch(recordDocumentViewport({ documentRequestId: request, viewport: cameraA }))
    const invalid = [
      ...[0, -1, 0.009, 4.001, Number.NaN, Number.POSITIVE_INFINITY].map((scale) => ({
        ...cameraA,
        scale,
      })),
      { ...cameraA, centerX: Number.NaN },
      { ...cameraA, centerY: Number.POSITIVE_INFINITY },
    ]
    for (const viewport of invalid) {
      store.dispatch(recordDocumentViewport({ documentRequestId: request, viewport }))
      expect(store.getState().ui.documentViewport).toEqual(cameraA)
    }
    expect(store.getState().editor.present.isModified).toBe(false)
    expect(store.getState().editor.past).toHaveLength(0)
  })

  it('does not restore stale revisions, dirty documents, or discarded debug state', () => {
    const a = load('presentation-c', 'c1')
    store.dispatch(recordDocumentViewport({ documentRequestId: a, viewport: cameraA }))
    store.dispatch(openRightPanelTab({ tab: 'debug', collapseLeft: false }))
    store.dispatch(togglePanel('showSearch'))
    load('presentation-d', 'd1')
    load('presentation-c', 'c2')
    expect(store.getState().ui).toMatchObject({
      documentViewport: null,
      rightPanelTab: 'none',
      showSearch: false,
    })
    const id = store.getState().editor.present.documentRequestId!
    store.dispatch(recordDocumentViewport({ documentRequestId: id, viewport: cameraA }))
    store.dispatch(updateProcessInfo({ name: 'unsaved change' }))
    load('presentation-d', 'd1')
    load('presentation-c', 'c2')
    expect(store.getState().ui.documentViewport).toBeNull()
  })

  it('rejects late camera events and isolates local and server documents with the same id', () => {
    const a = load('presentation-shared', 'same')
    store.dispatch(recordDocumentViewport({ documentRequestId: a, viewport: cameraA }))
    const remote = load('presentation-shared', 'same', true)
    store.dispatch(recordDocumentViewport({ documentRequestId: a, viewport: cameraB }))
    expect(store.getState().ui.documentViewport).toBeNull()
    store.dispatch(
      recordDocumentViewport({
        documentRequestId: remote,
        viewport: { ...cameraA, scale: Number.NaN },
      })
    )
    expect(store.getState().ui.documentViewport).toBeNull()
    store.dispatch(recordDocumentViewport({ documentRequestId: remote, viewport: cameraB }))
    load('presentation-shared', 'same')
    expect(store.getState().ui.documentViewport).toEqual(cameraA)
    load('presentation-shared', 'same', true)
    expect(store.getState().ui.documentViewport).toEqual(cameraB)
  })

  it('dismisses the presentation together with its session and validates selected elements', () => {
    const a = load('presentation-close', 'x1')
    store.dispatch(recordDocumentViewport({ documentRequestId: a, viewport: cameraA }))
    store.dispatch(selectNode('missing'))
    load('presentation-other', 'y1')
    load('presentation-close', 'x1')
    expect(store.getState().ui.selectedNodeId).toBeNull()
    expect(store.getState().ui.rightPanelTab).toBe('none')
    load('presentation-other', 'y1')
    const saved = store
      .getState()
      .editor.sessions.find((entry) => entry.id === 'presentation-close')!
    store.dispatch(dismissDocumentSession(saved.key))
    load('presentation-close', 'x1')
    expect(store.getState().ui.documentViewport).toBeNull()
  })

  it.each(['node', 'edge', 'graph'] as const)(
    'clears the removed selection after direct %s deletion',
    (kind) => {
      const request = loadConnectedGraph('presentation-delete-' + kind)
      store.dispatch(kind === 'node' ? selectNode('task') : selectEdge('edge'))

      if (kind === 'node') store.dispatch(deleteNode('task'))
      else if (kind === 'edge') store.dispatch(deleteConnection('edge'))
      else store.dispatch(deleteGraph({ nodeIds: ['task'], connectionIds: [] }))

      expect(store.getState().ui).toMatchObject({
        selectedNodeId: null,
        selectedEdgeId: null,
        rightPanelTab: 'none',
      })
      expect(store.getState().editor.present.documentRequestId).toBe(request)
    }
  )

  it.each(['node', 'edge'] as const)(
    'clears a removed %s selection when applying XML without resetting the document presentation',
    (kind) => {
      const request = loadConnectedGraph('presentation-xml-' + kind)
      store.dispatch(kind === 'node' ? selectNode('task') : selectEdge('edge'))
      store.dispatch(recordDocumentViewport({ documentRequestId: request, viewport: cameraA }))
      store.dispatch(switchView('split'))

      store.dispatch(
        replaceImportedProcess({
          xml: '<bpm code="replaced" name="Replaced"/>',
          type: 'TBBPM',
          documentRequestId: request,
        })
      )

      expect(store.getState().ui).toMatchObject({
        selectedNodeId: null,
        selectedEdgeId: null,
        rightPanelTab: 'none',
        documentViewport: cameraA,
        viewMode: 'split',
      })
      expect(store.getState().editor.present).toMatchObject({
        documentRequestId: request,
        currentProcess: { nodes: [], connections: [] },
      })
    }
  )

  it('retains existing node and edge selections when other content changes', () => {
    loadConnectedGraph('presentation-retained-selection')
    store.dispatch(selectNode('task'))
    store.dispatch(updateProcessInfo({ name: 'Renamed' }))
    expect(store.getState().ui).toMatchObject({
      selectedNodeId: 'task',
      rightPanelTab: 'properties',
    })

    store.dispatch(selectEdge('edge'))
    store.dispatch(updateProcessInfo({ description: 'Updated description' }))
    expect(store.getState().ui).toMatchObject({
      selectedEdgeId: 'edge',
      rightPanelTab: 'edge',
    })
  })

  it.each(['debug', 'validation'] as const)(
    'retains the %s panel when its selected node is removed',
    (tab) => {
      load('presentation-panel-' + tab, 'r1')
      store.dispatch(selectNode('task'))
      store.dispatch(openRightPanelTab({ tab, collapseLeft: false }))
      store.dispatch(deleteNode('task'))

      expect(store.getState().ui).toMatchObject({
        selectedNodeId: null,
        selectedEdgeId: null,
        rightPanelTab: tab,
      })
    }
  )

  it('same-document explicit reload establishes a fresh presentation baseline', () => {
    const a = load('presentation-reload', 'z1')
    store.dispatch(recordDocumentViewport({ documentRequestId: a, viewport: cameraA }))
    store.dispatch(selectNode('task'))
    store.dispatch(switchView('xml'))
    load('presentation-reload', 'z1')
    expect(store.getState().ui).toMatchObject({
      selectedNodeId: null,
      viewMode: 'xml',
      documentViewport: null,
    })
  })
})
