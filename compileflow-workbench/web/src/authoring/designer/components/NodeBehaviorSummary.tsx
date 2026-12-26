import { CloseOutlined, CopyOutlined } from '@ant-design/icons'
import { App, Button, Form, Input } from 'antd'
import { useTranslation } from 'react-i18next'

import { useNodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'
import { mappingValueConflict, type VariableMapping } from '@/shared/processes/types/action'
import type { ProcessNode } from '@/shared/processes/types/flowDefinition'

import { nodeAccent } from './nodeAccent'
import { NodeGlyph } from './NodeGlyph'

import './NodeBehaviorSummary.css'

interface Fact {
  label: string
  value: string
}

function textValue(value: unknown): string | undefined {
  return typeof value === 'string' && value.trim()
    ? value
    : typeof value === 'number' && Number.isFinite(value)
      ? String(value)
      : undefined
}

function policyFacts(value: unknown, fields: readonly [string, string][]): Fact[] {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return []
  const policy = value as Record<string, unknown>
  return fields.flatMap(([key, label]) => {
    const text = textValue(policy[key])
    return text === undefined ? [] : [{ label, value: text }]
  })
}

function executionPolicyFacts(action: Record<string, unknown>): Fact[] {
  return action.execution === 'effect'
    ? policyFacts(action.effectPolicy, [
        ['recovery', 'studio.recovery'],
        ['maxAttempts', 'designer.props.common.effectMaxAttempts'],
        ['maxReconcileAttempts', 'studio.maxReconcileAttempts'],
        ['recoveryDelay', 'studio.recoveryDelay'],
      ])
    : policyFacts(action.invocationPolicy, [
        ['timeout', 'studio.timeout'],
        ['attemptTimeout', 'studio.attemptTimeout'],
        ['maxAttempts', 'studio.maxAttempts'],
      ])
}

function describeAction(
  props: Record<string, unknown>
): { kind: string; facts: Fact[] } | undefined {
  const action = props.action
  if (!action || typeof action !== 'object' || Array.isArray(action)) return undefined
  const entry = action as Record<string, unknown>
  const candidates: [string, unknown][] = [
    ['designer.props.common.execution', entry.execution],
    ['studio.component', entry.bean],
    ['studio.class', entry.className],
    ['studio.method', entry.method],
    ['studio.language', entry.language],
  ]
  const facts = candidates.flatMap(([label, value]) => {
    const text = textValue(value)
    return text ? [{ label, value: text }] : []
  })
  return {
    kind: entry.execution === 'effect' ? 'studio.effectBehavior' : 'studio.actionBehavior',
    facts: [...facts, ...executionPolicyFacts(entry)],
  }
}

export function describeNodeBehavior(node: ProcessNode): { kind: string; facts: Fact[] } {
  const props: Record<string, unknown> = node.properties
  const facts: Fact[] = []
  const field = (label: string, value: unknown) => {
    const text = textValue(value)
    if (text !== undefined) facts.push({ label, value: text })
  }
  if (node.type === 'waitTask' || node.type === 'bpmn:ReceiveTask') {
    field('studio.event', props.event ?? props.messageRef)
    field('studio.deadline', props.deadlineAt)
    field('studio.deadlineExpression', props.deadlineAtExpression)
    field('studio.timeout', props.timeout)
    field('studio.timeoutExpression', props.timeoutExpression)
    field('studio.outcome', props.outcomeVariable)
    field('studio.resolvedAtTarget', props.resolvedAtVariable)
    return { kind: 'studio.waitBehavior', facts }
  }
  if (node.type === 'timerTask') {
    field('studio.duration', props.duration)
    field('studio.durationExpression', props.durationExpression)
    field('studio.wakeAt', props.wakeAt)
    field('studio.wakeAtExpression', props.wakeAtExpression)
    return { kind: 'studio.timerBehavior', facts }
  }
  if (node.type === 'foreach' || node.type === 'while') {
    field('studio.collection', props.collection)
    field('studio.item', props.item)
    field('studio.indexVariable', props.index)
    field('studio.maxIterations', props.maxIterations)
    field('studio.condition', props.condition)
    field('designer.props.node.loop.execution', props.execution)
    return { kind: 'studio.loopBehavior', facts }
  }
  if (node.type === 'bpmn:ScriptTask') {
    field('designer.props.common.execution', props.execution)
    field('studio.language', props.scriptFormat)
    return {
      kind: props.execution === 'effect' ? 'studio.effectBehavior' : 'studio.actionBehavior',
      facts: [...facts, ...executionPolicyFacts(props)],
    }
  }
  const actionSummary = describeAction(props)
  if (actionSummary) return actionSummary
  if (node.type === 'bpmCall' || node.type === 'bpmn:CallActivity') {
    field('studio.target', props.code ?? props.calledElement)
    field('studio.version', props.version)
    field('studio.classpath', props.classpath)
    return { kind: 'studio.callBehavior', facts }
  }
  return { kind: 'studio.definitionBehavior', facts }
}

export function declaredMappings(node: ProcessNode): readonly VariableMapping[] {
  const props: Record<string, unknown> = node.properties
  const action = props.action
  const actionMappings =
    action && typeof action === 'object' ? (action as Record<string, unknown>).mappings : undefined
  const raw = actionMappings ?? props.mappings ?? props.callMappings ?? props.waitOutputs
  return Array.isArray(raw)
    ? raw.filter((value): value is VariableMapping => {
        return Boolean(
          value &&
          typeof value === 'object' &&
          ['input', 'output'].includes(value.direction) &&
          typeof value.target === 'string'
        )
      })
    : []
}

function mappingSource(
  mapping: VariableMapping,
  action: boolean
): { key?: string; value?: string } {
  if (mapping.direction === 'output') {
    if (action && mapping.source === undefined) return { key: 'studio.actionResult' }
    return { value: typeof mapping.source === 'string' ? mapping.source : undefined }
  }
  if (
    mappingValueConflict(mapping) ||
    (mapping.metadata !== undefined &&
      (mapping.source !== undefined || mapping.value !== undefined))
  )
    return { key: 'studio.mappingConflict' }
  if (typeof mapping.metadata === 'string')
    return { key: 'studio.metadataSource', value: mapping.metadata }
  if (typeof mapping.value === 'string')
    return { key: 'studio.literalSource', value: JSON.stringify(mapping.value) }
  return { value: typeof mapping.source === 'string' ? mapping.source : undefined }
}

function MappingSummary({ node }: { node: ProcessNode }) {
  const { t } = useTranslation()
  const mappings = declaredMappings(node)
  const action = node.type === 'bpmn:ScriptTask' || 'action' in node.properties
  if (!mappings.length) return null
  return (
    <div className="studio-mapping-summary">
      <small>{t('studio.declaredMappings')}</small>
      <ul>
        {mappings.map((mapping, index) => {
          const input = mapping.direction === 'input'
          const source = mappingSource(mapping, action)
          return (
            <li key={index}>
              <span>{t(input ? 'studio.inputMapping' : 'studio.outputMapping')}</span>
              <code>
                {source.key
                  ? t(source.key, { value: source.value })
                  : (source.value ?? t('studio.unspecifiedSource'))}
              </code>
              <span aria-hidden="true">→</span>
              <code>{mapping.target || t('studio.unspecifiedSource')}</code>
            </li>
          )
        })}
      </ul>
    </div>
  )
}

export function NodeBehaviorSummary({
  node,
  onRename,
  onClose,
  comparison,
}: {
  node: ProcessNode
  onRename: (name: string) => void
  onClose?: () => void
  comparison?: React.ReactNode
}) {
  const { t } = useTranslation()
  const type = useNodeDisplayLabel(node.type)
  const { kind, facts } = describeNodeBehavior(node)
  const { message } = App.useApp()
  const copyId = async () => {
    try {
      await navigator.clipboard.writeText(node.id)
      message.success(t('code.copySuccess'))
    } catch {
      message.warning(t('studio.copyIdError'))
    }
  }
  const count = declaredMappings(node).length
  const context = facts.find(
    (f) =>
      f.label === 'studio.language' ||
      f.label === 'studio.event' ||
      f.label === 'studio.method' ||
      f.label === 'studio.duration'
  )
  return (
    <section
      style={{ '--accent': nodeAccent(node.type) } as React.CSSProperties}
      className="studio-node-summary"
      aria-label={t('studio.behavior')}
    >
      <div className="studio-node-identity">
        <span className="studio-node-symbol" aria-hidden="true">
          <NodeGlyph type={node.type} />
        </span>
        <small>{type}</small>
        {comparison}
        {onClose && (
          <Button
            type="text"
            size="small"
            icon={<CloseOutlined />}
            onClick={onClose}
            aria-label={t('designer.props.common.close')}
          />
        )}
        <button
          className="studio-copy-id"
          type="button"
          onClick={copyId}
          aria-label={t('studio.copyNodeId')}
          title={t('studio.copyNodeId')}
        >
          <code>{node.id}</code>
          <CopyOutlined aria-hidden="true" />
        </button>
      </div>
      <Form layout="vertical" size="small" className="studio-node-name">
        <Form.Item label={t('designer.props.nodeName')} required>
          <Input
            aria-label={t('designer.props.nodeName')}
            placeholder={t('designer.props.nodeNamePlaceholder')}
            value={node.name ?? ''}
            onChange={(event) => onRename(event.target.value)}
          />
        </Form.Item>
      </Form>
      <details className="studio-node-behavior">
        <summary>
          {t('studio.behavior')}
          <span>
            {[context?.value, count ? t('studio.declaredMappings') + ' ' + count : undefined]
              .filter(Boolean)
              .join(' · ')}
          </span>
        </summary>
        <div className="studio-behavior-content">
          <strong>{t(kind)}</strong>
          {facts.length > 0 && (
            <dl>
              {facts.map((fact) => (
                <div key={fact.label}>
                  <dt>{t(fact.label)}</dt>
                  <dd>{fact.value}</dd>
                </div>
              ))}
            </dl>
          )}
          <MappingSummary node={node} />
        </div>
      </details>
    </section>
  )
}
