import { Button, Divider, Form, Input, InputNumber, Select, Switch } from 'antd'
import { useTranslation } from 'react-i18next'

import type {
  ActionExecution,
  EffectPolicy,
  EffectRecovery,
  ReconcileActionDefinition,
} from '@/shared/processes/types/action'
import {
  hasStaticRecoverySettings,
  isRecoveryPlanVariable,
} from '@/shared/processes/types/effectPolicy'
import { isPolicyObject } from '@/shared/processes/types/policyShape'
import type { VisibleVariableTypes } from '@/shared/processes/types/visibleActionVariables'

import { ReconcileActionEditor } from './ActionEditor'

interface EffectPolicyFieldsProps {
  execution?: ActionExecution
  value?: EffectPolicy
  visibleVariables: VisibleVariableTypes
  onChange: (value: EffectPolicy | undefined) => void
}

export function EffectPolicyFields({
  execution,
  value,
  visibleVariables,
  onChange,
}: EffectPolicyFieldsProps) {
  const { t } = useTranslation()
  const update = (patch: Partial<EffectPolicy>) => onChange({ ...value, ...patch })
  const inapplicable = execution !== 'effect'
  const invalidShape = value !== undefined && !isRenderableEffectPolicy(value)
  if (inapplicable && value === undefined) return null

  return (
    <>
      <Divider style={{ margin: '24px 0 16px' }}>
        {t('designer.props.section.effectPolicyTitle')}
      </Divider>
      <Form.Item
        label={t('designer.props.common.effectPolicyEnabled')}
        validateStatus={inapplicable || invalidShape ? 'error' : undefined}
        help={
          invalidShape
            ? t('designer.props.common.policyInvalidShape')
            : inapplicable
              ? t('designer.props.common.effectPolicyInapplicable')
              : undefined
        }
      >
        <Switch
          checked={value !== undefined}
          onChange={(enabled) => {
            if (!enabled || !inapplicable) onChange(enabled ? { recovery: 'manual' } : undefined)
          }}
          aria-label={t('designer.props.common.effectPolicyEnabled')}
        />
      </Form.Item>
      {value !== undefined && !inapplicable && !invalidShape && (
        <RecoveryPolicySourceFields
          value={value}
          visibleVariables={visibleVariables}
          onChange={onChange}
          update={update}
        />
      )}
    </>
  )
}

interface PolicyFieldsProps {
  value: EffectPolicy
  onChange: (value: EffectPolicy) => void
  update: (patch: Partial<EffectPolicy>) => void
}

function RecoveryPolicySourceFields({
  value,
  visibleVariables,
  onChange,
  update,
}: PolicyFieldsProps & { visibleVariables: VisibleVariableTypes }) {
  const { t } = useTranslation()
  const dynamic = value.recoveryPlanVariable !== undefined
  const conflict = dynamic && hasStaticRecoverySettings(value)
  const selected = conflict ? null : dynamic ? 'dynamic' : 'static'
  const choose = (mode: 'static' | 'dynamic') => {
    if (mode === 'dynamic') {
      onChange({
        recoveryPlanVariable: value.recoveryPlanVariable ?? '',
        reconcileAction: value.reconcileAction,
      })
      return
    }
    if (conflict) {
      onChange({ ...value, recoveryPlanVariable: undefined })
      return
    }
    // Selecting a source does not authorize automatic recovery. Keep the existing
    // adapter as a repairable draft until the author chooses reconcile or removes it.
    onChange({ recovery: 'manual', reconcileAction: value.reconcileAction })
  }
  return (
    <>
      <Form.Item
        label={t('designer.props.common.effectPolicyMode')}
        validateStatus={conflict ? 'error' : undefined}
        help={conflict ? t('designer.props.common.chooseOneSource') : undefined}
      >
        <Select<'static' | 'dynamic'>
          value={selected}
          placeholder={t('designer.props.common.chooseOneSource')}
          aria-label={t('designer.props.common.effectPolicyMode')}
          options={[
            { value: 'static', label: t('designer.props.common.effectPolicyStatic') },
            { value: 'dynamic', label: t('designer.props.common.effectPolicyDynamic') },
          ]}
          onChange={choose}
        />
      </Form.Item>
      {selected === 'dynamic' && (
        <DynamicEffectPolicyFields
          value={value}
          visibleVariables={visibleVariables}
          onChange={onChange}
          update={update}
        />
      )}
      {selected === 'static' && (
        <StaticEffectPolicyFields value={value} onChange={onChange} update={update} />
      )}
    </>
  )
}

