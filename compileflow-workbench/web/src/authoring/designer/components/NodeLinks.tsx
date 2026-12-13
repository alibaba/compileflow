import { ArrowRightOutlined, EditOutlined } from '@ant-design/icons'
import { Button } from 'antd'
import { useContext, useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch } from '@/app/hooks'
import { nodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'

import { revealGraphCell } from '../canvas/graphViewport'
import { DesignerContext } from '../context/DesignerContext'
import { useNeighbors, type Hop } from '../hooks/useNeighbors'
import { selectEdge, selectNode } from '../store/uiSlice'

import { NodeGlyph } from './NodeGlyph'

import './FlowOverview.css'

const PAGE_SIZE = 6

function LinkGroup({ hops, incoming }: { hops: Hop[]; incoming: boolean }) {
  const { t } = useTranslation()
  const [limit, setLimit] = useState(PAGE_SIZE)
  const [preview, setPreview] = useState<string>()
  const graph = useContext(DesignerContext)?.graphRef.current
  const dispatch = useAppDispatch()

  useEffect(() => {
    if (!preview) return
    const view = graph?.findViewByCell(preview)?.container
    view?.setAttribute('data-inspected', '')
    return () => view?.removeAttribute('data-inspected')
  }, [graph, preview])

  const jump = (id: string, edge: boolean) => {
    const cell = graph?.getCellById(id)
    if (!cell || !graph) return
    dispatch(edge ? selectEdge(id) : selectNode(id))
    revealGraphCell(graph, cell)
  }

  if (!hops.length) return null
  return (
    <div className="studio-flow-overview-section" data-side={incoming ? 'in' : 'out'}>
      <h3>
        {t(incoming ? 'studio.upstream' : 'studio.downstream')} · {hops.length}
      </h3>
      <ul className="studio-flow-entry-list">
        {hops.slice(0, limit).map(({ node, edge }) => {
          const label = nodeDisplayLabel(t, node.type, node.name)
          const detail = edge.condition || edge.name || node.id
          const edit = t('studio.openLink', { name: edge.name || edge.id })
          return (
            <li
              key={edge.id}
              onPointerEnter={() => setPreview(edge.id)}
              onPointerLeave={() => setPreview(undefined)}
              onFocus={() => setPreview(edge.id)}
              onBlur={() => setPreview(undefined)}
            >
              <button
                type="button"
                onClick={() => jump(node.id, false)}
                aria-label={t('studio.goToNode', { name: label })}
              >
                <span className="studio-flow-entry-symbol" aria-hidden="true">
                  <NodeGlyph type={node.type} />
                </span>
                <span className="studio-flow-entry-copy">
                  <strong title={label}>{label}</strong>
                  <small title={detail}>{detail}</small>
                </span>
                <ArrowRightOutlined aria-hidden="true" />
              </button>
              <Button
                type="text"
                icon={<EditOutlined />}
                onClick={() => jump(edge.id, true)}
                aria-label={edit}
                title={edit}
              />
            </li>
          )
        })}
      </ul>
      {hops.length > limit && (
        <Button size="small" onClick={() => setLimit(limit + PAGE_SIZE)}>
          {t('studio.moreBranches')}
        </Button>
      )}
    </div>
  )
}

export function NodeLinks() {
  const { t } = useTranslation()
  const { upstream, downstream } = useNeighbors()
  if (!upstream.length && !downstream.length)
    return <p className="properties-tab-intro">{t('studio.noLinks')}</p>
  return (
    <div className="studio-links">
      <LinkGroup hops={upstream} incoming />
      <LinkGroup hops={downstream} incoming={false} />
    </div>
  )
}
