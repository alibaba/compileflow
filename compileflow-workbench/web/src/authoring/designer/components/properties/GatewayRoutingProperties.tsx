import { Alert, Form, Select } from 'antd'

import { useAppSelector } from '@/app/hooks'

import { usePropertyLabels } from '../../hooks/usePropertyLabels'
import { selectBpmnConnections, selectBpmnNodes } from '../../store/editorSlice'

import { PropertyValueGuard } from './PropertyValueGuard'

interface GatewayRoutingPropertiesProps {
  nodeId: string
  defaultConnectionId: string | undefined
  onDefaultConnectionChange: (value: string | undefined) => void
}

export function GatewayRoutingProperties({
  nodeId,
  defaultConnectionId,
  onDefaultConnectionChange,
}: GatewayRoutingPropertiesProps) {
  const labels = usePropertyLabels()
  const connections = useAppSelector(selectBpmnConnections)
  const nodes = useAppSelector(selectBpmnNodes)
  const incoming = connections.filter((connection) => connection.targetId === nodeId)
  const outgoing = connections.filter((connection) => connection.sourceId === nodeId)
  const isJoin = incoming.length > 1 && outgoing.length === 1
  const nodesById = new Map(nodes.map((node) => [node.id, node]))
  const options = outgoing.map((connection) => {
    const target = nodesById.get(connection.targetId)
    const flowLabel = connection.name?.trim() || connection.id
    const targetLabel = target?.name?.trim() || target?.id || connection.targetId
    return {
      value: connection.id,
      label: `${flowLabel} -> ${targetLabel}`,
    }
  })

  if (isJoin && defaultConnectionId === undefined) {
    return <Alert title={labels.gatewayJoinNoConfig} type="info" showIcon />
  }

  return (
    <>
      {isJoin && <Alert title={labels.gatewayJoinNoConfig} type="info" showIcon />}
      <Form.Item label={labels.defaultEdgeId} help={labels.defaultEdgeIdHelp}>
        <PropertyValueGuard
          value={defaultConnectionId}
          kind="string"
          onClear={() => onDefaultConnectionChange(undefined)}
        >
          <Select
            allowClear
            showSearch
            optionFilterProp="label"
            value={defaultConnectionId}
            options={options}
            onChange={onDefaultConnectionChange}
            placeholder={labels.phDefaultProcess}
            notFoundContent={labels.noOutgoingEdges}
            aria-label={labels.defaultEdgeId}
          />
        </PropertyValueGuard>
      </Form.Item>
    </>
  )
}
