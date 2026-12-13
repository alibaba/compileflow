import {
  BugOutlined,
  PlusOutlined,
  CopyOutlined,
  DeleteOutlined,
  EditOutlined,
  ScissorOutlined,
  SelectOutlined,
  SnippetsOutlined,
} from '@ant-design/icons'
import type { MenuProps, MenuRef } from 'antd'
import { Menu } from 'antd'
import type { TFunction } from 'i18next'
import { type MouseEvent, type RefObject, useEffect, useLayoutEffect, useRef } from 'react'
import { createPortal } from 'react-dom'
import { useTranslation } from 'react-i18next'

import type { InsertableNodeType } from '../canvas/connectionInsertion'

interface ContextMenuPosition {
  x: number
  y: number
}

interface ContextMenuProps {
  visible: boolean
  position: ContextMenuPosition | null
  menuType: 'node' | 'edge' | 'canvas' | null
  onClose: () => void
  onEdit?: () => void
  onCopy?: () => void
  onDelete?: () => void
  onBreakpoint?: () => void
  onPaste?: () => void
  onSelectAll?: () => void
  insertOptions?: readonly { type: InsertableNodeType; label: string }[]
  onInsert?: (type: InsertableNodeType) => void
}

function closeAfterAction(
  action: (() => void) | undefined,
  onClose: () => void
): NonNullable<MenuProps['onClick']> {
  return ({ domEvent }) => {
    if (domEvent.type === 'keydown') domEvent.preventDefault()
    action?.()
    onClose()
  }
}

function focusHoveredMenuItem({ domEvent }: { domEvent: MouseEvent<HTMLElement> }) {
  // rc-menu uses the hovered item for keyboard navigation; keep real focus aligned.
  domEvent.currentTarget.focus({ preventScroll: true })
}

function withMenuItemFocus(items: MenuProps['items']): MenuProps['items'] {
  return items?.map((item) => {
    if (!item || item.type === 'divider') return item
    if ('children' in item) {
      const children = withMenuItemFocus(item.children) ?? []
      return item.type === 'group'
        ? { ...item, children }
        : { ...item, children, onTitleMouseEnter: focusHoveredMenuItem }
    }
    return { ...item, onMouseEnter: focusHoveredMenuItem }
  })
}

function buildEdgeMenuItems(
  t: TFunction,
  {
    insertOptions = [],
    onInsert,
    onClose,
    onEdit,
    onDelete,
  }: Pick<ContextMenuProps, 'insertOptions' | 'onInsert' | 'onClose' | 'onEdit' | 'onDelete'>
): MenuProps['items'] {
  return [
    ...(insertOptions.length
      ? [
          {
            key: 'insert-node',
            label: t('studio.insertNode'),
            icon: <PlusOutlined />,
            children: insertOptions.map((option) => ({
              key: 'insert-' + option.type,
              label: option.label,
              onClick: closeAfterAction(() => onInsert?.(option.type), onClose),
            })),
          },
        ]
      : []),
    {
      key: 'edit',
      label: t('designer.edge.title'),
      icon: <EditOutlined />,
      onClick: closeAfterAction(onEdit, onClose),
    },
    {
      key: 'delete',
      label: t('designer.contextMenu.deleteEdge'),
      icon: <ScissorOutlined />,
      danger: true,
      onClick: closeAfterAction(onDelete, onClose),
    },
  ]
}

function useContextMenuPosition(
  menuRef: RefObject<HTMLDivElement | null>,
  visible: boolean,
  position: ContextMenuPosition | null
) {
  useLayoutEffect(() => {
    const menu = menuRef.current
    if (!visible || !position || !menu) return
    const positionMenu = () => {
      const bounds = menu.getBoundingClientRect()
      const left = `${Math.max(8, Math.min(position.x, window.innerWidth - bounds.width - 8))}px`
      const top = `${Math.max(8, Math.min(position.y, window.innerHeight - bounds.height - 8))}px`
      if (menu.style.left !== left) menu.style.left = left
      if (menu.style.top !== top) menu.style.top = top
    }
    positionMenu()
    const observer = new ResizeObserver(positionMenu)
    observer.observe(menu)
    return () => observer.disconnect()
  }, [menuRef, visible, position])
}

