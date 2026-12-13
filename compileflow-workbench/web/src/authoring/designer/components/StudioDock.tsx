import { ExpandOutlined, CompressOutlined } from '@ant-design/icons'
import type { PointerEvent } from 'react'
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { paginateResults } from '@/shared/components/resultPagination'
import {
  buildNodeSearchIndex,
  matchNodeSearch,
  type NodeSearchEntry,
} from '@/shared/processes/presentation/nodeSearchIndex'
import type { ProcessNode, UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { revealGraphCell } from '../canvas/graphViewport'
import { useDesignerContext } from '../context'
import { openRightPanelTab, selectNode, selectSelectedNodeId } from '../store/uiSlice'

import { ResultPager } from './ResultPager'
import { clampDockWidth, DOCK_WIDTH_LIMITS, type DockSide } from './studioLayoutPolicy'

export type StudioExplorerView = 'nodes' | 'outline'
const DOCK_WIDTH_STORAGE = 'compileflow:studio-dock-widths'
const OUTLINE_PAGE_SIZE = 100

function readDockWidth(side: DockSide, fallback: number) {
  try {
    const stored = localStorage.getItem(DOCK_WIDTH_STORAGE + ':' + side)
    const value = stored === null ? fallback : Number(stored)
    return Number.isFinite(value) ? clampDockWidth(side, value) : fallback
  } catch {
    return fallback
  }
}

export function useDockWidth(side: DockSide, fallback: number) {
  const [width, setWidth] = useState(() => readDockWidth(side, fallback))
  useEffect(() => {
    try {
      localStorage.setItem(DOCK_WIDTH_STORAGE + ':' + side, String(width))
    } catch {
      // Storage may be unavailable; the panel remains fully usable.
    }
  }, [side, width])
  return [width, setWidth] as const
}

export function StudioFocusButton({ active, onClick }: { active: boolean; onClick: () => void }) {
  const { t } = useTranslation()
  return (
    <button
      type="button"
      className="studio-focus-toggle"
      aria-pressed={active}
      onClick={onClick}
      title={t('studio.focus')}
      aria-label={t('studio.focus')}
    >
      {active ? <CompressOutlined aria-hidden="true" /> : <ExpandOutlined aria-hidden="true" />}
      <span>{t('studio.focus')}</span>
    </button>
  )
}

function OutlineItem({
  entry,
  active,
  onSelect,
}: {
  entry: NodeSearchEntry<ProcessNode>
  active: boolean
  onSelect: (nodeId: string) => void
}) {
  const { node, label, kind, scope, depth } = entry
  return (
    <li className="studio-outline-item">
      <button
        type="button"
        className="studio-outline-row"
        aria-pressed={active}
        onClick={() => onSelect(node.id)}
        style={{ paddingInlineStart: 10 + Math.min(depth, 4) * 10 }}
        title={scope ? scope + ' / ' + label : label}
      >
        <span className="studio-outline-glyph" aria-hidden="true">
          {depth ? '↳' : '◇'}
        </span>
        <span className="studio-outline-copy">
          <strong>{label}</strong>
          <small>
            {scope ? scope + ' · ' : ''}
            {kind}
          </small>
        </span>
      </button>
    </li>
  )
}

export function StudioOutline({
  definition,
  compact,
}: {
  definition: UnifiedProcessDefinition
  compact: boolean
}) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const { graphRef } = useDesignerContext()
  const selected = useAppSelector(selectSelectedNodeId)
  const [query, setQuery] = useState('')
  const outline = useMemo(
    () => buildNodeSearchIndex<ProcessNode>(definition.nodes, t),
    [definition.nodes, t]
  )
  const matching = useMemo(() => matchNodeSearch(outline, query), [outline, query])
  const [page, setPage] = useState(0)
  const scrollRef = useRef<HTMLElement>(null)
  const followedSelection = useRef<string | null>(null)
  const pendingSelection = useRef<string | null>(null)
  const resultPage = paginateResults(matching, page, OUTLINE_PAGE_SIZE)

  useLayoutEffect(() => {
    if (selected !== followedSelection.current) {
      followedSelection.current = selected
      pendingSelection.current = selected
    }
    const target = pendingSelection.current
    if (!target) return
    const index = matching.findIndex((entry) => entry.node.id === target)
    if (index < 0) {
      // Keep an explicit outline filter even when it excludes the selected node.
      pendingSelection.current = null
      return
    }
    const targetPage = Math.floor(index / OUTLINE_PAGE_SIZE)
    if (resultPage.page !== targetPage) {
      setPage(targetPage)
      if (scrollRef.current) scrollRef.current.scrollTop = 0
      return
    }
    const container = scrollRef.current
    const row = container?.querySelector<HTMLElement>('[aria-pressed="true"]')
    if (!container || !row) return
    pendingSelection.current = null
    const viewport = container.getBoundingClientRect()
    const top = viewport.top + container.clientTop
    const bottom = top + container.clientHeight
    const bounds = row.getBoundingClientRect()
    if (bounds.top < top) {
      container.scrollTop = Math.floor(container.scrollTop + bounds.top - top)
    } else if (bounds.bottom > bottom) {
      container.scrollTop = Math.ceil(container.scrollTop + bounds.bottom - bottom)
    }
  }, [matching, resultPage.page, selected])

  const changePage = (next: number) => {
    setPage(next)
    scrollRef.current?.scrollTo({ top: 0 })
  }
  const locate = (id: string) => {
    dispatch(selectNode(id))
    dispatch(openRightPanelTab({ tab: 'properties', collapseLeft: compact }))
    const graph = graphRef.current
    const cell = graph?.getCellById(id)
    if (graph && cell) revealGraphCell(graph, cell)
  }
  return (
    <section ref={scrollRef} className="studio-outline" aria-label={t('studio.outline')}>
      <header>
        <strong>{t('studio.outline')}</strong>
        <small>{outline.length}</small>
      </header>
      <div className="studio-outline-search">
        <input
          aria-label={t('studio.searchOutline')}
          placeholder={t('studio.searchOutline')}
          value={query}
          onChange={(event) => {
            setQuery(event.target.value)
            changePage(0)
          }}
        />
      </div>
      <ul>
        {resultPage.items.map((item) => (
          <OutlineItem
            key={item.node.id}
            entry={item}
            active={selected === item.node.id}
            onSelect={locate}
          />
        ))}
      </ul>
      {!matching.length && <p className="studio-outline-empty">{t('studio.noElements')}</p>}
      <ResultPager {...resultPage} total={matching.length} onChange={changePage} />
    </section>
  )
}

