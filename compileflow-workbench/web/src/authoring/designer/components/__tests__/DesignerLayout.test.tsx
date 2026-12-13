import { act, render, waitFor } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store } from '@/app/store'

import { loadOperateProcess, updateProcessInfo } from '../../store/editorSlice'
import {
  selectNode,
  setRightPanelTab,
  setSidePanelsCollapsed,
  showContextMenu,
} from '../../store/uiSlice'
import { DesignerLayout } from '../DesignerLayout'

const panels = vi.hoisted(() => ({ contextMenu: vi.fn(), debug: vi.fn(), validation: vi.fn() }))
const viewport = vi.hoisted(() => ({ mobile: false }))
const graph = vi.hoisted(() => ({
  node: { isNode: () => true, setAttrs: vi.fn() },
  startBatch: vi.fn(),
  stopBatch: vi.fn(),
  centerCell: vi.fn(),
  getCellById: vi.fn(),
  findViewByCell: vi.fn(),
  view: { highlight: vi.fn(), unhighlight: vi.fn() },
}))
vi.mock('../../context', () => {
  const graphRef = { current: graph }
  return { useDesignerContext: () => ({ graphRef }) }
})
vi.mock('@/shared/contexts/ThemeContext', () => ({ useTheme: () => ({ theme: 'light' }) }))
vi.mock('@/shared/hooks/useMediaQuery', () => ({ useMediaQuery: () => viewport.mobile }))
vi.mock('../ContextMenu', () => ({
  default: (props: unknown) => {
    panels.contextMenu(props)
    return null
  },
}))
vi.mock('../ProcessDebuggerPanel', () => ({
  default: (props: unknown) => {
    panels.debug(props)
    return null
  },
}))
vi.mock('../ValidationResultPanel', () => ({
  default: (props: unknown) => {
    panels.validation(props)
    return null
  },
}))

function edgeWithStyle(attrs: Record<string, Record<string, unknown>>) {
  return {
    isEdge: () => true,
    getAttrs: vi.fn(() => attrs),
    setAttrs: vi.fn((next: Record<string, Record<string, unknown>>) => {
      Object.assign((attrs.line ??= {}), next.line)
    }),
    setAttrByPath: vi.fn(([selector, property]: string[], value: unknown) => {
      ;(attrs[selector] ??= {})[property] = value
    }),
    removeAttrByPath: vi.fn(([selector, property]: string[]) => {
      delete attrs[selector]?.[property]
    }),
  }
}

function mount() {
  return render(
    <Provider store={store}>
      <App>
        <DesignerLayout
          layoutClassName="test"
          palette={null}
          canvas={null}
          propertiesPanel={null}
          onCopy={vi.fn()}
          onPaste={vi.fn()}
          onDelete={vi.fn()}
          processVariablesDialog={{ open: false, onClose: vi.fn() }}
        />
      </App>
    </Provider>
  )
}

