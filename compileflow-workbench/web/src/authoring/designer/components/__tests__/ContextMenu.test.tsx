import { act, cleanup, createEvent, fireEvent, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import i18n, { i18nReady } from '@/shared/i18n'
import { renderWithAntd } from '@/test/renderWithAntd'

import { useKeyboardShortcuts } from '../../hooks/useKeyboardShortcuts'
import ContextMenu from '../ContextMenu'

const position = { x: 100, y: 100 }

function Harness({
  onDelete = vi.fn(),
  onEdit = vi.fn(),
  onInsert = vi.fn(),
  backgroundDelete = vi.fn(),
  backgroundUndo = vi.fn(),
  insert = false,
  location = position,
}: {
  onDelete?: () => void
  onEdit?: () => void
  onInsert?: (type: string) => void
  backgroundDelete?: () => void
  backgroundUndo?: () => void
  insert?: boolean
  location?: { x: number; y: number }
}) {
  const [open, setOpen] = useState(false)
  useKeyboardShortcuts([
    { id: 'delete', key: 'Delete', handler: backgroundDelete, description: 'Delete selection' },
    { id: 'undo', key: 'z', ctrl: true, handler: backgroundUndo, description: 'Undo document' },
  ])
  return (
    <>
      <button type="button">Previous action</button>
      <button type="button" onClick={() => setOpen(true)}>
        Open menu
      </button>
      <input aria-label="Outside input" />
      <ContextMenu
        visible={open}
        position={location}
        menuType="edge"
        onClose={() => setOpen(false)}
        onEdit={onEdit}
        onDelete={onDelete}
        onInsert={onInsert}
        insertOptions={
          insert
            ? [
                { type: 'autoTask', label: '自动任务' },
                { type: 'scriptTask', label: '脚本任务' },
              ]
            : []
        }
      />
    </>
  )
}

function press(element: HTMLElement, key: string, which: number) {
  const event = createEvent.keyDown(element, {
    key,
    code: key,
    which,
    keyCode: which,
    cancelable: true,
  })
  fireEvent(element, event)
  return event
}

async function openMenu() {
  await userEvent.click(screen.getByRole('button', { name: 'Open menu' }))
  return screen.findByRole('menu')
}

function item(name: string) {
  return screen.getByRole('menuitem', { name: new RegExp(name) })
}

beforeEach(async () => {
  await i18nReady
  await i18n.changeLanguage('zh')
  // jsdom has no layout; rc-menu checks visibility before choosing arrow destinations.
  vi.spyOn(HTMLElement.prototype, 'offsetParent', 'get').mockImplementation(function (
    this: HTMLElement
  ) {
    return this.getAttribute('role') === 'menuitem' &&
      !this.closest('[hidden], [style*="display: none"]')
      ? this.parentElement
      : null
  })
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('ContextMenu keyboard ownership', () => {
  it('focuses the menu and keeps document Delete and Undo outside its command scope', async () => {
    const backgroundDelete = vi.fn()
    const backgroundUndo = vi.fn()
    renderWithAntd(<Harness backgroundDelete={backgroundDelete} backgroundUndo={backgroundUndo} />)
    const menu = await openMenu()
    await waitFor(() => expect(item('连接线属性')).toHaveFocus())
    await userEvent.keyboard('{Delete}{Control>}z{/Control}')
    expect(backgroundDelete).not.toHaveBeenCalled()
    expect(backgroundUndo).not.toHaveBeenCalled()
    expect(menu).toBeInTheDocument()
  })

  it('uses arrows and Enter for the context target and consumes native Enter activation', async () => {
    const onDelete = vi.fn()
    const backgroundDelete = vi.fn()
    renderWithAntd(<Harness onDelete={onDelete} backgroundDelete={backgroundDelete} />)
    await openMenu()
    await waitFor(() => expect(item('连接线属性')).toHaveFocus())
    press(item('连接线属性'), 'ArrowDown', 40)
    await waitFor(() => expect(item('删除连线')).toHaveFocus())
    const enter = press(item('删除连线'), 'Enter', 13)
    expect(enter.defaultPrevented).toBe(true)
    expect(onDelete).toHaveBeenCalledTimes(1)
    expect(backgroundDelete).not.toHaveBeenCalled()
    expect(screen.queryByRole('menu')).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Open menu' })).toHaveFocus()
  })

  it('restores the opening control after Escape', async () => {
    renderWithAntd(<Harness />)
    await openMenu()
    await waitFor(() => expect(item('连接线属性')).toHaveFocus())
    press(item('连接线属性'), 'Escape', 27)
    expect(screen.queryByRole('menu')).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Open menu' })).toHaveFocus()
  })

  it('keeps focus on an outside input clicked to dismiss the menu', async () => {
    renderWithAntd(<Harness />)
    await openMenu()
    await waitFor(() => expect(item('连接线属性')).toHaveFocus())
    await userEvent.click(screen.getByRole('textbox', { name: 'Outside input' }))
    expect(screen.queryByRole('menu')).not.toBeInTheDocument()
    expect(screen.getByRole('textbox', { name: 'Outside input' })).toHaveFocus()
  })

  it('does not override the focus destination of the chosen action', async () => {
    const onEdit = () => screen.getByRole('textbox', { name: 'Outside input' }).focus()
    renderWithAntd(<Harness onEdit={onEdit} />)
    await openMenu()
    await waitFor(() => expect(item('连接线属性')).toHaveFocus())
    const enter = press(item('连接线属性'), 'Enter', 13)
    expect(enter.defaultPrevented).toBe(true)
    expect(screen.queryByRole('menu')).not.toBeInTheDocument()
    expect(screen.getByRole('textbox', { name: 'Outside input' })).toHaveFocus()
  })

  it.each([false, true])(
    'dismisses on Tab and follows normal focus order (shift=%s)',
    async (shift) => {
      renderWithAntd(<Harness />)
      await openMenu()
      await waitFor(() => expect(item('连接线属性')).toHaveFocus())
      await userEvent.tab({ shift })
      expect(screen.queryByRole('menu')).not.toBeInTheDocument()
      expect(
        shift
          ? screen.getByRole('button', { name: 'Previous action' })
          : screen.getByRole('textbox', { name: 'Outside input' })
      ).toHaveFocus()
    }
  )

  it('keeps native inline submenu navigation and activates its selected insertion', async () => {
    const onInsert = vi.fn()
    renderWithAntd(<Harness insert onInsert={onInsert} />)
    await openMenu()
    const parent = item('在连线上插入节点')
    await waitFor(() => expect(parent).toHaveFocus())
    press(parent, 'Enter', 13)
    const child = await screen.findByRole('menuitem', { name: '自动任务' })
    press(parent, 'ArrowDown', 40)
    await waitFor(() => expect(child).toHaveFocus())
    const enter = press(child, 'Enter', 13)
    expect(enter.defaultPrevented).toBe(true)
    expect(onInsert).toHaveBeenCalledExactlyOnceWith('autoTask')
    expect(screen.queryByRole('menu')).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Open menu' })).toHaveFocus()
  })

  it('keeps a hovered leaf and its Enter action on the same focused item', async () => {
    const onDelete = vi.fn()
    renderWithAntd(<Harness insert onDelete={onDelete} />)
    await openMenu()
    await waitFor(() => expect(item('在连线上插入节点')).toHaveFocus())
    await userEvent.hover(item('删除连线'))
    expect(item('删除连线')).toHaveFocus()
    expect(item('删除连线')).toHaveClass('ant-menu-item-active')
    const enter = press(item('删除连线'), 'Enter', 13)
    expect(enter.defaultPrevented).toBe(true)
    expect(onDelete).toHaveBeenCalledTimes(1)
    expect(screen.queryByRole('menu')).not.toBeInTheDocument()
  })

  it('keeps hovered submenu titles, Home and Enter aligned with keyboard focus', async () => {
    const onInsert = vi.fn()
    renderWithAntd(<Harness insert onInsert={onInsert} />)
    await openMenu()
    const parent = item('在连线上插入节点')
    await waitFor(() => expect(parent).toHaveFocus())
    await userEvent.hover(item('连接线属性'))
    expect(item('连接线属性')).toHaveFocus()
    await userEvent.hover(parent)
    expect(parent).toHaveFocus()
    await userEvent.hover(item('连接线属性'))
    press(item('连接线属性'), 'Home', 36)
    await waitFor(() => expect(parent).toHaveFocus())
    press(parent, 'Enter', 13)
    const child = await screen.findByRole('menuitem', { name: '自动任务' })
    press(parent, 'ArrowDown', 40)
    await waitFor(() => expect(child).toHaveFocus())
    const enter = press(child, 'Enter', 13)
    expect(enter.defaultPrevented).toBe(true)
    expect(onInsert).toHaveBeenCalledExactlyOnceWith('autoTask')
    expect(screen.queryByRole('menu')).not.toBeInTheDocument()
  })

  it('repositions a growing submenu inside the viewport and releases its observer', async () => {
    let height = 145.5
    const observers: Array<{
      target?: Element
      callback: ResizeObserverCallback
      disconnect: ReturnType<typeof vi.fn>
    }> = []
    class Observer {
      target?: Element
      callback: ResizeObserverCallback
      disconnect = vi.fn()
      constructor(callback: ResizeObserverCallback) {
        this.callback = callback
        observers.push(this)
      }
      observe(target: Element) {
        this.target = target
      }
      unobserve() {}
    }
    vi.stubGlobal('ResizeObserver', Observer)
    vi.stubGlobal('innerWidth', 1560)
    vi.stubGlobal('innerHeight', 980)
    const original = HTMLElement.prototype.getBoundingClientRect
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (
      this: HTMLElement
    ) {
      return this.style.position === 'fixed' ? new DOMRect(0, 0, 240, height) : original.call(this)
    })
    renderWithAntd(<Harness insert location={{ x: 922, y: 745 }} />)
    await openMenu()
    const container = screen.getByRole('menu').parentElement!
    expect(container.style.top).toBe('745px')
    const observer = observers.find((candidate) => candidate.target === container)
    expect(observer).toBeDefined()
    height = 339.5
    act(() => observer!.callback([], observer as unknown as ResizeObserver))
    expect(container.style.top).toBe('632.5px')
    expect(Number.parseFloat(container.style.top) + height).toBe(972)
    await userEvent.keyboard('{Escape}')
    expect(observer!.disconnect).toHaveBeenCalledTimes(1)
  })
})
