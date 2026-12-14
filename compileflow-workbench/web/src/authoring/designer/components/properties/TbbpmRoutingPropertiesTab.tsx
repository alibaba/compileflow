import { ArrowDownOutlined, ArrowUpOutlined, BuildOutlined } from '@ant-design/icons'
import { Alert, Button, Space } from 'antd'
import { useCallback, useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { LocalizedModal as Modal } from '@/shared/components/LocalizedModal'
import { useEscapeToClose } from '@/shared/hooks/useEscapeToClose'
import type { TbbpmConnection } from '@/shared/processes/types/tbbpm'

import { usePropertyLabels } from '../../hooks/usePropertyLabels'
import {
  exclusiveConditionIds,
  moveExclusiveCondition,
  selectCurrentProcess,
  updateConnection,
} from '../../store/editorSlice'
import type { TbbpmNodePropertyTabProps } from '../../types/propertyTabs'
import { ExpressionBuilder } from '../ExpressionBuilder'
import { toExpressionVariables } from '../expressionVariables'

import { BranchDefaultControl } from './BranchDefaultControl'
import { PropertiesTabLayout } from './PropertiesTabLayout'
import { XmlValueTextArea } from './XmlValueTextArea'

export function TbbpmRoutingPropertiesTab(props: TbbpmNodePropertyTabProps) {
  const documentId = useAppSelector((state) => state.editor.present.documentRequestId)
  const connectionScope = useAppSelector((state) => state.editor.present.connectionScope)
  return (
    <RoutingPropertiesContent
      key={JSON.stringify([documentId, connectionScope, props.node.id])}
      connectionScope={connectionScope}
      documentId={documentId}
      {...props}
    />
  )
}

function RoutingBranch({
  connection,
  index,
  name,
  position,
  conditionCount,
  defaultCount,
  split,
  connectionScope,
  onChange,
  onOpenBuilder,
  onMove,
}: {
  connection: TbbpmConnection
  index: number
  name: string
  position: number
  conditionCount: number
  defaultCount: number
  split: boolean
  connectionScope: string | null
  onChange: (value: string) => void
  onOpenBuilder: () => void
  onMove: (offset: -1 | 1) => void
}) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()
  const incomplete = connection.condition !== undefined && !connection.condition.trim()
  return (
    <div
      className="routing-branch"
      role="group"
      aria-label={`${labels.colTargetNode} ${index + 1}: ${name}`}
    >
      <strong>
        <b>{index + 1}</b> {name}
      </strong>
      {name !== connection.targetId && <code>{connection.targetId}</code>}
      <XmlValueTextArea
        value={connection.condition || ''}
        status={incomplete ? 'error' : undefined}
        aria-invalid={incomplete}
        onChange={onChange}
        placeholder={labels.phCondition}
        aria-label={`${labels.colConditionExpr}: ${index + 1} · ${name}`}
        autoSize={{ minRows: 2, maxRows: 5 }}
      />
      {incomplete && <span role="alert">{t('designer.edge.incompleteCondition')}</span>}
      <Space wrap size={4}>
        {split && (
          <BranchDefaultControl
            edge={connection}
            expectedScope={connectionScope}
            defaultBranch={connection.condition === undefined}
            otherDefault={defaultCount > 0}
          />
        )}
        <Button
          size="small"
          icon={<BuildOutlined />}
          onClick={onOpenBuilder}
          aria-label={`${labels.exprBuilderTooltip}: ${index + 1} · ${name}`}
        >
          {t('designer.edge.advancedEdit')}
        </Button>
        {position >= 0 && conditionCount > 1 && (
          <>
            <Button
              size="small"
              icon={<ArrowUpOutlined />}
              aria-label={`${t('designer.edge.earlier')}: ${name}`}
              disabled={position === 0}
              onClick={() => onMove(-1)}
            />
            <Button
              size="small"
              icon={<ArrowDownOutlined />}
              aria-label={`${t('designer.edge.later')}: ${name}`}
              disabled={position === conditionCount - 1}
              onClick={() => onMove(1)}
            />
          </>
        )}
      </Space>
    </div>
  )
}

function useGatewayRouting(node: TbbpmNodePropertyTabProps['node']) {
  const process = useAppSelector(selectCurrentProcess)
  const exclusive = node.type === 'exclusive'
  const outgoing =
    process?.type === 'TBBPM'
      ? process.connections.filter((connection) => connection.sourceId === node.id)
      : []
  const isJoin =
    outgoing.length === 1 &&
    (process?.connections.filter((edge) => edge.targetId === node.id).length ?? 0) > 1
  const defaultCount = outgoing.filter((edge) => edge.condition === undefined).length
  const orderedConditions = exclusive && process ? exclusiveConditionIds(process, node.id) : []
  const nodes = new Map(process?.nodes.map((candidate) => [candidate.id, candidate]))
  const targetName = (id: string) => nodes.get(id)?.name?.trim() || id
  return { process, exclusive, outgoing, isJoin, defaultCount, orderedConditions, targetName }
}

