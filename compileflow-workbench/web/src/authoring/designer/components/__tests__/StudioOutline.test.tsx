import { act, fireEvent, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import i18n, { i18nReady } from '@/shared/i18n'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { renderWithAntd } from '@/test/renderWithAntd'

import { loadOperateProcess } from '../../store/editorSlice'
import { selectNode } from '../../store/uiSlice'
import { StudioOutline } from '../StudioDock'

vi.mock('../../context', () => ({
  useDesignerContext: () => ({ graphRef: { current: null } }),
}))

const definition: UnifiedProcessDefinition = {
  id: 'outline-follow',
  code: 'outline-follow',
  name: 'Outline follow',
  type: 'TBBPM',
  nodes: Array.from({ length: 205 }, (_, index) => ({
    id: 'node_' + String(index + 1).padStart(3, '0'),
    name: 'Node ' + String(index + 1).padStart(3, '0'),
    type: 'autoTask' as const,
    position: { x: index * 180, y: 0 },
    properties: {},
  })),
  connections: [],
}

function mount(flow = definition) {
  const view = renderWithAntd(
    <Provider store={store}>
      <input aria-label="Focused property" />
      <StudioOutline definition={flow} compact={false} />
    </Provider>
  )
  const outline = screen.getByRole('region', { name: '大纲' })
  // jsdom has no layout; provide the visible client area used by scrolling.
  Object.defineProperties(outline, {
    clientTop: { configurable: true, value: 0 },
    clientHeight: { configurable: true, value: 200 },
  })
  Object.defineProperty(outline, 'scrollTo', {
    configurable: true,
    value: vi.fn(({ top }: ScrollToOptions) => {
      outline.scrollTop = top ?? outline.scrollTop
    }),
  })
  return { ...view, outline }
}

function select(id: string | null) {
  act(() => {
    store.dispatch(selectNode(id))
  })
}

beforeEach(async () => {
  await i18nReady
  await i18n.changeLanguage('zh')
  store.dispatch(loadOperateProcess.pending('outline-follow', 'outline-follow'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: definition,
        operateProcessCode: 'outline-follow',
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      'outline-follow',
      'outline-follow'
    )
  )
  store.dispatch(selectNode(null))
})

describe('outline selection visibility', () => {
  it('opens on the page containing the already selected node', () => {
    select('node_201')
    const { outline } = mount()
    expect(within(outline).getByRole('button', { name: /Node 201/ })).toHaveAttribute(
      'aria-pressed',
      'true'
    )
    expect(within(outline).getByText(/201–205/)).toBeInTheDocument()
  })

  it('follows a new external selection across pages without taking focus', () => {
    const { outline } = mount()
    const property = screen.getByRole('textbox', { name: 'Focused property' })
    property.focus()
    for (const [id, name, range] of [
      ['node_150', 'Node 150', /101–200/],
      ['node_205', 'Node 205', /201–205/],
      ['node_005', 'Node 005', /1–100/],
    ] as const) {
      select(id)
      expect(within(outline).getByRole('button', { name: new RegExp(name) })).toHaveAttribute(
        'aria-pressed',
        'true'
      )
      expect(within(outline).getByText(range)).toBeInTheDocument()
      expect(property).toHaveFocus()
    }
  })

  it('keeps a manually chosen page when selection has not changed', () => {
    select('node_005')
    const { outline, rerender } = mount()
    fireEvent.click(within(outline).getByRole('button', { name: '下一页' }))
    expect(within(outline).getByText(/101–200/)).toBeInTheDocument()
    rerender(
      <Provider store={store}>
        <input aria-label="Focused property" />
        <StudioOutline
          definition={{ ...definition, nodes: [...definition.nodes] }}
          compact={false}
        />
      </Provider>
    )
    expect(within(outline).getByText(/101–200/)).toBeInTheDocument()
    expect(within(outline).queryByRole('button', { name: /Node 005/ })).not.toBeInTheDocument()
  })

  it('preserves an explicit filter when the external selection is outside its results', () => {
    const { outline } = mount()
    const filter = within(outline).getByRole('textbox')
    fireEvent.change(filter, { target: { value: 'Node 00' } })
    filter.focus()
    select('node_150')
    expect(filter).toHaveValue('Node 00')
    expect(filter).toHaveFocus()
    expect(outline.querySelectorAll('.studio-outline-row')).toHaveLength(9)
    expect(outline.querySelector('[aria-pressed="true"]')).toBeNull()
  })

  it('scrolls only the outline to reveal a selected row on the current page', () => {
    const { outline } = mount()
    const row = within(outline).getByRole('button', { name: /Node 090/ })
    vi.spyOn(outline, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 100, 200, 200))
    vi.spyOn(row, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 700, 120, 50))
    outline.scrollTop = 20
    const property = screen.getByRole('textbox', { name: 'Focused property' })
    property.focus()
    select('node_090')
    expect(outline.scrollTop).toBe(470)
    expect(property).toHaveFocus()
    expect(document.documentElement.scrollTop).toBe(0)
  })

  it('uses the scrollport and rounds outward to fully reveal fractional row bounds', () => {
    const { outline } = mount()
    Object.defineProperties(outline, {
      clientTop: { configurable: true, value: 1 },
      clientHeight: { configurable: true, value: 198 },
    })
    vi.spyOn(outline, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 100.25, 200, 200))
    const lowerRow = within(outline).getByRole('button', { name: /Node 090/ })
    const upperRow = within(outline).getByRole('button', { name: /Node 091/ })
    vi.spyOn(lowerRow, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 700.25, 120, 50.5))
    vi.spyOn(upperRow, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 99.75, 120, 50.5))
    const property = screen.getByRole('textbox', { name: 'Focused property' })
    property.focus()
    const rootScrollTop = document.documentElement.scrollTop

    outline.scrollTop = 20
    select('node_090')
    expect.soft(outline.scrollTop).toBe(472)
    expect(property).toHaveFocus()
    expect(document.documentElement.scrollTop).toBe(rootScrollTop)

    outline.scrollTop = 20
    select('node_091')
    expect.soft(outline.scrollTop).toBe(18)
    expect(property).toHaveFocus()
    expect(document.documentElement.scrollTop).toBe(rootScrollTop)
  })

  it('preserves keyboard focus when a visible outline row is selected', async () => {
    const { outline } = mount()
    const row = within(outline).getByRole('button', { name: /Node 030/ })
    row.focus()
    await userEvent.setup().keyboard('{Enter}')
    expect(store.getState().ui.selectedNodeId).toBe('node_030')
    expect(row).toHaveFocus()
    expect(row).toHaveAttribute('aria-pressed', 'true')
  })
})