export function DockResizeHandle({
  side,
  width,
  maxWidth,
  onResize,
}: {
  side: DockSide
  width: number
  maxWidth: number
  onResize: (width: number) => void
}) {
  const { t } = useTranslation()
  const drag = useRef<{ x: number; width: number } | null>(null)
  const [min] = DOCK_WIDTH_LIMITS[side]
  const max = Math.max(min, maxWidth)
  const change = (value: number) => onResize(Math.min(max, clampDockWidth(side, value)))
  const start = (event: PointerEvent<HTMLDivElement>) => {
    if (event.button !== 0) return
    event.preventDefault()
    event.currentTarget.focus()
    event.currentTarget.setPointerCapture(event.pointerId)
    drag.current = { x: event.clientX, width }
  }
  return (
    <div
      className={`studio-dock-resize studio-dock-resize--${side}`}
      role="separator"
      tabIndex={0}
      aria-orientation="vertical"
      aria-controls={`studio-dock-${side}`}
      aria-label={t(side === 'left' ? 'studio.resizeExplorer' : 'studio.resizeInspector')}
      aria-valuemin={min}
      aria-valuemax={max}
      aria-valuenow={width}
      onPointerDown={start}
      onPointerMove={(event) => {
        if (drag.current)
          change(drag.current.width + (event.clientX - drag.current.x) * (side === 'left' ? 1 : -1))
      }}
      onPointerUp={() => {
        drag.current = null
      }}
      onPointerCancel={() => {
        drag.current = null
      }}
      onLostPointerCapture={() => {
        drag.current = null
      }}
      onKeyDown={(event) => {
        if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
          event.preventDefault()
          change(width + (event.key === 'ArrowRight' ? 16 : -16) * (side === 'left' ? 1 : -1))
        } else if (event.key === 'Home' || event.key === 'End') {
          event.preventDefault()
          change(event.key === 'Home' ? min : max)
        }
      }}
    />
  )
}
