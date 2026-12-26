import {
  ArrowDownOutlined,
  ArrowRightOutlined,
  ArrowUpOutlined,
  CloseOutlined,
  DownOutlined,
  EditOutlined,
  InboxOutlined,
  NodeIndexOutlined,
  PlusOutlined,
  UndoOutlined,
} from '@ant-design/icons'
import { App, Button, Dropdown, Flex, Form, Input } from 'antd'
import React, { useEffect, useLayoutEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useStore } from 'react-redux'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import type { RootState } from '@/app/store'
import type {
  ProcessConnection,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'

import { createWaypointInsertion } from '../canvas/connectionWaypoints'
import { useDesignerContext } from '../context'
import { useConnectionInsertion } from '../hooks/useConnectionInsertion'
import { usePendingFieldDraft } from '../hooks/usePendingFieldDraft'
import {
  exclusiveConditionIds,
  moveExclusiveCondition,
  selectCurrentProcess,
  updateConnection,
} from '../store/editorSlice'

import ConditionExpressionEditor from './ConditionExpressionEditor'
import { toExpressionVariables } from './expressionVariables'
import { BranchDefaultControl } from './properties/BranchDefaultControl'
import { XmlValueTextArea } from './properties/XmlValueTextArea'

interface EdgePropertiesPanelProps {
  edge: ProcessConnection | null
  onClose?: () => void
}

type EdgeFields = Pick<ProcessConnection, 'name' | 'condition'>

function edgeFieldUpdates(
  changed: EdgeFields,
  edge: ProcessConnection,
  expressionEnabled: boolean
): EdgeFields {
  const updates: EdgeFields = {}
  if (changed.name !== undefined && changed.name !== (edge.name ?? '')) {
    const name = changed.name.trim() || undefined
    if (name !== edge.name) updates.name = name
  }
  if (
    expressionEnabled &&
    changed.condition !== undefined &&
    changed.condition !== edge.condition
  ) {
    updates.condition = changed.condition
  }
  return updates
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
  const outgoing = currentProcess.connections.filter(
    (connection) => connection.sourceId === edge.sourceId
  )
  const supportsExpression = outgoing.length > 1 && isExpressionGateway(sourceNode?.type)
  const defaultConnectionId = resolveDefaultConnectionId(sourceNode)
  const conditions = exclusiveConditionIds(currentProcess, edge.sourceId)
  const isBpmnDefault =
    currentProcess.type === 'BPMN' &&
    typeof defaultConnectionId === 'string' &&
    defaultConnectionId === edge.id
  const defaultBranch =
    currentProcess.type === 'BPMN' ? isBpmnDefault : edge.condition === undefined
  const otherDefault =
    currentProcess.type === 'BPMN'
      ? defaultConnectionId !== undefined && !isBpmnDefault
      : outgoing.some((item) => item.id !== edge.id && item.condition === undefined)
  return {
    modelType: currentProcess.type,
    supportsExpression,
    isBpmnDefault,
    conditions,
    defaultBranch,
    otherDefault,
  }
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
  condition,
  defaultBranch,
  onCommit,
  onOpenExpressionEditor,
}: {
  expressionEnabled: boolean
  condition: string | undefined
  defaultBranch: boolean
  onCommit: () => void
  onOpenExpressionEditor: () => void
}) {
  const { t } = useTranslation()
  const incomplete = condition !== undefined ? !condition.trim() : !defaultBranch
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
            <Flex component="span" align="center" gap={4} wrap>
              <span>{t('designer.edge.condition')}</span>
              <Button
                type="link"
                size="small"
                icon={<EditOutlined aria-hidden />}
                onClick={onOpenExpressionEditor}
                style={{ paddingInline: 4, fontSize: 12 }}
              >
                {t('designer.edge.advancedEdit')}
              </Button>
            </Flex>
          }
          name="condition"
          tooltip={t('designer.edge.expressionTooltip')}
          validateStatus={incomplete ? 'error' : undefined}
          help={incomplete ? t('designer.edge.incompleteCondition') : undefined}
          extra={t('designer.edge.expressionHelp')}
        >
          <XmlValueTextArea
            autoSize={false}
            aria-label={t('designer.edge.condition')}
            rows={3}
            placeholder={t('designer.edge.expressionPlaceholder')}
            style={{ fontFamily: 'var(--font-family-code)', fontSize: 13 }}
            onBlur={onCommit}
          />
        </Form.Item>
      )}
    </>
  )
}

function EdgeInfo({ edge }: { edge: ProcessConnection }) {
  const { t } = useTranslation()
  const nodes = useAppSelector(selectCurrentProcess)?.nodes ?? []
  const endpoints = [
    { label: t('designer.edge.sourceNode'), id: edge.sourceId },
    { label: t('designer.edge.targetNode'), id: edge.targetId },
  ]
  return (
    <div className="edge-info-block">
      {endpoints.map(({ label, id }, index) => {
        const name = nodes.find((node) => node.id === id)?.name
        return (
          <React.Fragment key={label}>
            {index > 0 && <ArrowRightOutlined aria-hidden />}
            <div>
              {label}
              <strong>{name || id}</strong>
              {name && name !== id && <code>{id}</code>}
            </div>
          </React.Fragment>
        )
      })}
    </div>
  )
}

