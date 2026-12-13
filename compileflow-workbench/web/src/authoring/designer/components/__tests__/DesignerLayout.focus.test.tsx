import { act, fireEvent, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import { renderWithAntd } from '@/test/renderWithAntd'

import { loadOperateProcess } from '../../store/editorSlice'
import {
  openRightPanelTab,
  selectNode,
  setRightPanelTab,
  setSidePanelsCollapsed,
} from '../../store/uiSlice'
import { DesignerLayout } from '../DesignerLayout'

const viewport = vi.hoisted(() => ({ width: 1440 }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('../../context', () => ({ useDesignerContext: () => ({ graphRef: { current: null } }) }))
vi.mock('@/shared/contexts/ThemeContext', () => ({ useTheme: () => ({ theme: 'light' }) }))
vi.mock('@/shared/hooks/useMediaQuery', () => ({ useMediaQuery: () => false }))
vi.mock('@/shared/hooks/useCompactContainer', async () => {
  const { useRef } = await import('react')
  return {
    useCompactContainer: () => ({
      containerRef: useRef<HTMLDivElement>(null),
      width: viewport.width,
      compact: viewport.width <= 960,
    }),
  }
})

function mount() {
  return renderWithAntd(
    <Provider store={store}>
      <App>
        <DesignerLayout
          layoutClassName="test"
          palette={<button type="button">Add a node</button>}
          canvas={<button type="button">Canvas element</button>}
          propertiesPanel={<input aria-label="Node name" />}
          onCopy={vi.fn()}
          onPaste={vi.fn()}
          onDelete={vi.fn()}
          processVariablesDialog={{ open: false, onClose: vi.fn() }}
        />
      </App>
    </Provider>
  )
}

describe('designer dock keyboard focus', () => {
  beforeEach(() => {
    viewport.width = 1440
    store.dispatch(loadOperateProcess.pending('dock-focus', 'flow'))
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
        'dock-focus',
        'flow'
      )
    )
    store.dispatch(selectNode(null))
    store.dispatch(setRightPanelTab('none'))
    store.dispatch(setSidePanelsCollapsed({ left: false, right: false }))
  })

  it.each([
    ['left', 'Palette'],
    ['right', 'Properties'],
  ] as const)('keeps keyboard navigation in the %s dock when reopening it', async (side, label) => {
    mount()
    const user = userEvent.setup()
    screen.getByRole('button', { name: `designer.layout.collapse${label}` }).focus()
    await user.keyboard('{Enter}')
    expect(screen.getByRole('button', { name: `designer.layout.expand${label}` })).toHaveFocus()

    await user.keyboard('{Enter}')
    const dock = document.getElementById(`studio-dock-${side}`)
    expect(dock).toHaveFocus()
    await user.tab()
    expect(dock).toContainElement(document.activeElement as HTMLElement)
  })

  it('moves to the requested dock when a narrow layout closes the opposite dock', async () => {
    viewport.width = 1000
    mount()
    const user = userEvent.setup()
    screen.getByRole('button', { name: 'designer.layout.expandProperties' }).focus()
    await user.keyboard('{Enter}')

    expect(document.getElementById('studio-dock-right')).toHaveFocus()
    expect(document.getElementById('studio-dock-left')).toHaveAttribute('inert')
    await user.tab()
    expect(document.getElementById('studio-dock-right')).toContainElement(
      document.activeElement as HTMLElement
    )
  })

  it.each(['validation', 'debug'] as const)(
    'keeps the requested %s panel open when an XML command narrows the canvas',
    (tab) => {
      mount()
      viewport.width = 703
      act(() => {
        store.dispatch(openRightPanelTab({ tab, collapseLeft: false }))
      })
      expect(store.getState().ui).toMatchObject({
        rightPanelTab: tab,
        leftPanelCollapsed: true,
        rightPanelCollapsed: false,
      })
      expect(document.getElementById('studio-dock-right')).not.toHaveAttribute('inert')
    }
  )

  it('keeps a previously hidden tool closed when the canvas narrows', () => {
    store.dispatch(setSidePanelsCollapsed({ left: false, right: true }))
    mount()
    viewport.width = 703
    act(() => {
      store.dispatch(setRightPanelTab('validation'))
    })
    expect(store.getState().ui).toMatchObject({
      leftPanelCollapsed: true,
      rightPanelCollapsed: true,
    })
  })

  it('does not move canvas focus when selection opens the inspector', () => {
    store.dispatch(setSidePanelsCollapsed({ left: false, right: true }))
    mount()
    const canvas = screen.getByRole('button', { name: 'Canvas element' })
    canvas.focus()
    act(() => {
      store.dispatch(selectNode('selected'))
      store.dispatch(openRightPanelTab({ tab: 'properties', collapseLeft: false }))
    })

    expect(screen.getByRole('textbox', { name: 'Node name' })).toBeInTheDocument()
    expect(canvas).toHaveFocus()
  })

  it('does not add a keyboard focus transfer to pointer toggles', () => {
    mount()
    const canvas = screen.getByRole('button', { name: 'Canvas element' })
    canvas.focus()
    fireEvent.click(screen.getByRole('button', { name: 'designer.layout.collapsePalette' }), {
      detail: 1,
    })
    expect(canvas).toHaveFocus()
    fireEvent.click(screen.getByRole('button', { name: 'designer.layout.expandPalette' }), {
      detail: 1,
    })
    expect(canvas).toHaveFocus()
  })
})
