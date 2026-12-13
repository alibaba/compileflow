import { AimOutlined, DownOutlined, FolderOpenOutlined, SnippetsOutlined } from '@ant-design/icons'
import type { Graph } from '@antv/x6'
import { Dropdown } from 'antd'
import type { TFunction } from 'i18next'
import { type Ref, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { paginateResults } from '@/shared/components/resultPagination'
import {
  buildNodeSearchIndex,
  matchNodeSearch,
} from '@/shared/processes/presentation/nodeSearchIndex'
import { nodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'
import type { ProcessNode, UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import {
  buildScopeIndex,
  fitScopeNodes,
  isScopeContainer,
  scopeForNode,
  scopePath,
  type ScopeId,
  type ScopeIndex,
} from '../canvas/scopeNavigation'
import { selectNode } from '../store/uiSlice'

import { ResultPager } from './ResultPager'

import './ScopeNavigator.css'

function label(t: TFunction, node: ProcessNode) {
  return nodeDisplayLabel(t, node.type, node.name)
}

function ScopeBreadcrumbs({
  index,
  scope,
  onBrowse,
}: {
  index: ScopeIndex
  scope: ScopeId
  onBrowse: (id: ScopeId) => void
}) {
  const { t } = useTranslation()
  const path = scopePath(index, scope)
  const stripRef = useRef<HTMLDivElement>(null)
  const currentRef = useRef<HTMLButtonElement>(null)

  useLayoutEffect(() => {
    const strip = stripRef.current
    const current = currentRef.current
    if (!strip || !current) return
    const reveal = () => {
      if (strip.clientWidth <= 0) return
      const left = strip.getBoundingClientRect().left + strip.clientLeft
      const right = left + strip.clientWidth
      const bounds = current.getBoundingClientRect()
      if (bounds.left < left || bounds.width > strip.clientWidth) {
        strip.scrollLeft += bounds.left - left
      } else if (bounds.right > right) {
        strip.scrollLeft += bounds.right - right
      }
    }
    // Reveal this path without moving the surrounding page, canvas, or keyboard focus.
    reveal()
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(reveal)
    observer.observe(strip)
    observer.observe(current)
    return () => observer.disconnect()
  }, [index, scope, t])

  return (
    <div className="studio-scope-path" ref={stripRef}>
      <button
        type="button"
        aria-current={scope === null ? 'location' : undefined}
        ref={scope === null ? currentRef : undefined}
        onClick={() => onBrowse(null)}
        title={t('studio.rootScope')}
      >
        <FolderOpenOutlined aria-hidden="true" />
        <span className="studio-scope-label">{t('studio.rootScope')}</span>
      </button>
      {path.map((node) => (
        <div className="studio-scope-segment" key={node.id}>
          <span aria-hidden="true">/</span>
          <button
            type="button"
            aria-current={node.id === scope ? 'location' : undefined}
            ref={node.id === scope ? currentRef : undefined}
            onClick={() => onBrowse(node.id)}
            title={label(t, node)}
          >
            <span className="studio-scope-label">{label(t, node)}</span>
          </button>
        </div>
      ))}
    </div>
  )
}

function ScopeChildren({
  nodes,
  index,
  onLocate,
  triggerRef,
}: {
  nodes: readonly ProcessNode[]
  index: ScopeIndex
  triggerRef: Ref<HTMLButtonElement>
  onLocate: (node: ProcessNode) => void
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const [query, setQuery] = useState('')
  const [page, setPage] = useState(0)
  const entries = useMemo(() => (open ? buildNodeSearchIndex(nodes, t) : []), [nodes, t, open])
  const matching = useMemo(() => matchNodeSearch(entries, query), [entries, query])
  const resultPage = paginateResults(matching, page, 60)
  const changeOpen = (value: boolean) => {
    setOpen(value)
    if (!value) {
      setQuery('')
      setPage(0)
    }
  }

  return (
    <Dropdown
      trigger={['click']}
      open={open}
      onOpenChange={changeOpen}
      popupRender={(menu) => (
        <div className="studio-scope-popup">
          {nodes.length > 60 && (
            <input
              className="studio-scope-filter"
              aria-label={t('studio.searchScope')}
              placeholder={t('studio.searchScope')}
              value={query}
              onChange={(event) => {
                setQuery(event.target.value)
                setPage(0)
              }}
            />
          )}
          {matching.length ? (
            menu
          ) : (
            <p className="studio-scope-no-results">{t('studio.noElements')}</p>
          )}
          <ResultPager {...resultPage} total={matching.length} onChange={setPage} />
        </div>
      )}
      menu={{
        className: 'studio-scope-menu',
        items: resultPage.items.map(({ node, label: displayName, kind }) => ({
          key: node.id,
          label: (
            <div className="studio-scope-child">
              <span>{displayName}</span>
              <small>
                {isScopeContainer(node)
                  ? t('studio.scopeElements', { count: index.children.get(node.id)?.length ?? 0 })
                  : kind}
              </small>
            </div>
          ),
          onClick: ({ domEvent }) => {
            // Consume Enter before focus moves to another native button.
            if (domEvent.type === 'keydown') domEvent.preventDefault()
            changeOpen(false)
            onLocate(node)
          },
        })),
      }}
      disabled={nodes.length === 0}
    >
      <button
        type="button"
        className="studio-scope-command"
        disabled={!nodes.length}
        aria-label={t('studio.scopeBrowse')}
        ref={triggerRef}
        aria-haspopup="menu"
        title={t('studio.scopeBrowse')}
      >
        <span>{t('studio.scopeElements', { count: nodes.length })}</span>
        <DownOutlined aria-hidden="true" />
      </button>
    </Dropdown>
  )
}

function focusScopeBrowser(browser: HTMLButtonElement | null, navigation: HTMLElement | null) {
  const target =
    browser && !browser.disabled
      ? browser
      : navigation?.querySelector<HTMLButtonElement>('.studio-scope-path [aria-current="location"]')
  target?.focus({ preventScroll: true })
}

export function ScopeNavigator({
  definition,
  graph,
  onPasteIntoScope,
}: {
  definition: UnifiedProcessDefinition
  graph: Graph | null
  onPasteIntoScope: (scopeId: string) => void
}) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const selectedNodeId = useAppSelector((state) => state.ui.selectedNodeId)
  const selectedEdgeId = useAppSelector((state) => state.ui.selectedEdgeId)
  const index = useMemo(() => buildScopeIndex(definition.nodes), [definition.nodes])
  const selected =
    selectedNodeId ??
    definition.connections.find((edge) => edge.id === selectedEdgeId)?.sourceId ??
    null
  const scope = scopeForNode(index, selected, Boolean(selectedNodeId))
  const children = index.children.get(scope) ?? []
  const navigationRef = useRef<HTMLElement>(null)
  const browserRef = useRef<HTMLButtonElement>(null)
  const pendingMenuFocus = useRef<ScopeId | undefined>(undefined)

  useLayoutEffect(() => {
    const requestedScope = pendingMenuFocus.current
    pendingMenuFocus.current = undefined
    if (requestedScope !== undefined && requestedScope === scope) {
      focusScopeBrowser(browserRef.current, navigationRef.current)
    }
  }, [scope])

  if (!index.containers.length) return null

  const fit = (id: ScopeId) => {
    if (!graph) return
    const ids = (index.children.get(id) ?? []).map((node) => node.id)
    fitScopeNodes(graph, ids.length ? ids : id ? [id] : [])
  }
  const browse = (id: ScopeId) => {
    dispatch(selectNode(id))
    fit(id)
  }
  const locate = (node: ProcessNode) => {
    const nextScope = scopeForNode(index, node.id)
    // Only menu choices return focus; selection elsewhere keeps its own focus.
    if (nextScope === scope) focusScopeBrowser(browserRef.current, navigationRef.current)
    else pendingMenuFocus.current = nextScope
    if (isScopeContainer(node) && scopeForNode(index, node.id) === node.id) {
      browse(node.id)
      return
    }
    dispatch(selectNode(node.id))
    if (graph) fitScopeNodes(graph, [node.id])
  }

  return (
    <nav
      className="studio-scope-navigator"
      aria-label={t('studio.scopeNavigation')}
      ref={navigationRef}
    >
      <ScopeBreadcrumbs index={index} scope={scope} onBrowse={browse} />
      <ScopeChildren
        key={scope ?? 'root'}
        nodes={children}
        index={index}
        onLocate={locate}
        triggerRef={browserRef}
      />
      {scope && (
        <button
          type="button"
          className="studio-scope-command"
          aria-label={t('studio.scopePaste')}
          title={t('studio.scopePaste')}
          disabled={!graph}
          onClick={() => onPasteIntoScope(scope)}
        >
          <SnippetsOutlined aria-hidden="true" />
        </button>
      )}
      <button
        type="button"
        className="studio-scope-command studio-scope-fit"
        aria-label={t('studio.scopeFit')}
        title={t('studio.scopeFitHint')}
        disabled={!graph}
        onClick={() => fit(scope)}
      >
        <AimOutlined aria-hidden="true" />
        <span>{t('studio.scopeFit')}</span>
      </button>
    </nav>
  )
}