function ContextMenu({
  visible,
  position,
  menuType,
  onClose,
  onEdit,
  onCopy,
  onDelete,
  onBreakpoint,
  onPaste,
  onSelectAll,
  insertOptions = [],
  onInsert,
}: ContextMenuProps) {
  const { t } = useTranslation()
  const menuRef = useRef<HTMLDivElement>(null)
  const menuControlRef = useRef<MenuRef>(null)
  const returnFocusRef = useRef<HTMLElement | null>(null)

  useContextMenuPosition(menuRef, visible && Boolean(menuType), position)

  useEffect(() => {
    const menu = menuRef.current
    if (!visible || !position || !menu) return
    const previous = document.activeElement
    returnFocusRef.current = previous instanceof HTMLElement ? previous : null
    menuControlRef.current?.focus({ preventScroll: true })

    return () => {
      const active = document.activeElement
      const target = returnFocusRef.current
      if (target?.isConnected && (menu.contains(active) || active === document.body)) {
        target.focus({ preventScroll: true })
      }
      returnFocusRef.current = null
    }
  }, [visible, position, menuType])

  useEffect(() => {
    const handleClick = (event: Event) => {
      if (
        event.type === 'click' &&
        event.target instanceof Node &&
        menuRef.current?.contains(event.target)
      )
        return
      if (visible) {
        onClose()
      }
    }
    const handleKeyDown = (event: KeyboardEvent) => {
      if (!visible) return
      if (event.key === 'Escape') {
        event.preventDefault()
        onClose()
      } else if (event.key === 'Tab') {
        // Continue native Tab order from the control that opened the menu.
        if (menuRef.current?.contains(document.activeElement)) {
          returnFocusRef.current?.focus({ preventScroll: true })
        }
        onClose()
      }
    }

    document.addEventListener('click', handleClick)
    document.addEventListener('keydown', handleKeyDown)
    window.addEventListener('resize', handleClick)
    return () => {
      document.removeEventListener('click', handleClick)
      document.removeEventListener('keydown', handleKeyDown)
      window.removeEventListener('resize', handleClick)
    }
  }, [visible, onClose])

  const nodeMenuItems: MenuProps['items'] = [
    {
      key: 'edit',
      label: t('designer.contextMenu.editProps'),
      icon: <EditOutlined />,
      onClick: closeAfterAction(onEdit, onClose),
    },
    {
      key: 'copy',
      label: t('designer.contextMenu.copy'),
      icon: <CopyOutlined />,
      onClick: closeAfterAction(onCopy, onClose),
    },
    {
      key: 'delete',
      label: t('designer.contextMenu.delete'),
      icon: <DeleteOutlined />,
      danger: true,
      onClick: closeAfterAction(onDelete, onClose),
    },
    {
      type: 'divider',
    },
    {
      key: 'breakpoint',
      label: t('designer.contextMenu.breakpoint'),
      icon: <BugOutlined />,
      onClick: closeAfterAction(onBreakpoint, onClose),
    },
  ]

  const edgeMenuItems = buildEdgeMenuItems(t, {
    insertOptions,
    onInsert,
    onClose,
    onEdit,
    onDelete,
  })

  const canvasMenuItems: MenuProps['items'] = [
    {
      key: 'paste',
      label: t('designer.contextMenu.paste'),
      icon: <SnippetsOutlined />,
      onClick: closeAfterAction(onPaste, onClose),
    },
    {
      key: 'selectAll',
      label: t('designer.contextMenu.selectAll'),
      icon: <SelectOutlined />,
      onClick: closeAfterAction(onSelectAll, onClose),
    },
  ]

  const menuItems = { node: nodeMenuItems, edge: edgeMenuItems, canvas: canvasMenuItems }

  if (!visible || !position || !menuType) return null

  return createPortal(
    <div
      ref={menuRef}
      style={{
        position: 'fixed',
        left: position.x,
        top: position.y,
        maxWidth: 'calc(100vw - 16px)',
        maxHeight: 'calc(100dvh - 16px)',
        overflow: 'auto',
        zIndex: 10000,
        boxShadow:
          '0 3px 6px -4px rgba(0, 0, 0, 0.12), 0 6px 16px 0 rgba(0, 0, 0, 0.08), 0 9px 28px 8px rgba(0, 0, 0, 0.05)',
      }}
    >
      <Menu
        ref={menuControlRef}
        mode={menuType === 'edge' && insertOptions.length ? 'inline' : 'vertical'}
        items={withMenuItemFocus(menuItems[menuType])}
        style={{ border: '1px solid var(--color-border-light)' }}
      />
    </div>,
    document.body
  )
}

export default ContextMenu
