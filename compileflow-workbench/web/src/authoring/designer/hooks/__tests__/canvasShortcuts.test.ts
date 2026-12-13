import type { TFunction } from 'i18next'
import { describe, expect, it, vi } from 'vitest'

import { buildShortcutItems } from '../../components/keyboardShortcutsData'
import { CANVAS_SHORTCUTS, createCanvasShortcuts } from '../canvasShortcuts'

const t = ((key: string) => key) as TFunction
const handlers = {
  delete: vi.fn(),
  duplicate: vi.fn(),
  'select-all': vi.fn(),
  'zoom-in': vi.fn(),
  'zoom-out': vi.fn(),
  'zoom-fit': vi.fn(),
  search: vi.fn(),
  help: vi.fn(),
}

describe('canvas command registration and help', () => {
  it('describes every implemented canvas command exactly once', () => {
    const items = buildShortcutItems(t)
    for (const definition of CANVAS_SHORTCUTS) {
      const matches = items.filter((item) => item.key === definition.key)
      expect(matches).toHaveLength(1)
      expect(matches[0]).toMatchObject({
        shortcut: definition.shortcut,
        descriptionKey: definition.descriptionKey,
      })
    }
    const shortcuts = createCanvasShortcuts(handlers, t, true)
    expect(shortcuts).toHaveLength(10)
    expect(shortcuts.every((item) => !item.disabled)).toBe(true)
  })
  it('disables graph shortcuts in code-only or unavailable canvas mode but retains help', () => {
    const shortcuts = createCanvasShortcuts(handlers, t, false)
    expect(shortcuts.filter((item) => !item.disabled).map((item) => item.id)).toEqual(['help-0'])
  })
})
