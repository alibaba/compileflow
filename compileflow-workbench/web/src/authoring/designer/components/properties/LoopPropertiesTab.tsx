import { AutoComplete, Collapse, Form, Input, InputNumber, Select } from 'antd'
import type { CSSProperties } from 'react'
import { useCallback, useMemo } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppDispatch, useAppSelector } from '@/app/hooks'
import { suggestCollectionItemType } from '@/shared/processes/types/collectionItemType'
import { MAX_LOOP_ITERATIONS } from '@/shared/processes/types/loopLimits'
import { isContainerChildCandidate } from '@/shared/processes/types/nodeHierarchy'
import {
  TBBPM_STRUCTURED_SCOPE_CHILD_NODE_TYPES,
  type TbbpmNode,
} from '@/shared/processes/types/tbbpm'

import { usePropertyChange } from '../../hooks/usePropertyChange'
import { usePropertyLabels } from '../../hooks/usePropertyLabels'
import {
  replaceContainerChildren,
  selectCurrentProcess,
  selectTbbpmNodes,
} from '../../store/editorSlice'

import { InvalidPropertyValue } from './InvalidPropertyValue'
import { PropertiesTabLayout } from './PropertiesTabLayout'
import { PropertyValueGuard } from './PropertyValueGuard'

type LoopUpdates = Partial<TbbpmNode['properties']>

interface LoopPropertiesTabProps {
  node: TbbpmNode
  onUpdate: (_nodeId: string, _updates: LoopUpdates) => void
}

const CODE_FONT_STYLE: CSSProperties = {
  fontFamily: 'Monaco, Consolas, monospace',
  fontSize: 12,
}

function ExampleBox({ examples }: { examples: string[] }) {
  return (
    <div style={{ ...CODE_FONT_STYLE, overflowWrap: 'anywhere' }}>
      {examples.map((example, index) => (
        <div key={index}>{example}</div>
      ))}
    </div>
  )
}

function WhileSection({
  node,
  onInputChange,
  onUpdate,
}: {
  node: TbbpmNode
  onInputChange: ReturnType<typeof usePropertyChange>['handleInputChange']
  onUpdate: LoopPropertiesTabProps['onUpdate']
}) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()

  return (
    <>
      <Form.Item
        label={t('designer.props.node.loop.whileExpr')}
        required
        help={t('designer.props.node.loop.whileExprHelp')}
      >
        <PropertyValueGuard
          value={node.properties.condition}
          kind="string"
          onClear={() => onUpdate(node.id, { condition: undefined })}
        >
          <Input.TextArea
            value={node.properties.condition || ''}
            onChange={onInputChange('condition')}
            placeholder={labels.phLoopWhile}
            aria-label={t('designer.props.node.loop.whileExpr')}
            rows={3}
            style={CODE_FONT_STYLE}
          />
        </PropertyValueGuard>
      </Form.Item>
      <Form.Item
        label={t('designer.props.node.loop.maxIterations')}
        required
        help={t('designer.props.node.loop.limitBehaviorHint')}
      >
        <PropertyValueGuard
          value={node.properties.maxIterations}
          kind="number"
          onClear={() => onUpdate(node.id, { maxIterations: undefined })}
        >
          <InputNumber
            min={1}
            max={MAX_LOOP_ITERATIONS}
            precision={0}
            value={node.properties.maxIterations}
            onChange={(value) => onUpdate(node.id, { maxIterations: value ?? undefined })}
            aria-label={t('designer.props.node.loop.maxIterations')}
          />
        </PropertyValueGuard>
      </Form.Item>
    </>
  )
}

