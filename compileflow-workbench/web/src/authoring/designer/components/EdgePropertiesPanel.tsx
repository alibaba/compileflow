import { CloseOutlined, EditOutlined, InboxOutlined } from '@ant-design/icons'
import { Button, Card, Form, Input, Space } from 'antd'
import React, { useEffect, useLayoutEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'

import {
  exclusiveConditionIds,
  moveExclusiveCondition,
  selectCurrentProcess,
  updateConnection,
} from '../store/editorSlice'
import type { ProcessConnection, UnifiedProcessDefinition } from '../types/flowDefinition'

import ConditionExpressionEditor from './ConditionExpressionEditor'
import { toExpressionVariables } from './expressionVariables'

interface EdgePropertiesPanelProps {
  edge: ProcessConnection | null
  onClose?: () => void
}

function useExpressionVariables() {
  const currentProcess = useAppSelector(selectCurrentProcess)
  return toExpressionVariables(currentProcess?.variables)
}

function isExpressionGateway(nodeType: string | undefined): boolean {
  return ['exclusive', 'inclusive', 'bpmn:ExclusiveGateway', 'bpmn:InclusiveGateway'].includes(
    nodeType || ''
  )
}

function resolveDefaultConnectionId(
  sourceNode: UnifiedProcessDefinition['nodes'][number] | undefined
): string | undefined {
  const properties = sourceNode?.properties
  if (!properties || !('default' in properties)) return undefined
  return typeof properties.default === 'string' ? properties.default : undefined
}

function resolveEdgeCapabilities(
  currentProcess: UnifiedProcessDefinition,
  edge: ProcessConnection
) {
  const sourceNode = currentProcess.nodes.find((node) => node.id === edge.sourceId)
  const sourceOutgoingCount = currentProcess.connections.filter(
    (connection) => connection.sourceId === edge.sourceId
  ).length
  const supportsExpression = sourceOutgoingCount > 1 && isExpressionGateway(sourceNode?.type)
  const defaultConnectionId = resolveDefaultConnectionId(sourceNode)
  const conditions = exclusiveConditionIds(currentProcess, edge.sourceId)
  const isBpmnDefault =
    currentProcess.type === 'BPMN' &&
    typeof defaultConnectionId === 'string' &&
    defaultConnectionId === edge.id
  return { modelType: currentProcess.type, supportsExpression, isBpmnDefault, conditions }
}

function EmptyEdgeProperties() {
  const { t } = useTranslation()
  return (
    <div className="properties-panel-empty">
      <InboxOutlined className="properties-panel-empty-icon" />
      <div className="properties-panel-empty-text">{t('designer.properties.selectEdge')}</div>
      <div className="properties-panel-empty-hint">{t('designer.properties.selectEdgeHint')}</div>
    </div>
  )
}

function EdgeFormFields({
  expressionEnabled,
  onCommit,
  onOpenExpressionEditor,
}: {
  expressionEnabled: boolean
  onCommit: () => void
  onOpenExpressionEditor: () => void
}) {
  const { t } = useTranslation()
  return (
    <>
      <Form.Item
        label={t('designer.edge.name')}
        name="name"
        tooltip={t('designer.edge.nameTooltip')}
      >
        <Input
          aria-label={t('designer.edge.name')}
          placeholder={t('designer.edge.namePlaceholder')}
          onBlur={onCommit}
        />
      </Form.Item>

      {expressionEnabled && (
        <Form.Item
          label={
            <Space size={4}>
              <span>{t('designer.edge.condition')}</span>
              <Button
                type="link"
                size="small"
                icon={<EditOutlined />}
                onClick={onOpenExpressionEditor}
                style={{ padding: '0 4px', height: 'auto', fontSize: 12 }}
              >
                {t('designer.edge.advancedEdit')}
              </Button>
            </Space>
          }
          name="condition"
          tooltip={t('designer.edge.expressionTooltip')}
          help={t('designer.edge.expressionHelp')}
        >
          <Input.TextArea
            aria-label={t('designer.edge.condition')}
            rows={3}
            placeholder={t('designer.edge.expressionPlaceholder')}
            style={{ fontFamily: 'Monaco, Consolas, monospace', fontSize: 12 }}
            onBlur={onCommit}
          />
        </Form.Item>
      )}
    </>
  )
}

function EdgeInfo({ edge }: { edge: ProcessConnection }) {
  const { t } = useTranslation()
  return (
    <div className="edge-info-block">
      <div>
        <strong>{t('designer.edge.sourceNode')}:</strong> {edge.sourceId}
      </div>
      <div>
        <strong>{t('designer.edge.targetNode')}:</strong> {edge.targetId}
      </div>
    </div>
  )
}

const EdgePropertiesPanel = React.memo(function EdgePropertiesPanel({
  edge,
  onClose,
}: EdgePropertiesPanelProps) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const [form] = Form.useForm()
  const [exprEditorOpen, setExprEditorOpen] = useState(false)
  const documentId = useAppSelector((state) => state.editor.present.documentRequestId)
  const variables = useExpressionVariables()
  const currentProcess = useAppSelector(selectCurrentProcess)
  const capabilities =
    currentProcess && edge ? resolveEdgeCapabilities(currentProcess, edge) : undefined
  const expressionEnabled = Boolean(capabilities?.supportsExpression && !capabilities.isBpmnDefault)

  useLayoutEffect(() => {
    setExprEditorOpen(false)
  }, [documentId])

  useEffect(() => {
    if (edge) {
      form.setFieldsValue({
        name: edge.name || '',
        condition: expressionEnabled ? edge.condition || '' : '',
      })
    }
  }, [edge, expressionEnabled, form])

  const handleCommit = () => {
    if (!edge) return
    const allValues = form.getFieldsValue() as { name?: string; condition?: string }
    const condition = expressionEnabled ? allValues.condition?.trim() || undefined : edge.condition
    const name = allValues.name?.trim() || undefined
    if (name === edge.name && condition === edge.condition) return
    dispatch(
      updateConnection({
        id: edge.id,
        updates: {
          name,
          condition,
        },
      })
    )
  }

  if (!edge || !capabilities) {
    return <EmptyEdgeProperties />
  }
  const conditionPosition = capabilities.conditions.indexOf(edge.id)

  return (
    <Card
      size="small"
      title={
        <Space>
          <span>{t('designer.edge.title')}</span>
          <span className="properties-panel-type-badge">{edge.id}</span>
        </Space>
      }
      extra={
        onClose && (
          <Button
            type="text"
            size="small"
            icon={<CloseOutlined />}
            onClick={onClose}
            aria-label={t('common.cancel')}
          />
        )
      }
      styles={{ body: { padding: 16 } }}
    >
      <Form form={form} layout="vertical" autoComplete="off">
        <EdgeFormFields
          expressionEnabled={expressionEnabled}
          onCommit={handleCommit}
          onOpenExpressionEditor={() => setExprEditorOpen(true)}
        />
        {conditionPosition >= 0 && capabilities.conditions.length > 1 && (
          <Form.Item label={t('designer.edge.conditionOrder')} help={t('designer.edge.firstMatch')}>
            <Space>
              <span>
                {conditionPosition + 1} / {capabilities.conditions.length}
              </span>
              <Button
                size="small"
                disabled={conditionPosition === 0}
                onClick={() =>
                  dispatch(moveExclusiveCondition({ connectionId: edge.id, offset: -1 }))
                }
              >
                {t('designer.edge.earlier')}
              </Button>
              <Button
                size="small"
                disabled={conditionPosition + 1 === capabilities.conditions.length}
                onClick={() =>
                  dispatch(moveExclusiveCondition({ connectionId: edge.id, offset: 1 }))
                }
              >
                {t('designer.edge.later')}
              </Button>
            </Space>
          </Form.Item>
        )}
        <EdgeInfo edge={edge} />
      </Form>

      {expressionEnabled && exprEditorOpen && (
        <ConditionExpressionEditor
          key={edge.id}
          visible={exprEditorOpen}
          condition={edge.condition || ''}
          type={capabilities.modelType}
          variables={variables}
          onOk={(condition) => {
            dispatch(updateConnection({ id: edge.id, updates: { condition } }))
            form.setFieldValue('condition', condition)
            setExprEditorOpen(false)
          }}
          onCancel={() => setExprEditorOpen(false)}
        />
      )}
    </Card>
  )
})

EdgePropertiesPanel.displayName = 'EdgePropertiesPanel'

export default EdgePropertiesPanel