function EdgeInsertionAction({ connectionId }: { connectionId: string }) {
  const { t } = useTranslation()
  const helpId = React.useId()
  const { options, reason, insert } = useConnectionInsertion(connectionId)
  const help =
    reason === 'structured'
      ? t('studio.insertStructured')
      : reason === 'opaqueGeometry'
        ? t('studio.insertGeometry')
        : t('studio.insertUnavailable')
  return (
    <div className="studio-edge-insert">
      <Dropdown
        trigger={['click']}
        disabled={Boolean(reason)}
        menu={{
          items: options.map((option) => ({
            key: option.type,
            label: option.label,
            onClick: () => insert(option.type),
          })),
        }}
      >
        <Button
          block
          color="primary"
          variant="filled"
          disabled={Boolean(reason)}
          icon={<PlusOutlined aria-hidden="true" />}
          aria-label={t('studio.insertNode')}
          aria-describedby={helpId}
        >
          {t('studio.insertNode')}
          <DownOutlined aria-hidden />
        </Button>
      </Dropdown>
      <span id={helpId} className="studio-edge-insert-hint">
        {reason ? help : t('studio.insertHelp')}
      </span>
    </div>
  )
}

function EdgePathActions({ edge }: { edge: ProcessConnection }) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const dispatch = useAppDispatch()
  const store = useStore<RootState>()
  const { graphRef } = useDesignerContext()
  const editor = useAppSelector((state) => state.editor.present)

  const currentConnection = () => {
    const current = store.getState().editor.present
    if (
      current.isLoading ||
      current.documentRequestId !== editor.documentRequestId ||
      current.connectionScope !== editor.connectionScope
    )
      return undefined
    return current.currentProcess?.connections.find((connection) => connection.id === edge.id)
  }

  const addPoint = () => {
    const current = currentConnection()
    const graph = graphRef.current
    if (!current || !graph) return
    const waypoints = createWaypointInsertion(graph, current)
    if (!waypoints) {
      message.info(t('designer.edge.pointUnavailable'))
      return
    }
    dispatch(
      updateConnection({
        id: current.id,
        expectedScope: editor.connectionScope,
        updates: { waypoints },
      })
    )
  }

  const resetPath = () => {
    const current = currentConnection()
    if (!current?.waypoints?.length) return
    dispatch(
      updateConnection({
        id: current.id,
        expectedScope: editor.connectionScope,
        updates: { waypoints: undefined },
      })
    )
  }

  return (
    <Form.Item label={t('designer.edge.path')} extra={t('designer.edge.pathHelp')}>
      <Flex className="edge-actions" gap={6} wrap role="group" aria-label={t('designer.edge.path')}>
        <Button
          icon={<PlusOutlined aria-hidden />}
          disabled={editor.isLoading || !graphRef.current}
          onClick={addPoint}
        >
          {t('designer.edge.addPoint')}
        </Button>
        <Button
          icon={<UndoOutlined aria-hidden />}
          disabled={editor.isLoading || !edge.waypoints?.length}
          onClick={resetPath}
        >
          {t('designer.edge.resetPath')}
        </Button>
      </Flex>
    </Form.Item>
  )
}

function useEdgeFieldDraft({
  edge,
  documentId,
  connectionScope,
  expressionEnabled,
}: {
  edge: ProcessConnection | null
  documentId: string | null
  connectionScope: string | null
  expressionEnabled: boolean
}) {
  const dispatch = useAppDispatch()
  const [form] = Form.useForm()
  const [fieldDraft, setFieldDraft] = useState<{
    edge: ProcessConnection
    documentId: string | null
    connectionScope: string | null
    updates: EdgeFields
  } | null>(null)
  const draftFields =
    edge &&
    fieldDraft?.edge === edge &&
    fieldDraft.documentId === documentId &&
    fieldDraft.connectionScope === connectionScope
      ? fieldDraft.updates
      : null
  usePendingFieldDraft(documentId, Boolean(draftFields))

  useEffect(() => {
    setFieldDraft(null)
    if (edge) {
      form.setFieldsValue({
        name: edge.name || '',
        condition: expressionEnabled ? edge.condition || '' : '',
      })
    }
  }, [edge, expressionEnabled, form])

  const handleCommit = () => {
    if (!edge || !draftFields) return
    setFieldDraft(null)
    dispatch(
      updateConnection({ id: edge.id, expectedScope: connectionScope, updates: draftFields })
    )
  }

  const handleFieldsChange = (changed: EdgeFields) => {
    if (!edge) return
    const updates = edgeFieldUpdates(changed, edge, expressionEnabled)
    setFieldDraft(
      Object.keys(updates).length ? { edge, documentId, connectionScope, updates } : null
    )
  }

  return {
    form,
    handleCommit,
    handleFieldsChange,
    condition: draftFields?.condition ?? edge?.condition,
  }
}