function ForEachSection({
  node,
  onInputChange,
  onUpdate,
}: {
  node: TbbpmNode
  onInputChange: ReturnType<typeof usePropertyChange>['handleInputChange']
  onUpdate: LoopPropertiesTabProps['onUpdate']
}) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()
  const processVariables = useAppSelector(selectCurrentProcess)?.variables ?? []
  const suggestedType = suggestCollectionItemType(
    processVariables.find((variable) => variable.name === node.properties.collection)?.type
  )

  return (
    <>
      <Form.Item
        label={t('designer.props.node.loop.collection')}
        required
        help={t('designer.props.node.loop.collectionHelp')}
      >
        <PropertyValueGuard
          value={node.properties.collection}
          kind="string"
          onClear={() => onUpdate(node.id, { collection: undefined })}
        >
          <Input
            value={node.properties.collection || ''}
            onChange={onInputChange('collection')}
            placeholder={labels.phLoopCollection}
            aria-label={t('designer.props.node.loop.collection')}
          />
        </PropertyValueGuard>
      </Form.Item>
      <Form.Item
        label={t('designer.props.node.loop.item')}
        required
        help={t('designer.props.node.loop.itemHelp')}
      >
        <PropertyValueGuard
          value={node.properties.item}
          kind="string"
          onClear={() => onUpdate(node.id, { item: undefined })}
        >
          <Input
            value={node.properties.item || ''}
            onChange={onInputChange('item')}
            placeholder={labels.phLoopElement}
            aria-label={t('designer.props.node.loop.item')}
          />
        </PropertyValueGuard>
      </Form.Item>
      <Form.Item
        label={t('designer.props.node.loop.itemType')}
        required
        help={t('designer.props.node.loop.itemTypeHelp')}
      >
        <PropertyValueGuard
          value={node.properties.itemType}
          kind="string"
          onClear={() => onUpdate(node.id, { itemType: undefined })}
        >
          <AutoComplete
            value={node.properties.itemType || ''}
            onChange={(itemType) => onUpdate(node.id, { itemType })}
            options={suggestedType ? [{ value: suggestedType }] : []}
            placeholder={labels.phLoopElementClass}
            aria-label={t('designer.props.node.loop.itemType')}
          />
        </PropertyValueGuard>
      </Form.Item>
    </>
  )
}

function ForEachExecutionField({
  node,
  onUpdate,
}: Pick<LoopPropertiesTabProps, 'node' | 'onUpdate'>) {
  const { t } = useTranslation()

  return (
    <Form.Item
      label={t('designer.props.node.loop.execution')}
      help={t('designer.props.node.loop.executionHelp')}
    >
      <PropertyValueGuard
        value={node.properties.execution}
        kind="string"
        onClear={() => onUpdate(node.id, { execution: undefined })}
      >
        <Select
          value={node.properties.execution ?? 'sequential'}
          onChange={(execution) => onUpdate(node.id, { execution })}
          aria-label={t('designer.props.node.loop.execution')}
          options={[
            {
              value: 'sequential',
              label: t('designer.props.node.loop.sequentialExecution'),
            },
            { value: 'parallel', label: t('designer.props.node.loop.parallelExecution') },
          ]}
        />
      </PropertyValueGuard>
    </Form.Item>
  )
}

function LoopIndexField({ node, onUpdate }: Pick<LoopPropertiesTabProps, 'node' | 'onUpdate'>) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()

  return (
    <Form.Item
      label={t('designer.props.node.loop.index')}
      help={t('designer.props.node.loop.indexHelp')}
    >
      <PropertyValueGuard
        value={node.properties.index}
        kind="string"
        onClear={() => onUpdate(node.id, { index: undefined })}
      >
        <Input
          value={node.properties.index || ''}
          onChange={(event) => onUpdate(node.id, { index: event.target.value || undefined })}
          placeholder={node.type === 'while' ? labels.phLoopIteration : labels.phLoopIndex}
          aria-label={t('designer.props.node.loop.index')}
        />
      </PropertyValueGuard>
    </Form.Item>
  )
}

function ForEachOutputFields({
  node,
  onUpdate,
}: Pick<LoopPropertiesTabProps, 'node' | 'onUpdate'>) {
  const { t } = useTranslation()
  const output = node.properties.output
  if (
    output !== undefined &&
    (typeof output !== 'object' || output === null || Array.isArray(output))
  ) {
    return (
      <Form.Item
        label={
          t('designer.props.node.loop.outputTarget') +
          ' / ' +
          t('designer.props.node.loop.outputSource')
        }
      >
        <InvalidPropertyValue onClear={() => onUpdate(node.id, { output: undefined })} />
      </Form.Item>
    )
  }
  const updateOutput = (field: 'target' | 'source', value: string) => {
    const current = node.properties.output
    const output = current
      ? { ...current, [field]: value }
      : { target: '', source: '', [field]: value }
    const empty =
      (output.target === '' || output.target === undefined) &&
      (output.source === '' || output.source === undefined) &&
      Object.keys(output).every((key) => key === 'target' || key === 'source')
    onUpdate(node.id, { output: empty ? undefined : output })
  }
  const clearOutput = (field: 'target' | 'source') => {
    const output = node.properties.output
    if (output) onUpdate(node.id, { output: { ...output, [field]: '' } })
  }
  return (
    <>
      <Form.Item
        label={t('designer.props.node.loop.outputTarget')}
        help={t('designer.props.node.loop.outputTargetHelp')}
      >
        <PropertyValueGuard
          value={node.properties.output?.target}
          kind="string"
          onClear={() => clearOutput('target')}
        >
          <Input
            value={node.properties.output?.target || ''}
            onChange={(event) => updateOutput('target', event.target.value)}
            aria-label={t('designer.props.node.loop.outputTarget')}
          />
        </PropertyValueGuard>
      </Form.Item>
      <Form.Item
        label={t('designer.props.node.loop.outputSource')}
        help={t('designer.props.node.loop.outputSourceHelp')}
      >
        <PropertyValueGuard
          value={node.properties.output?.source}
          kind="string"
          onClear={() => clearOutput('source')}
        >
          <Input
            value={node.properties.output?.source || ''}
            onChange={(event) => updateOutput('source', event.target.value)}
            aria-label={t('designer.props.node.loop.outputSource')}
          />
        </PropertyValueGuard>
      </Form.Item>
    </>
  )
}