function DynamicEffectPolicyFields({
  value,
  visibleVariables,
  onChange,
  update,
}: PolicyFieldsProps & { visibleVariables: VisibleVariableTypes }) {
  const { t } = useTranslation()
  const variables = visibleVariables
  const rawName: unknown = value.recoveryPlanVariable
  const name = typeof rawName === 'string' ? rawName : ''
  const invalid = !isRecoveryPlanVariable(rawName, variables)
  const options = [...variables.keys()]
    .filter((candidate) => isRecoveryPlanVariable(candidate, variables))
    .map((candidate) => ({ value: candidate, label: candidate, disabled: false }))
  if (invalid && name) options.push({ value: name, label: name, disabled: true })
  return (
    <>
      <Form.Item
        label={t('designer.props.common.recoveryPlanVariable')}
        required
        validateStatus={invalid ? 'error' : undefined}
        help={t(
          invalid
            ? 'designer.props.common.recoveryPlanVariableInvalid'
            : 'designer.props.common.recoveryPlanVariableHelp'
        )}
      >
        <Select
          value={name || undefined}
          options={options}
          showSearch
          optionFilterProp="label"
          placeholder={t('designer.props.common.recoveryPlanVariableEmpty')}
          notFoundContent={t('designer.props.common.recoveryPlanVariableEmpty')}
          onChange={(recoveryPlanVariable) => update({ recoveryPlanVariable })}
          aria-label={t('designer.props.common.recoveryPlanVariable')}
        />
      </Form.Item>
      <ReconcileActionFields value={value} onChange={onChange} optional />
    </>
  )
}

function StaticEffectPolicyFields({ value, onChange, update }: PolicyFieldsProps) {
  const { t } = useTranslation()
  const recovery = value.recovery ?? 'manual'
  return (
    <>
      <StaticPolicyConflict value={value} onChange={onChange} />
      <Form.Item
        label={t('designer.props.common.effectRecovery')}
        help={t(`designer.props.common.effectRecoveryHelp.${recovery}`)}
      >
        <Select<EffectRecovery>
          value={recovery}
          options={[
            { value: 'manual', label: t('designer.props.common.effectRecoveryManual') },
            { value: 'retry', label: t('designer.props.common.effectRecoveryRetry') },
            { value: 'reconcile', label: t('designer.props.common.effectRecoveryReconcile') },
          ]}
          onChange={(nextRecovery) =>
            onChange({
              ...defaultStaticPolicy(nextRecovery),
              ...(nextRecovery === 'reconcile' && value.reconcileAction !== undefined
                ? { reconcileAction: value.reconcileAction }
                : {}),
            })
          }
          aria-label={t('designer.props.common.effectRecovery')}
        />
      </Form.Item>
      {recovery !== 'manual' && (
        <>
          <Form.Item label={t('designer.props.common.effectMaxAttempts')} required>
            <InputNumber
              min={recovery === 'retry' ? 2 : 1}
              max={100}
              precision={0}
              value={value.maxAttempts}
              onChange={(count) => update({ maxAttempts: count ?? undefined })}
              aria-label={t('designer.props.common.effectMaxAttempts')}
              style={{ width: '100%' }}
            />
          </Form.Item>
          <Form.Item label={t('designer.props.common.recoveryDelay')} required>
            <Input
              value={value.recoveryDelay ?? ''}
              placeholder="PT1S"
              onChange={(event) => update({ recoveryDelay: event.target.value || undefined })}
              aria-label={t('designer.props.common.recoveryDelay')}
            />
          </Form.Item>
          <Form.Item label={t('designer.props.common.maxRecoveryDuration')}>
            <Input
              value={value.maxRecoveryDuration ?? ''}
              placeholder="PT1H"
              onChange={(event) => update({ maxRecoveryDuration: event.target.value || undefined })}
              aria-label={t('designer.props.common.maxRecoveryDuration')}
            />
          </Form.Item>
        </>
      )}
      {recovery === 'reconcile' && (
        <>
          <Form.Item
            label={t('designer.props.common.maxReconcileAttempts')}
            help={t('designer.props.common.maxReconcileAttemptsHelp')}
            required
          >
            <InputNumber
              min={1}
              max={1000}
              precision={0}
              value={value.maxReconcileAttempts}
              onChange={(count) => update({ maxReconcileAttempts: count ?? undefined })}
              aria-label={t('designer.props.common.maxReconcileAttempts')}
              style={{ width: '100%' }}
            />
          </Form.Item>
          <ReconcileActionFields value={value} onChange={onChange} />
        </>
      )}
    </>
  )
}

