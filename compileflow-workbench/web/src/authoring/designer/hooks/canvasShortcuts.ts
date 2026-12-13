import type { TFunction } from 'i18next'

import type { ShortcutConfig } from './useKeyboardShortcuts'

type CanvasShortcutId =
  'delete' | 'duplicate' | 'select-all' | 'zoom-in' | 'zoom-out' | 'zoom-fit' | 'search' | 'help'
type ShortcutBinding = Pick<ShortcutConfig, 'key' | 'ctrl' | 'shift' | 'alt'>

interface CanvasShortcutDefinition {
  key: CanvasShortcutId
  category: 'edit' | 'canvas' | 'nav' | 'other'
  shortcut: string
  descriptionKey: string
  bindings: readonly ShortcutBinding[]
}

export const CANVAS_SHORTCUTS: readonly CanvasShortcutDefinition[] = [
  {
    key: 'delete',
    category: 'edit',
    shortcut: 'Delete',
    descriptionKey: 'designer.shortcuts.item.delete',
    bindings: [{ key: 'Delete' }],
  },
  {
    key: 'duplicate',
    category: 'edit',
    shortcut: 'Ctrl+D',
    descriptionKey: 'designer.shortcuts.item.duplicate',
    bindings: [{ key: 'd', ctrl: true }],
  },
  {
    key: 'select-all',
    category: 'edit',
    shortcut: 'Ctrl+A',
    descriptionKey: 'designer.shortcuts.item.selectAll',
    bindings: [{ key: 'a', ctrl: true }],
  },
  {
    key: 'zoom-in',
    category: 'canvas',
    shortcut: 'Ctrl+Plus / Ctrl+=',
    descriptionKey: 'designer.shortcuts.item.zoomIn',
    bindings: [
      { key: '+', ctrl: true },
      { key: '+', ctrl: true, shift: true },
      { key: '=', ctrl: true },
    ],
  },
  {
    key: 'zoom-out',
    category: 'canvas',
    shortcut: 'Ctrl+Minus',
    descriptionKey: 'designer.shortcuts.item.zoomOut',
    bindings: [{ key: '-', ctrl: true }],
  },
  {
    key: 'zoom-fit',
    category: 'canvas',
    shortcut: 'Ctrl+0',
    descriptionKey: 'designer.shortcuts.item.zoomFit',
    bindings: [{ key: '0', ctrl: true }],
  },
  {
    key: 'search',
    category: 'nav',
    shortcut: 'Ctrl+F',
    descriptionKey: 'designer.shortcuts.item.search',
    bindings: [{ key: 'f', ctrl: true }],
  },
  {
    key: 'help',
    category: 'other',
    shortcut: 'Ctrl+/',
    descriptionKey: 'designer.shortcuts.item.help',
    bindings: [{ key: '/', ctrl: true }],
  },
]

export function createCanvasShortcuts(
  handlers: Record<CanvasShortcutId, () => void>,
  t: TFunction,
  available: boolean
): ShortcutConfig[] {
  return CANVAS_SHORTCUTS.flatMap((command) =>
    command.bindings.map((binding, index) => ({
      ...binding,
      id: command.key + '-' + index,
      handler: handlers[command.key],
      description: t(command.descriptionKey),
      disabled: !available && command.key !== 'help',
    }))
  )
}