function LoopBodySection({ node, nodes }: { node: TbbpmNode; nodes: TbbpmNode[] }) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const nodesById = useMemo(
    () => new Map(nodes.map((candidate) => [candidate.id, candidate])),
    [nodes]
  )
  const candidates = useMemo(
    () =>
      nodes.filter(
        (candidate) =>
          TBBPM_STRUCTURED_SCOPE_CHILD_NODE_TYPES.has(candidate.type) &&
          !(
            node.properties.execution === 'parallel' &&
            candidate.type === 'break' &&
            candidate.parentId !== node.id
          ) &&
          isContainerChildCandidate(node, candidate, nodesById)
      ),
    [node, nodes, nodesById]
  )
  const selectedIds = useMemo(
    () =>
      nodes.filter((candidate) => candidate.parentId === node.id).map((candidate) => candidate.id),
    [node.id, nodes]
  )

  const handleChange = useCallback(
    (childIds: string[]) => {
      dispatch(replaceContainerChildren({ parentId: node.id, childIds }))
    },
    [dispatch, node.id]
  )

  return (
    <Form.Item
      label={t('designer.props.node.loop.bodyNodes')}
      required
      help={t('designer.props.node.loop.bodyNodesHelp')}
    >
      <Select
        mode="multiple"
        value={selectedIds}
        onChange={handleChange}
        options={candidates.map((candidate) => ({
          value: candidate.id,
          label: `${candidate.name || candidate.id} (${candidate.id})`,
        }))}
        placeholder={t('designer.props.node.loop.bodyNodesPlaceholder')}
        optionFilterProp="label"
        aria-label={t('designer.props.node.loop.bodyNodes')}
      />
    </Form.Item>
  )
}

function LoopHelp({ isWhile, parallel }: { isWhile: boolean; parallel: boolean }) {
  const { t } = useTranslation()

  return (
    <Collapse
      size="small"
      ghost
      items={[
        {
          key: 'examples',
          label: t('designer.props.exampleTitle'),
          children: (
            <ExampleBox
              examples={
                isWhile
                  ? ['counter < 10', 'hasNext == true', '!finished && maxAttempts < 3']
                  : [
                      `${t('designer.props.node.loop.collection')}: orderList`,
                      `${t('designer.props.node.loop.item')}: order`,
                      `${t('designer.props.node.loop.itemType')}: com.example.Order`,
                    ]
              }
            />
          ),
        },
        {
          key: 'control',
          label: t('designer.props.node.loop.controlTitle'),
          children: (
            <>
              {!parallel && (
                <div>
                  <code>break</code> {t('designer.props.node.loop.breakDesc')}
                </div>
              )}
              <div>
                <code>continue</code> {t('designer.props.node.loop.continueDesc')}
              </div>
            </>
          ),
        },
      ]}
    />
  )
}

export function LoopPropertiesTab({ node, onUpdate }: LoopPropertiesTabProps) {
  const { t } = useTranslation()
  const nodes = useAppSelector(selectTbbpmNodes)
  const isWhile = node.type === 'while'
  const { handleInputChange } = usePropertyChange(node.id, onUpdate)

  return (
    <PropertiesTabLayout
      title={t(
        isWhile ? 'designer.props.node.loop.whileTitle' : 'designer.props.node.loop.forEachTitle'
      )}
      description={t(
        isWhile ? 'designer.props.node.loop.whileDesc' : 'designer.props.node.loop.forEachDesc'
      )}
    >
      {isWhile ? (
        <WhileSection node={node} onInputChange={handleInputChange} onUpdate={onUpdate} />
      ) : (
        <ForEachSection node={node} onInputChange={handleInputChange} onUpdate={onUpdate} />
      )}
      <LoopBodySection node={node} nodes={nodes} />
      {!isWhile && <ForEachExecutionField node={node} onUpdate={onUpdate} />}
      <LoopIndexField node={node} onUpdate={onUpdate} />
      {!isWhile && <ForEachOutputFields node={node} onUpdate={onUpdate} />}
      <LoopHelp
        key={node.id}
        isWhile={isWhile}
        parallel={!isWhile && node.properties.execution === 'parallel'}
      />
    </PropertiesTabLayout>
  )
}
