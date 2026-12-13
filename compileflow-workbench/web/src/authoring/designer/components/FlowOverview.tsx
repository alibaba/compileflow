import {
  ArrowRightOutlined,
  NodeIndexOutlined,
  SafetyCertificateOutlined,
  CodeOutlined,
} from '@ant-design/icons'
import { useMemo } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch } from '@/app/hooks'
import { nodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { revealGraphCell } from '../canvas/graphViewport'
import { useDesignerContext } from '../context'
import { openRightPanelTab, selectNode } from '../store/uiSlice'

import './FlowOverview.css'

const ENTRY_LIMIT = 4

export function FlowOverview({
  definition,
  layoutClassName,
}: {
  definition: UnifiedProcessDefinition
  layoutClassName: string
}) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const { graphRef } = useDesignerContext()
  const entries = useMemo(
    () =>
      definition.nodes.filter(
        (node) => !node.parentId && (node.type === 'start' || node.type === 'bpmn:StartEvent')
      ),
    [definition.nodes]
  )
  const locate = (id: string) => {
    dispatch(selectNode(id))
    const graph = graphRef.current
    const cell = graph?.getCellById(id)
    if (graph && cell) revealGraphCell(graph, cell)
  }
  const openPanel = (tab: 'validation' | 'debug') => {
    dispatch(openRightPanelTab({ tab, collapseLeft: false }))
  }
  return (
    <section
      className={`${layoutClassName}-empty-panel studio-flow-overview`}
      aria-label={t('studio.flowOverview')}
    >
      <div className="studio-flow-overview-card">
        <div className="studio-flow-overview-kicker">
          <NodeIndexOutlined aria-hidden="true" />
          <span>{t('studio.flowOverview')}</span>
          <span className="studio-flow-overview-model">{definition.type}</span>
        </div>
        <strong className="studio-flow-overview-name" title={definition.name}>
          {definition.name}
        </strong>
        <span className="studio-flow-overview-scope">{t('studio.flowScope')}</span>
        <dl className="studio-flow-overview-metrics">
          {[
            { key: 'nodes', label: t('studio.nodes'), value: definition.nodes.length },
            {
              key: 'connections',
              label: t('studio.flowConnections'),
              value: definition.connections.length,
            },
            {
              key: 'variables',
              label: t('studio.flowVariables'),
              value: definition.variables?.length ?? 0,
            },
          ].map((metric) => (
            <div key={metric.key} data-document-metric={metric.key}>
              <dt>{metric.label}</dt>
              <dd>{metric.value}</dd>
            </div>
          ))}
        </dl>
      </div>
      <div className="studio-flow-overview-section">
        <h3>{t('studio.flowEntries')}</h3>
        {entries.length > 0 ? (
          <ul className="studio-flow-entry-list">
            {entries.slice(0, ENTRY_LIMIT).map((node) => {
              const label = nodeDisplayLabel(t, node.type, node.name)
              return (
                <li key={node.id}>
                  <button
                    type="button"
                    onClick={() => locate(node.id)}
                    aria-label={t('studio.locateEntry', { name: label })}
                  >
                    <span className="studio-flow-entry-symbol" aria-hidden="true">
                      ▷
                    </span>
                    <span className="studio-flow-entry-copy">
                      <strong>{label}</strong>
                      <small>{node.id}</small>
                    </span>
                    <ArrowRightOutlined aria-hidden="true" />
                  </button>
                </li>
              )
            })}
          </ul>
        ) : (
          <p>{t('studio.noFlowEntries')}</p>
        )}
        {entries.length > ENTRY_LIMIT && (
          <p>{t('studio.moreFlowEntries', { count: entries.length - ENTRY_LIMIT })}</p>
        )}
      </div>
      <div className="studio-flow-overview-section">
        <h3>{t('studio.flowNext')}</h3>
        <div className="studio-flow-overview-actions">
          <button type="button" onClick={() => openPanel('validation')}>
            <SafetyCertificateOutlined aria-hidden="true" />
            <span>{t('studio.inspectValidation')}</span>
            <ArrowRightOutlined aria-hidden="true" />
          </button>
          <button type="button" onClick={() => openPanel('debug')}>
            <CodeOutlined aria-hidden="true" />
            <span>{t('studio.inspectDebug')}</span>
            <ArrowRightOutlined aria-hidden="true" />
          </button>
        </div>
      </div>
      <div className="studio-flow-overview-note">
        <strong>{t('designer.layout.emptyTitle')}</strong>
        <span>{t('designer.layout.emptySub')}</span>
      </div>
    </section>
  )
}