function RoutingPropertiesContent({
  node,
  documentId,
  connectionScope,
}: TbbpmNodePropertyTabProps & { documentId: string | null; connectionScope: string | null }) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()
  const dispatch = useAppDispatch()
  const { process, exclusive, outgoing, isJoin, defaultCount, orderedConditions, targetName } =
    useGatewayRouting(node)
  const [builderConnectionId, setBuilderConnectionId] = useState<string | null>(null)
  const builderConnection = outgoing.find((connection) => connection.id === builderConnectionId)
  const closeBuilder = useCallback(() => setBuilderConnectionId(null), [])
  useEscapeToClose(Boolean(builderConnection), closeBuilder)

  useEffect(() => {
    if (!builderConnection) closeBuilder()
  }, [builderConnection, closeBuilder])

  const editBranch = (
    id: string,
    action: ReturnType<typeof updateConnection> | ReturnType<typeof moveExclusiveCondition>
  ) => {
    dispatch((currentDispatch, getState) => {
      const editor = getState().editor.present
      if (
        editor.isLoading ||
        editor.documentRequestId !== documentId ||
        editor.connectionScope !== connectionScope ||
        !editor.currentProcess?.connections.some(
          (connection) => connection.id === id && connection.sourceId === node.id
        )
      )
        return
      currentDispatch(action)
    })
  }

  const updateCondition = (id: string, condition: string | undefined) =>
    editBranch(id, updateConnection({ id, updates: { condition } }))

  if (isJoin) {
    const edge = outgoing[0]
    return (
      <Alert
        title={labels.gatewayJoinNoConfig}
        type={edge.condition === undefined ? 'info' : 'warning'}
        showIcon
        action={
          edge.condition !== undefined && (
            <Button size="small" onClick={() => updateCondition(edge.id, undefined)}>
              {t('designer.edge.removeCondition')}
            </Button>
          )
        }
      />
    )
  }

  return (
    <PropertiesTabLayout
      title={t(
        exclusive ? 'designer.props.node.exclusive.title' : 'designer.props.node.inclusive.title'
      )}
      description={t(
        exclusive ? 'designer.props.node.exclusive.desc' : 'designer.props.node.inclusive.desc'
      )}
    >
      <strong>{labels.sectionOutgoingConditions}</strong>
      {outgoing.length ? (
        <div className="routing-branches">
          {orderedConditions.length > 1 && (
            <p className="properties-tab-intro">{t('designer.edge.firstMatch')}</p>
          )}
          {outgoing.map((connection, index) => (
            <RoutingBranch
              key={connection.id}
              connection={connection}
              index={index}
              name={targetName(connection.targetId)}
              position={orderedConditions.indexOf(connection.id)}
              conditionCount={orderedConditions.length}
              defaultCount={defaultCount}
              split={outgoing.length > 1}
              connectionScope={connectionScope}
              onChange={(value) => updateCondition(connection.id, value)}
              onOpenBuilder={() => setBuilderConnectionId(connection.id)}
              onMove={(offset) =>
                editBranch(
                  connection.id,
                  moveExclusiveCondition({ connectionId: connection.id, offset })
                )
              }
            />
          ))}
        </div>
      ) : (
        <Alert
          title={labels.noOutgoingEdges}
          description={
            exclusive ? labels.noOutgoingEdgesExclusiveDesc : labels.noOutgoingEdgesGatewayDesc
          }
          type="warning"
          showIcon
        />
      )}
      <Modal
        title={`${labels.exprBuilderTooltip} — ${labels.colTargetNode}: ${builderConnection ? targetName(builderConnection.targetId) : ''}`}
        open={Boolean(builderConnection)}
        onCancel={closeBuilder}
        onOk={closeBuilder}
        width={760}
        okText={labels.done}
        cancelText={labels.close}
        destroyOnHidden
      >
        {builderConnection && (
          <ExpressionBuilder
            value={builderConnection.condition || ''}
            variables={toExpressionVariables(process?.variables)}
            onChange={(value) => updateCondition(builderConnection.id, value)}
          />
        )}
      </Modal>
    </PropertiesTabLayout>
  )
}
