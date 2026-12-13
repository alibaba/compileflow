import {
  ArrowLeftOutlined,
  ArrowRightOutlined,
  BranchesOutlined,
  CodeOutlined,
  PlusOutlined,
} from '@ant-design/icons'
import type { CellView, Graph } from '@antv/x6'
import { Button, Dropdown, Popover } from 'antd'
import { useEffect } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { nodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'

import { revealGraphCell } from '../canvas/graphViewport'
import { useConnectionInsertion } from '../hooks/useConnectionInsertion'
import { useNeighbors, type Hop } from '../hooks/useNeighbors'
import { selectNode, switchView } from '../store/uiSlice'

type Direction = 'upstream' | 'downstream'

function Neighbors({
  direction,
  hops,
  locate,
  iconsOnly,
}: {
  direction: Direction
  hops: Hop[]
  locate: (id: string) => void
  iconsOnly: boolean
}) {
  const { t } = useTranslation()
  const back = direction === 'upstream'
  const name = t(back ? 'studio.upstream' : 'studio.downstream')
  const title = name + ' ' + hops.length
  const choices = hops.map(({ node, edge }) => ({
    key: edge.id,
    label: [nodeDisplayLabel(t, node.type, node.name), edge.condition || edge.name, node.id]
      .filter(Boolean)
      .join(' · '),
    onClick: () => locate(node.id),
  }))
  const button = (
    <Button
      type="text"
      size="small"
      disabled={!hops.length}
      className={'studio-' + direction}
      title={hops.length === 1 ? name + ' · ' + choices[0].label : title}
      aria-label={title}
      onClick={hops.length === 1 ? choices[0].onClick : undefined}
    >
      {back && <ArrowLeftOutlined />}
      {!iconsOnly && name}
      <b>{hops.length}</b>
      {!back && <ArrowRightOutlined />}
    </Button>
  )
  return choices.length > 1 ? (
    <Dropdown
      trigger={['click']}
      placement="top"
      menu={{ items: choices, className: 'studio-branches' }}
    >
      {button}
    </Dropdown>
  ) : (
    button
  )
}

function InsertTask({ edgeId, iconsOnly }: { edgeId: string; iconsOnly: boolean }) {
  const { t } = useTranslation()
  const { options, insert } = useConnectionInsertion(edgeId)
  if (!options.length) return null
  return (
    <Dropdown
      trigger={['click']}
      placement="top"
      menu={{
        items: options.map(({ type, label }) => ({
          key: type,
          label,
          onClick: () => insert(type),
        })),
      }}
    >
      <Button
        type="text"
        size="small"
        icon={<PlusOutlined />}
        aria-label={t('studio.quickInsert')}
        title={t('studio.quickInsert')}
      >
        {!iconsOnly && t('studio.quickInsert')}
      </Button>
    </Dropdown>
  )
}

export function SelectionTrail({ graph, width }: { graph: Graph; width: number }) {
  const dispatch = useAppDispatch()
  const { t } = useTranslation()
  const view = useAppSelector((state) => state.ui.viewMode)
  const tab = useAppSelector((state) => state.ui.rightPanelTab)
  const { upstream, downstream, selectedNodeId, selectedEdgeId } = useNeighbors()
  const inspecting = tab === 'properties' || tab === 'edge'
  // Only annotate X6 views. Validation, debug, persisted data and undo own their own state.
  useEffect(() => {
    if (!inspecting || view === 'xml') return
    const roles = new Map<string, 'in' | 'out'>()
    for (const { edge, node } of upstream) {
      if (!selectedEdgeId) roles.set(edge.id, 'in')
      roles.set(node.id, 'in')
    }
    for (const { edge, node } of downstream) {
      if (!selectedEdgeId) roles.set(edge.id, 'out')
      if (!roles.has(node.id)) roles.set(node.id, 'out')
    }
    const highlighted = new Set<Element>()
    const mark = ({ view }: { view: CellView }) => {
      const role = roles.get(view.cell.id)
      if (!role) return
      view.container.setAttribute('data-trail', role)
      highlighted.add(view.container)
    }
    for (const id of roles.keys()) {
      const view = graph.findViewByCell(id)
      if (view) mark({ view })
    }
    // X6 can mount the outgoing edge of an inserted task after the selection changes.
    graph.on('view:mounted', mark)
    return () => {
      graph.off('view:mounted', mark)
      highlighted.forEach((element) => element.removeAttribute('data-trail'))
    }
  }, [downstream, graph, inspecting, selectedEdgeId, upstream, view])

  if (!inspecting || (!selectedNodeId && !selectedEdgeId)) return null
  const locate = (id: string) => {
    const cell = graph.getCellById(id)
    if (!cell?.isNode()) return
    dispatch(selectNode(id))
    const area = graph.getGraphArea()
    if (!area.containsRect(cell.getBBox()) || graph.zoom() < 0.8) revealGraphCell(graph, cell)
  }
  const folded = width < 500
  const iconsOnly = !folded && width < 805
  const trail = (
    <div className="studio-trail">
      <Neighbors direction="upstream" hops={upstream} locate={locate} iconsOnly={iconsOnly} />
      {selectedEdgeId && <InsertTask edgeId={selectedEdgeId} iconsOnly={iconsOnly} />}
      {selectedNodeId && view === 'visual' && (
        <Button
          type="text"
          size="small"
          icon={<CodeOutlined />}
          title={t('studio.showSource')}
          aria-label={t('studio.showSource')}
          onClick={() => dispatch(switchView('split'))}
        >
          {!iconsOnly && 'XML'}
        </Button>
      )}
      <Neighbors direction="downstream" hops={downstream} locate={locate} iconsOnly={iconsOnly} />
    </div>
  )
  if (!folded) return trail
  return (
    <Popover
      key={JSON.stringify([view, selectedNodeId, selectedEdgeId])}
      trigger="click"
      content={trail}
      placement="bottomLeft"
      styles={{ container: { padding: 0 } }}
    >
      <Button type="text" icon={<BranchesOutlined />} aria-label={t('studio.neighbors')} />
    </Popover>
  )
}