function StaticPolicyConflict({
  value,
  onChange,
}: {
  value: EffectPolicy
  onChange: (value: EffectPolicy) => void
}) {
  const { t } = useTranslation()
  const recovery = value.recovery ?? 'manual'
  const incompatible =
    recovery === 'manual'
      ? (value.maxAttempts !== undefined && value.maxAttempts !== 1) ||
        value.maxReconcileAttempts !== undefined ||
        value.recoveryDelay !== undefined ||
        value.maxRecoveryDuration !== undefined ||
        value.reconcileAction !== undefined
      : recovery === 'retry' &&
        (value.maxReconcileAttempts !== undefined || value.reconcileAction !== undefined)
  if (!incompatible) return null
  return (
    <Form.Item validateStatus="error" help={t('designer.props.common.effectRecoveryConflict')}>
      <Button
        onClick={() =>
          onChange(
            recovery === 'manual'
              ? {
                  ...value,
                  maxAttempts: value.maxAttempts === 1 ? 1 : undefined,
                  maxReconcileAttempts: undefined,
                  recoveryDelay: undefined,
                  maxRecoveryDuration: undefined,
                  reconcileAction: undefined,
                }
              : { ...value, maxReconcileAttempts: undefined, reconcileAction: undefined }
          )
        }
      >
        {t('designer.props.common.removeIncompatibleRecoverySettings')}
      </Button>
    </Form.Item>
  )
}

function ReconcileActionFields({
  value,
  onChange,
  optional = false,
}: {
  value: EffectPolicy
  onChange: (value: EffectPolicy) => void
  optional?: boolean
}) {
  const { t } = useTranslation()
  const action = value.reconcileAction
  const invalidShape = action !== undefined && !isRenderableReconcileAction(action)
  return (
    <>
      {optional && (
        <Form.Item label={t('designer.props.common.reconcileActionEnabled')}>
          <Switch
            checked={action !== undefined}
            onChange={(enabled) =>
              onChange({
                ...value,
                reconcileAction: enabled ? defaultReconcileAction() : undefined,
              })
            }
            aria-label={t('designer.props.common.reconcileActionEnabled')}
          />
        </Form.Item>
      )}
      {(!optional || action !== undefined) && (
        <>
          <Divider style={{ margin: '16px 0' }}>
            {t('designer.props.section.reconcileActionTitle')}
          </Divider>
          {invalidShape ? (
            <Form.Item
              validateStatus="error"
              help={t('designer.props.common.reconcileActionInvalidShape')}
            >
              <Button onClick={() => onChange({ ...value, reconcileAction: undefined })}>
                {t('designer.props.common.removeInvalidReconcileAction')}
              </Button>
            </Form.Item>
          ) : (
            <ReconcileActionEditor
              value={action ?? defaultReconcileAction()}
              onChange={(reconcileAction) => onChange({ ...value, reconcileAction })}
            />
          )}
        </>
      )}
    </>
  )
}

function hasOptionalFieldTypes(
  value: unknown,
  fields: readonly string[],
  type: 'string' | 'number'
): boolean {
  if (!isPolicyObject(value)) return false
  const record = value as Record<string, unknown>
  return fields.every((field) => record[field] === undefined || typeof record[field] === type)
}

function isRenderableEffectPolicy(value: unknown): boolean {
  return (
    hasOptionalFieldTypes(value, ['recovery', 'recoveryDelay', 'maxRecoveryDuration'], 'string') &&
    hasOptionalFieldTypes(value, ['maxAttempts', 'maxReconcileAttempts'], 'number')
  )
}

function isRenderableReconcileAction(value: unknown): boolean {
  if (
    !hasOptionalFieldTypes(
      value,
      ['actionType', 'className', 'method', 'bean', 'language', 'source'],
      'string'
    )
  ) {
    return false
  }
  const inputs = (value as Record<string, unknown>).inputs
  return (
    inputs === undefined ||
    (Array.isArray(inputs) &&
      inputs.every((input: unknown) =>
        hasOptionalFieldTypes(input, ['source', 'target', 'dataType', 'metadata'], 'string')
      ))
  )
}

function defaultStaticPolicy(recovery: EffectRecovery): EffectPolicy {
  if (recovery === 'manual') return { recovery }
  if (recovery === 'retry') return { recovery, maxAttempts: 2, recoveryDelay: 'PT1S' }
  return {
    recovery,
    maxAttempts: 1,
    maxReconcileAttempts: 1,
    recoveryDelay: 'PT1S',
    reconcileAction: defaultReconcileAction(),
  }
}

function defaultReconcileAction(): ReconcileActionDefinition {
  return { actionType: 'bean' }
}