const EdgePropertiesPanel = React.memo(function EdgePropertiesPanel({
  edge,
  onClose,
}: EdgePropertiesPanelProps) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const [exprEditorOpen, setExprEditorOpen] = useState(false)
  const documentId = useAppSelector((state) => state.editor.present.documentRequestId)
  const connectionScope = useAppSelector((state) => state.editor.present.connectionScope)
  const variables = useExpressionVariables()
  const currentProcess = useAppSelector(selectCurrentProcess)
  const capabilities =
    currentProcess && edge ? resolveEdgeCapabilities(currentProcess, edge) : undefined
  const expressionEnabled = Boolean(capabilities?.supportsExpression && !capabilities.isBpmnDefault)
  const { form, handleCommit, handleFieldsChange, condition } = useEdgeFieldDraft({
    edge,
    documentId,
    connectionScope,
    expressionEnabled,
  })

  useLayoutEffect(() => {
    setExprEditorOpen(false)
  }, [documentId, connectionScope, edge?.id])

  if (!edge || !capabilities) {
    return <EmptyEdgeProperties />
  }
  const conditionPosition = capabilities.conditions.indexOf(edge.id)

  return (
    <section className="edge-inspector" aria-label={t('designer.edge.title')}>
      <Flex align="center" gap={10}>
        <NodeIndexOutlined aria-hidden />
        <div style={{ flex: 1 }}>
          <strong>{t('designer.edge.title')}</strong>
          <code>{edge.id}</code>
        </div>
        {onClose && (
          <Button
            type="text"
            size="small"
            icon={<CloseOutlined />}
            onClick={onClose}
            aria-label={t('common.cancel')}
          />
        )}
      </Flex>
      <EdgeInfo edge={edge} />
      <Form form={form} layout="vertical" autoComplete="off" onValuesChange={handleFieldsChange}>
        <EdgeFormFields
          expressionEnabled={expressionEnabled}
          condition={condition}
          defaultBranch={capabilities.defaultBranch}
          onCommit={handleCommit}
          onOpenExpressionEditor={() => setExprEditorOpen(true)}
        />
        {capabilities.supportsExpression ? (
          <BranchDefaultControl
            edge={edge}
            expectedScope={connectionScope}
            bpmn={capabilities.modelType === 'BPMN'}
            defaultBranch={capabilities.defaultBranch}
            otherDefault={capabilities.otherDefault}
          />
        ) : (
          edge.condition !== undefined && (
            <Button
              size="small"
              onClick={() =>
                dispatch(
                  updateConnection({
                    id: edge.id,
                    expectedScope: connectionScope,
                    updates: { condition: undefined },
                  })
                )
              }
            >
              {t('designer.edge.removeCondition')}
            </Button>
          )
        )}
        {conditionPosition >= 0 && capabilities.conditions.length > 1 && (
          <Form.Item
            label={
              <Flex component="span" align="center" gap={8} wrap>
                {t('designer.edge.conditionOrder')}
                <strong aria-live="polite">
                  {conditionPosition + 1} / {capabilities.conditions.length}
                </strong>
              </Flex>
            }
            extra={t('designer.edge.firstMatch')}
          >
            <Flex
              className="edge-actions"
              gap={6}
              wrap
              role="group"
              aria-label={t('designer.edge.conditionOrder')}
            >
              <Button
                icon={<ArrowUpOutlined aria-hidden />}
                disabled={conditionPosition === 0}
                onClick={() =>
                  dispatch(moveExclusiveCondition({ connectionId: edge.id, offset: -1 }))
                }
              >
                {t('designer.edge.earlier')}
              </Button>
              <Button
                icon={<ArrowDownOutlined aria-hidden />}
                disabled={conditionPosition + 1 === capabilities.conditions.length}
                onClick={() =>
                  dispatch(moveExclusiveCondition({ connectionId: edge.id, offset: 1 }))
                }
              >
                {t('designer.edge.later')}
              </Button>
            </Flex>
          </Form.Item>
        )}
        <EdgeInsertionAction connectionId={edge.id} />
        <EdgePathActions edge={edge} />
      </Form>

      {expressionEnabled && (
        <ConditionExpressionEditor
          key={JSON.stringify([documentId, connectionScope, edge.id])}
          visible={exprEditorOpen}
          condition={edge.condition || ''}
          type={capabilities.modelType}
          variables={variables}
          onOk={(condition) => {
            dispatch(
              updateConnection({
                id: edge.id,
                expectedScope: connectionScope,
                updates: { condition },
              })
            )
            form.setFieldValue('condition', condition)
            setExprEditorOpen(false)
          }}
          onCancel={() => setExprEditorOpen(false)}
        />
      )}
    </section>
  )
})

EdgePropertiesPanel.displayName = 'EdgePropertiesPanel'

export default EdgePropertiesPanel
