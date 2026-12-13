import { act, createEvent, fireEvent, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import i18n, { i18nReady } from '@/shared/i18n'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { renderWithAntd } from '@/test/renderWithAntd'

import { loadOperateProcess } from '../../store/editorSlice'
import { selectNode } from '../../store/uiSlice'
import { ScopeNavigator } from '../ScopeNavigator'

const definition: UnifiedProcessDefinition = {
  id: 'scope-focus',
  code: 'scope-focus',
  name: 'Scope focus',
  type: 'TBBPM',
  nodes: [
    {
      id: 'outer',
      type: 'subBpm',
      name: 'Outer campaign',
      position: { x: 0, y: 0 },
      properties: {},
    },
    {
      id: 'inner',
      type: 'subBpm',
      name: 'Regional eligibility and settlement review',
      parentId: 'outer',
      position: { x: 0, y: 100 },
      properties: {},
    },
    {
      id: 'empty',
      type: 'subBpm',
      name: 'Empty scope',
      parentId: 'outer',
      position: { x: 300, y: 100 },
      properties: {},
    },
    {
      id: 'task',
      type: 'autoTask',
      name: 'Review order',
      parentId: 'inner',
      position: { x: 0, y: 200 },
      properties: {},
    },
  ],
  connections: [],
}

function mount() {
  return renderWithAntd(
    <Provider store={store}>
      <input aria-label="Node property" />
      <ScopeNavigator definition={definition} graph={null} onPasteIntoScope={vi.fn()} />
    </Provider>
  )
}

function browseButton() {
  return screen.getByRole('button', { name: '查看当前作用域' })
}

function activateMenuItem(item: HTMLElement) {
  act(() => {
    item.focus()
  })
  // Menu handles the legacy `which` value that a real browser includes on Enter.
  const enter = createEvent.keyDown(item, {
    key: 'Enter',
    code: 'Enter',
    keyCode: 13,
    which: 13,
    cancelable: true,
  })
  fireEvent(item, enter)
  expect(enter.defaultPrevented).toBe(true)
}

beforeEach(async () => {
  await i18nReady
  await i18n.changeLanguage('zh')
  store.dispatch(loadOperateProcess.pending('scope-focus', 'scope-focus'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: definition,
        operateProcessCode: 'scope-focus',
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      'scope-focus',
      'scope-focus'
    )
  )
  store.dispatch(selectNode(null))
})

describe('scope navigation focus', () => {
  it.each(['keyboard', 'pointer'] as const)(
    'returns focus to the replacement browser after %s menu navigation',
    async (input) => {
      mount()
      const user = userEvent.setup()
      for (const [id, name] of [
        ['outer', 'Outer campaign'],
        ['inner', 'Regional eligibility and settlement review'],
      ]) {
        const previous = browseButton()
        if (input === 'keyboard') {
          previous.focus()
          await user.keyboard('{Enter}')
          const item = await screen.findByRole('menuitem', { name: new RegExp(name) })
          activateMenuItem(item)
        } else {
          await user.click(previous)
          await user.click(await screen.findByRole('menuitem', { name: new RegExp(name) }))
        }
        expect(store.getState().ui.selectedNodeId).toBe(id)
        expect(previous).not.toBeInTheDocument()
        expect(browseButton()).toHaveFocus()
        expect(screen.queryByRole('menu')).not.toBeInTheDocument()
        expect(screen.getByRole('button', { name })).toHaveAttribute('aria-current', 'location')
      }

      const root = screen.getByRole('button', { name: '根流程' })
      root.focus()
      await user.keyboard('{Enter}')
      expect(root).toHaveFocus()
      expect(root).toHaveAttribute('aria-current', 'location')
      expect(store.getState().editor.present.currentProcess).toEqual(definition)
      expect(store.getState().editor.present.isModified).toBe(false)
    }
  )

  it('returns to the existing browser when a menu choice selects an ordinary node', async () => {
    store.dispatch(selectNode('inner'))
    mount()
    const user = userEvent.setup()
    const browser = browseButton()
    await user.click(browser)
    const item = await screen.findByRole('menuitem', { name: /Review order/ })
    activateMenuItem(item)

    expect(store.getState().ui.selectedNodeId).toBe('task')
    expect(browseButton()).toBe(browser)
    expect(browser).toHaveFocus()
    expect(screen.queryByRole('menu')).not.toBeInTheDocument()
  })

  it('keeps focus reachable when the destination scope has no children', async () => {
    store.dispatch(selectNode('outer'))
    mount()
    const user = userEvent.setup()
    await user.click(browseButton())
    const item = await screen.findByRole('menuitem', { name: /Empty scope/ })
    activateMenuItem(item)

    expect(browseButton()).toBeDisabled()
    expect(screen.getByRole('button', { name: 'Empty scope' })).toHaveFocus()
  })

  it('does not take property input focus when selection elsewhere changes the scope', () => {
    mount()
    const input = screen.getByRole('textbox', { name: 'Node property' })
    input.focus()
    for (const id of ['inner', 'outer', null]) {
      act(() => {
        store.dispatch(selectNode(id))
      })
      expect(input).toHaveFocus()
    }
  })
})
