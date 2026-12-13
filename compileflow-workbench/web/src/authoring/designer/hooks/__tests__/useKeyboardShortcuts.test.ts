import { fireEvent, renderHook } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

import { createDesignerShortcuts, useKeyboardShortcuts } from '../useKeyboardShortcuts'

describe('designer shortcut editing boundaries', () => {
  it.each(['input', 'textarea', 'select', 'contenteditable', 'monaco'])(
    'saves from %s while leaving text undo and copy to the editor',
    (kind) => {
      const handlers = {
        onSave: vi.fn(),
        onUndo: vi.fn(),
        onRedo: vi.fn(),
        onCopy: vi.fn(),
        onPaste: vi.fn(),
      }
      renderHook(() => useKeyboardShortcuts(createDesignerShortcuts(handlers)))
      const container = document.createElement('div')
      const target = document.createElement(
        kind === 'contenteditable' ? 'div' : kind === 'monaco' ? 'textarea' : kind
      )
      if (kind === 'contenteditable') target.setAttribute('contenteditable', 'true')
      if (kind === 'monaco') container.className = 'monaco-editor'
      container.append(target)
      document.body.append(container)
      try {
        expect(fireEvent.keyDown(target, { key: 's', ctrlKey: true })).toBe(false)
        expect(fireEvent.keyDown(target, { key: 's', metaKey: true })).toBe(false)
        expect(handlers.onSave).toHaveBeenCalledTimes(2)
        expect(fireEvent.keyDown(target, { key: 'z', ctrlKey: true })).toBe(true)
        expect(fireEvent.keyDown(target, { key: 'c', metaKey: true })).toBe(true)
        expect(handlers.onUndo).not.toHaveBeenCalled()
        expect(handlers.onCopy).not.toHaveBeenCalled()
      } finally {
        container.remove()
      }
    }
  )

  it.each(['dialog', 'alertdialog', 'menu', 'listbox'])(
    'keeps document save outside the active %s scope',
    (role) => {
      const onSave = vi.fn()
      renderHook(() =>
        useKeyboardShortcuts(
          createDesignerShortcuts({
            onSave,
            onUndo: vi.fn(),
            onRedo: vi.fn(),
            onCopy: vi.fn(),
            onPaste: vi.fn(),
          })
        )
      )
      const overlay = document.createElement('div')
      overlay.setAttribute('role', role)
      const input = document.createElement('input')
      overlay.append(input)
      document.body.append(overlay)
      try {
        expect(fireEvent.keyDown(input, { key: 's', ctrlKey: true })).toBe(true)
        expect(onSave).not.toHaveBeenCalled()
      } finally {
        overlay.remove()
      }
    }
  )

  it.each(['true', '', 'plaintext-only'])(
    'leaves nested contenteditable=%s editing to the browser',
    (contentEditable) => {
      const handler = vi.fn()
      renderHook(() =>
        useKeyboardShortcuts([{ id: 'delete', key: 'Delete', description: 'Delete node', handler }])
      )
      const editor = document.createElement('div')
      editor.setAttribute('contenteditable', contentEditable)
      const text = document.createElement('span')
      editor.append(text)
      document.body.append(editor)
      try {
        fireEvent.keyDown(text, { key: 'Delete' })
        expect(handler).not.toHaveBeenCalled()
      } finally {
        editor.remove()
      }
    }
  )

  it.each(['dialog', 'alertdialog'])(
    'does not dispatch canvas shortcuts from focused SVG controls in a %s',
    (role) => {
      const handler = vi.fn()
      renderHook(() =>
        useKeyboardShortcuts([{ id: 'delete', key: 'Delete', description: 'Delete node', handler }])
      )
      const dialog = document.createElement('div')
      dialog.setAttribute('role', role)
      const icon = document.createElementNS('http://www.w3.org/2000/svg', 'svg')
      icon.setAttribute('tabindex', '0')
      dialog.append(icon)
      document.body.append(dialog)
      try {
        fireEvent.keyDown(icon, { key: 'Delete' })
        expect(handler).not.toHaveBeenCalled()
        dialog.remove()
        document.body.append(icon)
        fireEvent.keyDown(icon, { key: 'Delete' })
        expect(handler).toHaveBeenCalledOnce()
      } finally {
        icon.remove()
        dialog.remove()
      }
    }
  )

  it('does not dispatch designer actions during IME composition', () => {
    const handler = vi.fn()
    renderHook(() =>
      useKeyboardShortcuts([{ id: 'delete', key: 'Delete', description: 'Delete node', handler }])
    )

    fireEvent.keyDown(window, { key: 'Delete', isComposing: true })

    expect(handler).not.toHaveBeenCalled()
    fireEvent.keyDown(window, { key: 'Delete' })
    expect(handler).toHaveBeenCalledOnce()
  })
  it.each(['menu', 'listbox', 'combobox'])(
    'does not delete graph elements from a focused %s',
    (role) => {
      const handler = vi.fn()
      renderHook(() =>
        useKeyboardShortcuts([{ id: 'delete', key: 'Delete', description: 'Delete', handler }])
      )
      const parent = document.createElement('div')
      parent.setAttribute('role', role)
      const item = document.createElement('span')
      parent.append(item)
      document.body.append(parent)
      try {
        fireEvent.keyDown(item, { key: 'Delete' })
        expect(handler).not.toHaveBeenCalled()
      } finally {
        parent.remove()
      }
    }
  )
})
