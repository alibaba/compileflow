import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { App } from 'antd'
import React from 'react'
import { Provider } from 'react-redux'
import { vi } from 'vitest'

import { store } from '@/app/store'
import i18n from '@/shared/i18n'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { renderWithAntd } from '@/test/renderWithAntd'

import { addNode, createProcess } from '../../store/editorSlice'
import { selectNode } from '../../store/uiSlice'
import TbbpmDesigner from '../TbbpmDesigner'

const zoomGraph = vi.hoisted(() => vi.fn())

vi.mock('@/shared/contexts/ThemeContext', () => ({
  useTheme: () => ({ theme: 'light', toggleTheme: vi.fn(), isTransitioning: false }),
  ThemeProvider: ({ children }: { children: React.ReactNode }) => children,
}))

// Mock @antv/x6 — the library declares ESM but ships CJS, and its Graph API
// needs a real DOM/canvas.  Mock at the module level so imports succeed.
vi.mock('@antv/x6', () => ({
  Graph: vi.fn().mockImplementation(() => ({
    on: vi.fn(),
    off: vi.fn(),
    dispose: vi.fn(),
    addNode: vi.fn(),
    addEdge: vi.fn(),
    getNodes: vi.fn().mockReturnValue([]),
    getEdges: vi.fn().mockReturnValue([]),
    toJSON: vi.fn().mockReturnValue({ cells: [] }),
  })),
  Node: class {},
  Edge: class {},
  Cell: class {},
  Dnd: vi.fn().mockImplementation(() => ({ start: vi.fn() })),
}))

// Mock the canvas child — it requires a real X6 Graph instance.
vi.mock('../TbbpmCanvas', () => ({
  default: ({ onGraphReady }: { onGraphReady?: (g: unknown) => void }) => {
    // Simulate graph-ready so the parent's onGraphReady callback fires.
    React.useEffect(() => {
      onGraphReady?.({
        fakeGraph: true,
        zoom: zoomGraph,
        getSelectedCells: vi.fn().mockReturnValue([]),
        getCells: vi.fn().mockReturnValue([]),
        getNodes: vi.fn().mockReturnValue([]),
        on: vi.fn(),
        off: vi.fn(),
      })
    }, [])
    return <div data-testid="tbbpm-canvas-mock">Canvas Mock</div>
  },
}))

// Mock the palette child — it also requires X6 Dnd.
vi.mock('../TbbpmNodePalette', () => ({
  default: () => <div data-testid="node-palette-mock">Palette Mock</div>,
}))

// Mock lazy-loaded panels.
vi.mock('../TbbpmPropertiesPanel', () => ({
  default: () => <div data-testid="properties-panel">Properties Panel</div>,
}))

describe('TbbpmDesigner', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    const process: UnifiedProcessDefinition = {
      id: 'test-flow',
      code: 'test',
      name: 'Test Process',
      type: 'TBBPM',
      nodes: [],
      connections: [],
      createdAt: Date.now(),
      updatedAt: Date.now(),
    }
    store.dispatch(createProcess.pending('test-request', { type: 'TBBPM' }))
    store.dispatch(
      createProcess.fulfilled({ flow: process, revision: 'local-r1' }, 'test-request', {
        type: 'TBBPM',
      })
    )
  })

  it('leaves the selected graph unchanged while a modal button handles keyboard input', async () => {
    store.dispatch(
      addNode({
        id: 'selected-task',
        type: 'autoTask',
        name: 'Selected task',
        position: { x: 0, y: 0 },
        properties: {},
      })
    )
    store.dispatch(selectNode('selected-task'))
    const designer = (open: boolean) => (
      <Provider store={store}>
        <App>
          <TbbpmDesigner processVariablesDialog={{ open, onClose: vi.fn() }} />
        </App>
      </Provider>
    )
    const view = renderWithAntd(designer(true))
    const dialog = await screen.findByRole('dialog')
    const closeButton = within(dialog).getByRole('button', { name: i18n.t('common.close') })
    closeButton.focus()
    expect(closeButton).toHaveFocus()

    fireEvent.keyDown(closeButton, { key: 'Delete' })

    expect(store.getState().editor.present.currentProcess?.nodes.map((node) => node.id)).toEqual([
      'selected-task',
    ])

    view.rerender(designer(false))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    fireEvent.keyDown(screen.getByTestId('tbbpm-canvas-mock'), { key: 'Delete' })
    expect(store.getState().editor.present.currentProcess?.nodes).toEqual([])
  })

  it.each([
    { name: 'Ctrl+Shift+Plus', key: '+', ctrlKey: true, metaKey: false, shiftKey: true },
    { name: 'Command+Shift+Plus', key: '+', ctrlKey: false, metaKey: true, shiftKey: true },
    { name: 'Ctrl+Plus', key: '+', ctrlKey: true, metaKey: false, shiftKey: false },
    { name: 'Command+Plus', key: '+', ctrlKey: false, metaKey: true, shiftKey: false },
    { name: 'Ctrl+Equal', key: '=', ctrlKey: true, metaKey: false, shiftKey: false },
    { name: 'Command+Equal', key: '=', ctrlKey: false, metaKey: true, shiftKey: false },
  ])(
    'zooms the canvas once for $name and prevents browser zoom',
    async ({ name: _name, ...keys }) => {
      renderWithAntd(
        <Provider store={store}>
          <App>
            <TbbpmDesigner processVariablesDialog={{ open: false, onClose: vi.fn() }} />
          </App>
        </Provider>
      )
      const canvas = await screen.findByTestId('tbbpm-canvas-mock')

      expect(fireEvent.keyDown(canvas, keys)).toBe(false)
      expect(zoomGraph).toHaveBeenCalledTimes(1)
      expect(zoomGraph).toHaveBeenCalledWith(0.1)
    }
  )

  describe('组件渲染', () => {
    it('should render successfully with the designer layout', () => {
      render(
        <Provider store={store}>
          <App>
            <TbbpmDesigner processVariablesDialog={{ open: false, onClose: vi.fn() }} />
          </App>
        </Provider>
      )

      // The mocked canvas and palette should both render.
      expect(screen.getByTestId('tbbpm-canvas-mock')).toBeInTheDocument()
      expect(screen.getByTestId('node-palette-mock')).toBeInTheDocument()
    })
  })

  describe('Graph初始化', () => {
    it('should call onGraphReady after mount', async () => {
      const handleGraphReady = vi.fn()

      render(
        <Provider store={store}>
          <App>
            <TbbpmDesigner
              onGraphReady={handleGraphReady}
              processVariablesDialog={{ open: false, onClose: vi.fn() }}
            />
          </App>
        </Provider>
      )

      // The mocked canvas fires onGraphReady in useEffect.
      await screen.findByTestId('tbbpm-canvas-mock')
      expect(handleGraphReady).toHaveBeenCalledTimes(1)
      expect(handleGraphReady).toHaveBeenCalledWith(expect.objectContaining({ fakeGraph: true }))
    })
  })
})