describe('real designer layout ownership', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    viewport.mobile = false
    graph.getCellById.mockReturnValue(graph.node)
    graph.findViewByCell.mockReturnValue(graph.view)
    store.dispatch(loadOperateProcess.pending('doc', 'flow'))
    store.dispatch(
      loadOperateProcess.fulfilled(
        {
          flow: {
            id: 'flow',
            code: 'flow',
            name: 'Flow',
            type: 'TBBPM',
            nodes: [],
            connections: [],
          },
          operateProcessCode: 'flow',
          revision: '00000000-0000-4000-8000-000000000001',
          warnings: [],
        },
        'doc',
        'flow'
      )
    )
    store.dispatch(selectNode(null))
    store.dispatch(setRightPanelTab('none'))
    store.dispatch(setSidePanelsCollapsed({ left: false, right: false }))
  })
  it('recreates the simulation engine on same-id content edits but not UI-only updates', async () => {
    store.dispatch(setRightPanelTab('debug'))
    mount()
    await waitFor(() => expect(panels.debug).toHaveBeenCalled())
    const first = panels.debug.mock.calls[0][0].simulationEngine
    act(() => {
      store.dispatch(updateProcessInfo({ name: 'Edited same ID' }))
    })
    const calls = panels.debug.mock.calls
    const last = calls[calls.length - 1][0]
    expect(last.flowDefinition.id).toBe('flow')
    expect(last.simulationEngine).not.toBe(first)
    act(() => {
      store.dispatch(setRightPanelTab('debug'))
    })
    expect(panels.debug.mock.calls[panels.debug.mock.calls.length - 1][0].simulationEngine).toBe(
      last.simulationEngine
    )
  })
  it('clears only the matching validation overlay without changing node attributes', async () => {
    store.dispatch(setRightPanelTab('validation'))
    mount()
    await waitFor(() => expect(panels.validation).toHaveBeenCalled())
    const props = panels.validation.mock.calls[0][0]
    act(() => {
      props.onHighlightNodes(['old-node'])
    })
    await waitFor(() => expect(graph.view.highlight).toHaveBeenCalled())
    const [target, options] = graph.view.highlight.mock.calls[0]
    expect(target).toBeNull()
    expect(options).toMatchObject({
      highlighter: { name: 'stroke', args: { attrs: { stroke: 'var(--color-error, #ff4d4f)' } } },
    })
    act(() => {
      props.onHighlightNodes([])
    })
    await waitFor(() => expect(graph.view.unhighlight).toHaveBeenLastCalledWith(target, options))
    expect(graph.node.setAttrs).not.toHaveBeenCalled()
  })

  it('removes the previous panel overlay before applying the next highlight', async () => {
    store.dispatch(setRightPanelTab('validation'))
    const result = mount()
    await waitFor(() => expect(panels.validation).toHaveBeenCalled())
    act(() => {
      panels.validation.mock.calls[panels.validation.mock.calls.length - 1][0].onHighlightNodes([
        'node',
      ])
    })
    await waitFor(() => expect(graph.view.highlight).toHaveBeenCalledTimes(1))
    const validationOptions = graph.view.highlight.mock.calls[0][1]

    act(() => {
      store.dispatch(setRightPanelTab('debug'))
    })
    await waitFor(() => expect(panels.debug).toHaveBeenCalled())
    expect(graph.view.unhighlight).toHaveBeenCalledWith(null, validationOptions)
    act(() => {
      panels.debug.mock.calls[panels.debug.mock.calls.length - 1][0].onHighlightNode('node')
    })
    const debugOptions =
      graph.view.highlight.mock.calls[graph.view.highlight.mock.calls.length - 1][1]
    expect(debugOptions.highlighter.args.attrs.stroke).toBe('var(--color-primary, #6b57ff)')
    expect(graph.view.unhighlight.mock.invocationCallOrder[0]).toBeLessThan(
      graph.view.highlight.mock.invocationCallOrder[1]
    )

    result.unmount()
    expect(graph.view.unhighlight).toHaveBeenLastCalledWith(null, debugOptions)
    expect(graph.node.setAttrs).not.toHaveBeenCalled()
  })

  it('restores each edge original stroke after repeated highlights and preserves unrelated attributes', async () => {
    const attrs: Record<string, Record<string, unknown>> = {
      line: { stroke: '#123456', strokeWidth: 5, targetMarker: { name: 'block' } },
      wrap: { strokeWidth: 16 },
    }
    const edge = edgeWithStyle(attrs)
    graph.getCellById.mockReturnValue(edge)
    store.dispatch(setRightPanelTab('debug'))
    mount()
    await waitFor(() => expect(panels.debug).toHaveBeenCalled())
    const highlight =
      panels.debug.mock.calls[panels.debug.mock.calls.length - 1][0].onHighlightConnection
    act(() => {
      highlight('edge')
      highlight('edge')
    })
    expect(edge.getAttrs).toHaveBeenCalledOnce()
    attrs.line.targetMarker = { name: 'diamond' }
    act(() => {
      highlight(null)
    })
    expect(attrs).toEqual({
      line: { stroke: '#123456', strokeWidth: 5, targetMarker: { name: 'diamond' } },
      wrap: { strokeWidth: 16 },
    })
  })

  it('removes temporary edge attributes when the original style inherited its values', async () => {
    const attrs = { line: {} }
    const edge = edgeWithStyle(attrs)
    graph.getCellById.mockReturnValue(edge)
    store.dispatch(setRightPanelTab('debug'))
    mount()
    await waitFor(() => expect(panels.debug).toHaveBeenCalled())
    const highlight =
      panels.debug.mock.calls[panels.debug.mock.calls.length - 1][0].onHighlightConnection
    act(() => {
      highlight('edge')
    })
    act(() => {
      highlight(null)
    })
    expect(attrs).toEqual({ line: {} })
    expect(edge.removeAttrByPath.mock.calls).toEqual([
      [['line', 'stroke']],
      [['line', 'strokeWidth']],
    ])
  })

  it('does not apply a removed edge snapshot to a replacement cell with the same id', async () => {
    const original = edgeWithStyle({ line: { stroke: '#123456', strokeWidth: 5 } })
    graph.getCellById.mockReturnValue(original)
    store.dispatch(setRightPanelTab('debug'))
    mount()
    await waitFor(() => expect(panels.debug).toHaveBeenCalled())
    const highlight =
      panels.debug.mock.calls[panels.debug.mock.calls.length - 1][0].onHighlightConnection
    act(() => {
      highlight('edge')
    })
    const attrs = { line: { stroke: '#654321', strokeWidth: 3 } }
    const replacement = edgeWithStyle(attrs)
    graph.getCellById.mockReturnValue(replacement)
    act(() => {
      highlight(null)
    })
    expect(attrs).toEqual({ line: { stroke: '#654321', strokeWidth: 3 } })
    expect(replacement.setAttrByPath).not.toHaveBeenCalled()
    expect(replacement.removeAttrByPath).not.toHaveBeenCalled()
  })

  it('reveals an existing edge for edge-only diagnostics without stealing node location', async () => {
    const attrs = { line: { stroke: '#123456', strokeWidth: 5 } }
    const edge = edgeWithStyle(attrs)
    graph.getCellById.mockImplementation((id) => (id === 'edge' ? edge : undefined))
    store.dispatch(setRightPanelTab('validation'))
    mount()
    await waitFor(() => expect(panels.validation).toHaveBeenCalled())
    const highlight =
      panels.validation.mock.calls[panels.validation.mock.calls.length - 1][0]
        .onHighlightConnections
    act(() => {
      highlight(['missing', 'edge'], true)
    })
    await waitFor(() => expect(graph.centerCell).toHaveBeenCalledExactlyOnceWith(edge))
    expect(attrs.line.stroke).toBe('var(--color-error, #ff4d4f)')
    act(() => {
      highlight(['edge'])
    })
    await waitFor(() => expect(edge.setAttrs).toHaveBeenCalledTimes(2))
    expect(graph.centerCell).toHaveBeenCalledTimes(1)
    act(() => {
      highlight([])
    })
    await waitFor(() => expect(attrs.line).toEqual({ stroke: '#123456', strokeWidth: 5 }))
    expect(graph.centerCell).toHaveBeenCalledTimes(1)
  })

  it('restores edge styles between validation and debug panels and after unmount', async () => {
    const attrs = { line: { stroke: '#123456', strokeWidth: 5 } }
    graph.getCellById.mockReturnValue(edgeWithStyle(attrs))
    store.dispatch(setRightPanelTab('validation'))
    const result = mount()
    await waitFor(() => expect(panels.validation).toHaveBeenCalled())
    act(() => {
      panels.validation.mock.calls[
        panels.validation.mock.calls.length - 1
      ][0].onHighlightConnections(['edge'])
    })
    await waitFor(() => expect(attrs.line.stroke).toBe('var(--color-error, #ff4d4f)'))
    act(() => {
      store.dispatch(setRightPanelTab('debug'))
    })
    await waitFor(() => expect(panels.debug).toHaveBeenCalled())
    expect(attrs.line).toEqual({ stroke: '#123456', strokeWidth: 5 })
    act(() => {
      panels.debug.mock.calls[panels.debug.mock.calls.length - 1][0].onHighlightConnection('edge')
    })
    expect(attrs.line.stroke).toBe('var(--color-primary, #6b57ff)')
    result.unmount()
    expect(attrs.line).toEqual({ stroke: '#123456', strokeWidth: 5 })
  })

  it('keeps the properties panel collapsed when selecting on a narrow canvas', async () => {
    viewport.mobile = true
    mount()
    await waitFor(() =>
      expect(store.getState().ui).toMatchObject({
        leftPanelCollapsed: true,
        rightPanelCollapsed: true,
      })
    )

    act(() => {
      store.dispatch(setSidePanelsCollapsed({ left: false, right: true }))
      store.dispatch(selectNode('existing-node'))
    })

    await waitFor(() =>
      expect(store.getState().ui).toMatchObject({
        leftPanelCollapsed: true,
        rightPanelCollapsed: true,
        selectedNodeId: 'existing-node',
      })
    )
  })

  it('collapses an empty properties panel after clearing a narrow-canvas selection', async () => {
    viewport.mobile = true
    mount()
    await waitFor(() => expect(store.getState().ui.rightPanelCollapsed).toBe(true))

    act(() => {
      store.dispatch(setSidePanelsCollapsed({ left: true, right: false }))
      store.dispatch(selectNode('existing-node'))
    })
    await waitFor(() => expect(store.getState().ui.rightPanelCollapsed).toBe(false))

    act(() => {
      store.dispatch(selectNode(null))
    })
    await waitFor(() => expect(store.getState().ui.rightPanelCollapsed).toBe(true))
  })

  it('keeps an explicitly opened validation panel visible after clearing a selection', async () => {
    viewport.mobile = true
    mount()
    await waitFor(() => expect(store.getState().ui.rightPanelCollapsed).toBe(true))

    act(() => {
      store.dispatch(selectNode('existing-node'))
      store.dispatch(setRightPanelTab('validation'))
      store.dispatch(setSidePanelsCollapsed({ left: true, right: false }))
    })
    act(() => {
      store.dispatch(selectNode(null))
    })

    await waitFor(() =>
      expect(store.getState().ui).toMatchObject({
        rightPanelCollapsed: false,
        rightPanelTab: 'validation',
      })
    )
  })

  it('explicitly opens the requested panel for narrow-canvas context-menu commands', async () => {
    viewport.mobile = true
    mount()
    await waitFor(() => expect(store.getState().ui.rightPanelCollapsed).toBe(true))

    act(() => {
      store.dispatch(
        showContextMenu({
          position: { x: 10, y: 10 },
          type: 'node',
          targetId: 'existing-node',
        })
      )
    })
    await waitFor(() => expect(panels.contextMenu).toHaveBeenCalled())
    const contextMenuCalls = panels.contextMenu.mock.calls
    const actions = contextMenuCalls[contextMenuCalls.length - 1]?.[0] as {
      onBreakpoint: () => void
      onEdit: () => void
    }

    act(() => actions.onEdit())
    expect(store.getState().ui).toMatchObject({
      leftPanelCollapsed: true,
      rightPanelCollapsed: false,
      rightPanelTab: 'properties',
    })

    act(() => {
      store.dispatch(setSidePanelsCollapsed({ left: false, right: true }))
      actions.onBreakpoint()
    })
    expect(store.getState().ui).toMatchObject({
      leftPanelCollapsed: true,
      rightPanelCollapsed: false,
      rightPanelTab: 'debug',
    })
  })
})
