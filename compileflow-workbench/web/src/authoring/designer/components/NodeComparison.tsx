import { DiffOutlined } from '@ant-design/icons'
import { Button, Flex, Segmented, Select } from 'antd'
import { useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { LocalizedModal } from '@/shared/components/LocalizedModal'
import { useEscapeToClose } from '@/shared/hooks/useEscapeToClose'
import { nodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'
import type { ProcessNode } from '@/shared/processes/types/flowDefinition'

import { compareNodeFields } from './compareNodeFields'
import { NodeGlyph } from './NodeGlyph'

import './NodeComparison.css'

interface Props {
  node: ProcessNode
  nodes: readonly ProcessNode[]
}

const labels = new Map(
  Object.entries({
    type: 'designer.props.nodeType',
    documentation: 'designer.props.documentation',
    'action.source': 'designer.props.common.scriptSource',
    script: 'designer.props.common.scriptSource',
    execution: 'studio.nodeExecution',
    language: 'studio.language',
    scriptFormat: 'studio.language',
    actionType: 'designer.props.common.actionType',
    method: 'studio.method',
    className: 'studio.class',
    bean: 'studio.component',
    event: 'studio.event',
    duration: 'studio.duration',
    timeout: 'studio.timeout',
    condition: 'studio.condition',
    direction: 'designer.props.col.direction',
    source: 'studio.compareSource',
    target: 'studio.target',
    dataType: 'designer.props.col.javaType',
  })
)

function Comparison({ node, nodes }: Props) {
  const { t } = useTranslation()
  const [all, setAll] = useState(false)
  const [peerId, setPeerId] = useState(
    () => nodes.find((n) => n.id !== node.id && n.type === node.type)?.id
  )
  const peer = nodes.find((n) => n.id === peerId)
  const choices = useMemo(
    () =>
      nodes
        .filter((n) => n.id !== node.id)
        .map((n) => ({
          label: nodeDisplayLabel(t, n.type, n.name) + ' · ' + n.id,
          value: n.id,
        })),
    [node.id, nodes, t]
  )
  const rows = useMemo(() => (peer ? compareNodeFields(node, peer) : []), [node, peer])
  const changes = rows.filter((row) => row.different)
  const identity = (item: ProcessNode) => (
    <Flex align="center" gap={8}>
      <span className="studio-node-symbol" aria-hidden="true">
        <NodeGlyph type={item.type} />
      </span>
      <div className="studio-flow-entry-copy">
        <strong title={item.name}>{nodeDisplayLabel(t, item.type, item.name)}</strong>
        <small title={item.id}>{item.id}</small>
      </div>
    </Flex>
  )
  const display = (value: unknown, other: unknown) => {
    if (value === undefined) return <em>{t('studio.compareAbsent')}</em>
    if (
      typeof value === 'string' &&
      value.trim() &&
      (other === undefined || typeof other === 'string')
    )
      return value
    return JSON.stringify(value)
  }

  return (
    <>
      <p className="properties-tab-intro">{t('studio.compareScope')}</p>
      <div className="node-comparison">
        {identity(node)}
        <Select
          aria-label={t('studio.compareWith')}
          placeholder={t('studio.compareWith')}
          value={peer?.id}
          onChange={setPeerId}
          options={choices}
          showSearch={{ optionFilterProp: 'label' }}
          style={{ height: 52 }}
          labelRender={() => (peer ? identity(peer) : null)}
        />
      </div>
      {peer && (
        <>
          <Segmented
            value={all ? 'all' : 'changed'}
            onChange={(value) => setAll(value === 'all')}
            options={[
              { label: t('studio.compareChanges') + ' · ' + changes.length, value: 'changed' },
              { label: t('studio.compareAll') + ' · ' + rows.length, value: 'all' },
            ]}
          />
          <div className="node-differences" key={peer.id + String(all)}>
            {!all && !changes.length && <p>{t('studio.compareEqual')}</p>}
            {(all ? rows : changes).map(({ key, field, left, right, different }) => {
              const label = labels.get(field) ?? labels.get(field.split('.').pop()!)
              return (
                <div key={key} data-different={different}>
                  <strong>
                    {label && t(label)} <small>{field}</small>
                  </strong>
                  <div className="node-comparison">
                    <pre>{display(left, right)}</pre>
                    <pre>{display(right, left)}</pre>
                  </div>
                </div>
              )
            })}
          </div>
        </>
      )}
    </>
  )
}

export function NodeComparison(props: Props) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  useEscapeToClose(open, () => setOpen(false))
  if (props.nodes.length < 2) return null
  return (
    <>
      <Button
        type="text"
        size="small"
        aria-label={t('studio.compare')}
        title={t('studio.compare')}
        icon={<DiffOutlined />}
        onClick={() => setOpen(true)}
      >
        {t('studio.compareShort')}
      </Button>
      <LocalizedModal
        open={open}
        destroyOnHidden
        centered
        width={700}
        footer={null}
        onCancel={() => setOpen(false)}
        title={
          <Flex gap={8}>
            <DiffOutlined aria-hidden="true" />
            {t('studio.compare')}
          </Flex>
        }
      >
        <Comparison {...props} />
      </LocalizedModal>
    </>
  )
}
