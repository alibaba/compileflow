import { NodeIndexOutlined, SearchOutlined } from '@ant-design/icons'
import type { InputRef } from 'antd'
import { Empty, Input, Space, Tag } from 'antd'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { LocalizedModal as Modal } from '@/shared/components/LocalizedModal'
import { paginateResults } from '@/shared/components/resultPagination'
import { useEscapeToClose } from '@/shared/hooks/useEscapeToClose'
import {
  buildNodeSearchIndex,
  matchNodeSearch,
  normalizeNodeQuery,
  type NodeSearchEntry,
} from '@/shared/processes/presentation/nodeSearchIndex'
import type { BaseNode } from '@/shared/processes/types/flowDefinition'

import { revealGraphCell } from '../canvas/graphViewport'
import { useDesignerContext } from '../context'
import { selectNodes } from '../store/editorSlice'
import { openRightPanelTab, selectNode, selectShowSearch, togglePanel } from '../store/uiSlice'

import { ResultPager } from './ResultPager'

import './DesignerSurfaces.css'
import './NodeSearch.css'

const { Search } = Input

const NODE_TYPE_COLORS: Record<string, string> = {
  start: 'green',
  end: 'red',
  autoTask: 'blue',
  scriptTask: 'purple',
  exclusive: 'orange',
  parallel: 'cyan',
  inclusive: 'geekblue',
  subBpm: 'purple',
  bpmCall: 'magenta',
  while: 'volcano',
  foreach: 'magenta',
  waitTask: 'gold',
  timerTask: 'gold',
  break: 'volcano',
  continue: 'volcano',
  note: 'default',
}

interface NodeSearchTitleProps {
  count: number
}

interface NodeSearchResultsProps {
  entries: readonly NodeSearchEntry<BaseNode>[]
  query: string
  onSelectNode: (nodeId: string) => void
}

const getNodeTypeColor = (type: string): string => NODE_TYPE_COLORS[type] || 'default'

function NodeSearchTitle({ count }: NodeSearchTitleProps) {
  const { t } = useTranslation()

  return (
    <Space>
      <SearchOutlined />
      <span>{t('designer.nodeSearch.title')}</span>
      <span style={{ fontSize: 12, color: 'var(--color-text-tertiary)', fontWeight: 'normal' }}>
        {t('designer.nodeSearch.total', { count })}
      </span>
    </Space>
  )
}

function NodeSearchTips() {
  const { t } = useTranslation()

  return (
    <div className="node-search-tips">
      <p className="node-search-tips-title">{t('designer.nodeSearch.tipsTitle')}</p>
      <ul style={{ marginLeft: 20, marginBottom: 0 }}>
        <li>{t('designer.nodeSearch.tip1')}</li>
        <li>{t('designer.nodeSearch.tip2')}</li>
        <li>{t('designer.nodeSearch.tip3')}</li>
        <li>{t('designer.nodeSearch.tip4')}</li>
      </ul>
    </div>
  )
}

function NodeSearchIdleState() {
  const { t } = useTranslation()

  return (
    <div className="node-search-empty">
      <SearchOutlined style={{ fontSize: 48, marginBottom: 16 }} />
      <div>{t('designer.nodeSearch.startHint')}</div>
      <div className="node-search-empty-hint">{t('designer.nodeSearch.startSubhint')}</div>
    </div>
  )
}

function NodeSearchResultItem({
  entry,
  onSelectNode,
}: {
  entry: NodeSearchEntry<BaseNode>
  onSelectNode: (nodeId: string) => void
}) {
  const { t } = useTranslation()
  const { node, label, kind, scope } = entry

  return (
    <li>
      <button
        type="button"
        className="node-search-result-item"
        onClick={() => onSelectNode(node.id)}
      >
        <NodeIndexOutlined
          className="node-search-result-icon"
          aria-hidden="true"
          style={{ fontSize: 20, color: 'var(--color-primary)' }}
        />
        <div className="node-search-result-content">
          <div className="node-search-result-title">
            <Space>
              <span style={{ fontWeight: 500 }}>{label}</span>
              <Tag color={getNodeTypeColor(node.type)}>{kind}</Tag>
            </Space>
          </div>
          <div className="node-search-result-description">
            <Space vertical size={4} style={{ width: '100%' }}>
              <div className="node-search-meta-text">
                {t('designer.nodeSearch.nodeId')}:{' '}
                <code className="node-search-meta-code">{node.id}</code>
              </div>
              {scope && <div className="node-search-meta-text">{scope}</div>}
              <div className="node-search-meta-text">
                {t('designer.nodeSearch.position')}: ({node.position.x}, {node.position.y})
              </div>
            </Space>
          </div>
        </div>
      </button>
    </li>
  )
}

function NodeSearchResults({ entries, query, onSelectNode }: NodeSearchResultsProps) {
  const { t } = useTranslation()

  if (!query) return <NodeSearchIdleState />
  if (entries.length === 0) {
    return (
      <Empty
        description={t('designer.nodeSearch.noResults')}
        image={Empty.PRESENTED_IMAGE_SIMPLE}
      />
    )
  }

  return (
    <ul className="node-search-result-list">
      {entries.map((entry) => (
        <NodeSearchResultItem key={entry.node.id} entry={entry} onSelectNode={onSelectNode} />
      ))}
    </ul>
  )
}

function NodeSearch({ collapseLeft }: { collapseLeft: boolean }) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const { graphRef } = useDesignerContext()
  const nodes = useAppSelector(selectNodes)
  const showSearch = useAppSelector(selectShowSearch)
  const [searchQuery, setSearchQuery] = useState('')
  const [page, setPage] = useState(0)
  const resultsRef = useRef<HTMLDivElement>(null)
  const inputRef = useRef<InputRef | null>(null)
  const focusTimer = useRef<number | undefined>(undefined)
  const handleClose = useCallback(() => dispatch(togglePanel('showSearch')), [dispatch])
  useEscapeToClose(showSearch, handleClose)

  const normalizedQuery = normalizeNodeQuery(searchQuery)
  const index = useMemo(
    () => (showSearch ? buildNodeSearchIndex<BaseNode>(nodes, t) : []),
    [nodes, t, showSearch]
  )
  const entries = useMemo(
    () => (normalizedQuery ? matchNodeSearch(index, normalizedQuery) : []),
    [index, normalizedQuery]
  )
  const resultPage = paginateResults(entries, page, 60)
  const changePage = (next: number) => {
    setPage(next)
    resultsRef.current?.scrollTo({ top: 0 })
  }

  useEffect(() => {
    if (focusTimer.current !== undefined) clearTimeout(focusTimer.current)
    if (showSearch) {
      focusTimer.current = window.setTimeout(() => {
        focusTimer.current = undefined
        inputRef.current?.focus()
      }, 100)
    } else {
      setSearchQuery('')
      setPage(0)
    }
    return () => {
      if (focusTimer.current !== undefined) clearTimeout(focusTimer.current)
    }
  }, [showSearch])

  const handleSelectNode = useCallback(
    (nodeId: string) => {
      dispatch(selectNode(nodeId))
      dispatch(openRightPanelTab({ tab: 'properties', collapseLeft }))

      const graph = graphRef.current
      const cell = graph?.getCellById(nodeId)
      if (graph && cell) revealGraphCell(graph, cell)

      dispatch(togglePanel('showSearch'))
    },
    [collapseLeft, dispatch, graphRef]
  )

  const handleSearch = (value: string) => {
    const term = normalizeNodeQuery(value)
    if (!term) return
    // A complete ID takes precedence over partial name or ancestor matches.
    // Never pick an arbitrary node when a query is ambiguous.
    const matches = matchNodeSearch(index, term)
    const exact = matches.find((entry) => entry.node.id === value.trim())
    const target = exact ?? (matches.length === 1 ? matches[0] : undefined)
    if (target) handleSelectNode(target.node.id)
  }

  return (
    <Modal
      title={<NodeSearchTitle count={nodes?.length || 0} />}
      open={showSearch}
      onCancel={handleClose}
      footer={null}
      width={600}
      className="designer-surface-modal"
      destroyOnHidden
    >
      <div style={{ marginBottom: 16 }}>
        <Search
          ref={inputRef}
          placeholder={t('designer.nodeSearch.placeholder')}
          value={searchQuery}
          onChange={(event) => {
            setSearchQuery(event.target.value)
            changePage(0)
          }}
          allowClear
          onSearch={handleSearch}
          onKeyDown={(event) => {
            if (event.key !== 'ArrowDown' || !resultPage.items.length) return
            event.preventDefault()
            resultsRef.current
              ?.querySelector<HTMLButtonElement>('.node-search-result-item')
              ?.focus()
          }}
          size="large"
          enterButton
          aria-label={t('designer.nodeSearch.title')}
        />
      </div>

      <div className="node-search-results-container" ref={resultsRef}>
        <NodeSearchResults
          entries={resultPage.items}
          query={normalizedQuery}
          onSelectNode={handleSelectNode}
        />
      </div>

      <ResultPager {...resultPage} total={entries.length} onChange={changePage} />
      <NodeSearchTips />
    </Modal>
  )
}

export default NodeSearch
