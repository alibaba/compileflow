import { ArrowDownOutlined, ArrowUpOutlined, DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import { AutoComplete, Button, Form, Input, Select, Space } from 'antd'
import { type MouseEvent, useCallback, useLayoutEffect, useMemo, useRef } from 'react'
import { useTranslation } from 'react-i18next'

import { useAppSelector } from '@/app/hooks'
import { unsupportedMappingFields } from '@/shared/processes/serialization/actionXml'
import {
  type ActionDefinition,
  type ActionInvocationDefinition,
  type ReconcileActionDefinition,
  type ReconcileInputMapping,
  type ActionType,
  type VariableMapping,
  type VariableMappingUpdate,
  applyVariableMappingUpdate,
  mappingValueUpdate,
  mappingDirectionUpdate,
  mappingReferenceUpdate,
  EFFECT_ID_METADATA,
} from '@/shared/processes/types/action'

import { usePropertyLabels } from '../../hooks/usePropertyLabels'
import { selectCurrentProcess } from '../../store/editorSlice'

import { MappedVariableTargetEditor } from './MappedVariableTargetEditor'
import { ScriptSourceEditor } from './ScriptSourceEditor'
import { XmlValueTextArea } from './XmlValueTextArea'

import './ActionEditor.css'

type ActionUpdate = Partial<ActionDefinition>
type ActionInvocationUpdate = Partial<ActionInvocationDefinition>

const ACTION_STRING_FIELDS = [
  'actionType',
  'execution',
  'className',
  'method',
  'bean',
  'language',
  'source',
] as const

const MAPPING_STRING_FIELDS = [
  'direction',
  'target',
  'source',
  'dataType',
  'value',
  'metadata',
] as const

function isFieldRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function hasRenderableMappingFields(value: unknown): boolean {
  return (
    isFieldRecord(value) &&
    MAPPING_STRING_FIELDS.every(
      (field) => value[field] === undefined || typeof value[field] === 'string'
    )
  )
}

interface ActionEditorProps {
  value: ActionDefinition
  onChange: (value: ActionDefinition) => void
  allowedActionTypes?: readonly ActionType[]
}

export function createDefaultAction(): ActionDefinition {
  return { actionType: 'class' }
}

function mergeAction(current: ActionDefinition, updates: ActionUpdate): ActionDefinition {
  return { ...current, ...updates }
}

function buildActionTypeUpdate(
  actionType: ActionType,
  scriptLanguage?: string
): ActionInvocationUpdate {
  switch (actionType) {
    case 'class':
      return {
        actionType,
        bean: undefined,
        language: undefined,
        source: undefined,
      }
    case 'bean':
      return {
        actionType,
        language: undefined,
        source: undefined,
      }
    case 'script':
      return {
        actionType,
        bean: undefined,
        className: undefined,
        method: undefined,
        language: scriptLanguage,
        source: undefined,
      }
    default:
      return { actionType }
  }
}

function ActionTypeSelect({
  actionType,
  onChange,
  allowedActionTypes,
}: {
  actionType: ActionType
  onChange: (actionType: ActionType) => void
  allowedActionTypes?: readonly ActionType[]
}) {
  const labels = usePropertyLabels()
  const allOptions: Array<{ value: ActionType; label: string }> = [
    { value: 'class', label: labels.actionTypeClass },
    { value: 'bean', label: labels.actionTypeBean },
    { value: 'script', label: labels.actionTypeScript },
  ]
  const builtInOptions = allOptions.filter(
    (option) => !allowedActionTypes || allowedActionTypes.includes(option.value)
  )
  const currentIsListed = builtInOptions.some((option) => option.value === actionType)

  return (
    <Form.Item label={labels.actionType} required>
      <Select<ActionType> value={actionType} onChange={onChange} aria-label={labels.actionType}>
        {!currentIsListed && <Select.Option value={actionType}>{actionType}</Select.Option>}
        {builtInOptions.map((option) => (
          <Select.Option key={option.value} value={option.value}>
            {option.label}
          </Select.Option>
        ))}
      </Select>
    </Form.Item>
  )
}

function ClassMethodFields({
  value,
  onUpdate,
}: {
  value: ActionInvocationDefinition
  onUpdate: (updates: ActionInvocationUpdate) => void
}) {
  const labels = usePropertyLabels()

  return (
    <>
      <Form.Item label={labels.className} required help={labels.classNameHelp}>
        <Input
          value={value.className || ''}
          onChange={(event) => onUpdate({ className: event.target.value })}
          placeholder={labels.phJavaClass}
          aria-label={labels.className}
        />
      </Form.Item>
      <Form.Item label={labels.methodNameOptional} help={labels.methodNameOptionalHelp}>
        <Input
          value={value.method ?? 'execute'}
          onChange={(event) => onUpdate({ method: event.target.value })}
          placeholder={labels.phMethodExecute}
          aria-label={labels.methodNameOptional}
        />
      </Form.Item>
    </>
  )
}

function BeanActionFields({
  value,
  onUpdate,
}: {
  value: ActionInvocationDefinition
  onUpdate: (updates: ActionInvocationUpdate) => void
}) {
  const labels = usePropertyLabels()

  return (
    <>
      <Form.Item label={labels.beanName} required help={labels.beanNameHelp}>
        <Input
          value={value.bean || ''}
          onChange={(event) => onUpdate({ bean: event.target.value })}
          placeholder={labels.phBeanName}
          aria-label={labels.beanName}
        />
      </Form.Item>
      <ClassMethodFields value={value} onUpdate={onUpdate} />
    </>
  )
}

function ScriptActionFields({
  value,
  onUpdate,
}: {
  value: ActionInvocationDefinition
  onUpdate: (updates: ActionInvocationUpdate) => void
}) {
  const labels = usePropertyLabels()

  return (
    <>
      <Form.Item label={labels.scriptLanguage} required>
        <AutoComplete
          value={value.language || ''}
          options={[
            { value: 'java', label: 'Java 17' },
            { value: 'qlexpress', label: 'QLExpress' },
            { value: 'mvel', label: 'MVEL' },
          ]}
          onChange={(language) => onUpdate({ language })}
          placeholder={labels.phScriptLanguage}
          aria-label={labels.scriptLanguage}
        />
      </Form.Item>
      <Form.Item label={labels.scriptSource} required>
        <ScriptSourceEditor
          language={value.language || ''}
          value={value.source || ''}
          onChange={(source) => onUpdate({ source })}
          ariaLabel={labels.scriptSource}
        />
      </Form.Item>
    </>
  )
}

function ActionImplementationFields({
  value,
  onUpdate,
}: {
  value: ActionInvocationDefinition
  onUpdate: (updates: ActionInvocationUpdate) => void
}) {
  switch (value.actionType) {
    case 'class':
      return <ClassMethodFields value={value} onUpdate={onUpdate} />
    case 'bean':
      return <BeanActionFields value={value} onUpdate={onUpdate} />
    case 'script':
      return <ScriptActionFields value={value} onUpdate={onUpdate} />
    default:
      return null
  }
}

function createDefaultVariableMapping(processCall: boolean): VariableMapping {
  return processCall
    ? { target: '', direction: 'input' }
    : { target: '', dataType: 'java.lang.String', direction: 'input' }
}

function MappingCard({
  variable,
  index,
  processVariableNames,
  processCall,
  allowEffectMetadata,
  onUpdate,
  onDirectionChange,
  methodInput,
  onMoveUp,
  onMoveDown,
  onDelete,
}: {
  variable: VariableMapping
  index: number
  processVariableNames: string[]
  processCall: boolean
  allowEffectMetadata: boolean
  onUpdate: (updates: VariableMappingUpdate) => void
  onDirectionChange: (direction: VariableMapping['direction']) => void
  methodInput: boolean
  onMoveUp?: (event: MouseEvent<HTMLElement>) => void
  onMoveDown?: (event: MouseEvent<HTMLElement>) => void
  onDelete: () => void
}) {
  const labels = usePropertyLabels()
  const { t } = useTranslation()
  const groupLabel =
    methodInput && variable.target
      ? `${labels.methodParameter} · ${variable.target}`
      : `${labels.varParams} ${index + 1}`

  const unsupported = unsupportedMappingFields(variable, processCall)
  if (unsupported.length) {
    // Rebuilding a mapping while editing another field would silently drop invalid data.
    const loneSource = unsupported.length === 1 && unsupported[0] === 'source'
    return (
      <div className="action-mapping-card" role="group" aria-label={groupLabel}>
        <Form.Item
          label={groupLabel}
          validateStatus="error"
          help={
            loneSource ? (
              <code>{variable.source}</code>
            ) : (
              t('designer.validation.property.mapping.unsupportedFields', {
                fields: unsupported.join(', '),
              })
            )
          }
        >
          <Button
            danger
            size="small"
            onClick={() => onUpdate(Object.fromEntries(unsupported.map((key) => [key, undefined])))}
          >
            {loneSource
              ? labels.removeActionOutputSource
              : t('designer.props.common.removeUnsupportedMappingFields')}
          </Button>
        </Form.Item>
      </div>
    )
  }

  return (
    <div className="action-mapping-card" role="group" aria-label={groupLabel}>
      <div className="action-mapping-card-header">
        <span>{groupLabel}</span>
        <Space size={0}>
          {methodInput && (
            <>
              <Button
                type="text"
                size="small"
                icon={<ArrowUpOutlined />}
                disabled={!onMoveUp}
                data-mapping-move="up"
                aria-label={labels.moveInputUp}
                title={labels.moveInputUp}
                onClick={onMoveUp}
              />
              <Button
                type="text"
                size="small"
                icon={<ArrowDownOutlined />}
                disabled={!onMoveDown}
                data-mapping-move="down"
                aria-label={labels.moveInputDown}
                title={labels.moveInputDown}
                onClick={onMoveDown}
              />
            </>
          )}
          <Button
            type="text"
            danger
            size="small"
            icon={<DeleteOutlined />}
            aria-label={`${labels.delete} ${index + 1}`}
            onClick={onDelete}
          />
        </Space>
      </div>
      <Form.Item label={labels.colDirection}>
        <Select
          size="small"
          value={variable.direction}
          onChange={onDirectionChange}
          aria-label={labels.colDirection}
          options={[
            { value: 'input', label: labels.mappingInput },
            { value: 'output', label: labels.mappingOutput },
          ]}
        />
      </Form.Item>
      <MappingBindingName
        variable={variable}
        methodInput={methodInput}
        processCall={processCall}
        onUpdate={onUpdate}
      />
      {!processCall && (
        <Form.Item
          label={labels.colJavaType}
          help={variable.direction === 'output' ? labels.actionOutputHelp : undefined}
        >
          <Input
            size="small"
            value={variable.dataType || ''}
            onChange={(event) => onUpdate({ dataType: event.target.value })}
            placeholder={labels.phJavaType}
            aria-label={labels.colJavaType}
          />
        </Form.Item>
      )}
      <MappingReferenceFields
        variable={variable}
        processVariableNames={processVariableNames}
        processCall={processCall}
        allowEffectMetadata={allowEffectMetadata}
        onUpdate={onUpdate}
      />
    </div>
  )
}

function MappingBindingName({
  variable,
  methodInput,
  processCall,
  onUpdate,
}: {
  variable: VariableMapping
  methodInput: boolean
  processCall: boolean
  onUpdate: (updates: VariableMappingUpdate) => void
}) {
  const labels = usePropertyLabels()
  const input = variable.direction === 'input'
  if (!processCall && variable.direction === 'output') return null
  const label = processCall
    ? input
      ? labels.colCallInputTarget
      : labels.colCallOutputSource
    : methodInput
      ? labels.methodParameter
      : labels.colLocalVarName
  return (
    <Form.Item label={label}>
      <Input
        size="small"
        value={input ? variable.target : variable.source || ''}
        onChange={(event) =>
          onUpdate(input ? { target: event.target.value } : { source: event.target.value })
        }
        placeholder={labels.phVarName}
        aria-label={label}
      />
    </Form.Item>
  )
}

type InputValueSource = 'source' | 'value' | 'generated'

type InputValueBinding = { source?: string; value?: string; metadata?: string }

function selectedInputValueSource(
  input: InputValueBinding,
  allowLiteral: boolean,
  allowGenerated: boolean
): InputValueSource | null {
  const sourceCount = [input.source, input.value, input.metadata].filter(
    (value) => value !== undefined
  ).length
  if (sourceCount > 1) return null
  if (input.metadata !== undefined) {
    return allowGenerated && input.metadata === EFFECT_ID_METADATA ? 'generated' : null
  }
  if (input.value !== undefined) return allowLiteral ? 'value' : null
  return 'source'
}

/**
 * This is an authoring choice, not a new protocol field. Keep imported conflicts
 * visible until the author explicitly chooses a valid source.
 */
function InputValueSourceField({
  input,
  allowLiteral,
  allowGenerated,
  onChange,
}: {
  input: InputValueBinding
  allowLiteral: boolean
  allowGenerated: boolean
  onChange: (choice: InputValueSource) => void
}) {
  const labels = usePropertyLabels()
  const selected = selectedInputValueSource(input, allowLiteral, allowGenerated)
  const invalid = selected === null
  const options: { value: InputValueSource; label: string }[] = [
    { value: 'source', label: allowLiteral ? labels.inputFromProcess : labels.inputFromRequest },
  ]
  if (allowLiteral) options.push({ value: 'value', label: labels.inputFromLiteral })
  if (allowGenerated) options.push({ value: 'generated', label: labels.inputFromGeneratedRequest })

  return (
    <Form.Item
      label={labels.inputValueSource}
      validateStatus={invalid ? 'error' : undefined}
      help={
        invalid
          ? labels.invalidInputSource
          : selected === 'generated'
            ? labels.generatedRequestHelp
            : undefined
      }
    >
      <Select<InputValueSource>
        key={allowGenerated ? 'effect' : 'ordinary'}
        size="small"
        value={selected}
        placeholder={labels.inputValueSource}
        options={options}
        aria-label={labels.inputValueSource}
        onChange={onChange}
      />
    </Form.Item>
  )
}

function MappingReferenceFields({
  variable,
  processVariableNames,
  processCall,
  allowEffectMetadata,
  onUpdate,
}: {
  variable: VariableMapping
  processVariableNames: string[]
  processCall: boolean
  allowEffectMetadata: boolean
  onUpdate: (updates: VariableMappingUpdate) => void
}) {
  const labels = usePropertyLabels()
  if (variable.direction === 'input') {
    return (
      <>
        <InputValueSourceField
          input={variable}
          allowLiteral
          allowGenerated={!processCall && allowEffectMetadata}
          onChange={(choice) =>
            onUpdate({
              source: choice === 'source' ? variable.source : undefined,
              value: choice === 'value' ? (variable.value ?? '') : undefined,
              metadata: choice === 'generated' ? EFFECT_ID_METADATA : undefined,
            })
          }
        />
        {variable.metadata === undefined && variable.value === undefined && (
          <Form.Item label={labels.colMappingReference}>
            <MappedVariableTargetEditor
              variable={variable}
              processVariableNames={processVariableNames}
              onChange={(reference) => onUpdate(mappingReferenceUpdate(variable, reference))}
            />
          </Form.Item>
        )}
        {variable.metadata === undefined &&
          variable.source === undefined &&
          variable.value !== undefined && (
            <Form.Item label={labels.colValue} className="action-mapping-card-last-field">
              <XmlValueTextArea
                size="small"
                value={variable.value}
                placeholder={labels.phValue}
                aria-label={labels.colValue}
                onChange={(value) => onUpdate(mappingValueUpdate(variable, value))}
              />
            </Form.Item>
          )}
      </>
    )
  }

  return (
    <Form.Item label={labels.colMappingTarget} className="action-mapping-card-last-field">
      <MappedVariableTargetEditor
        variable={variable}
        processVariableNames={processVariableNames}
        onChange={(reference) => onUpdate(mappingReferenceUpdate(variable, reference))}
      />
    </Form.Item>
  )
}

type MappingMoveDirection = 'up' | 'down'

function useMappingMoveFocus(mappings: VariableMapping[]) {
  const listRef = useRef<HTMLDivElement>(null)
  const pendingFocus = useRef<{
    index: number
    direction: MappingMoveDirection
    trigger: HTMLElement
  } | null>(null)

  useLayoutEffect(() => {
    const request = pendingFocus.current
    pendingFocus.current = null
    if (!request || document.activeElement !== request.trigger) return

    const card = listRef.current?.children.item(request.index)
    const preferred = card?.querySelector<HTMLButtonElement>(
      `[data-mapping-move="${request.direction}"]:not(:disabled)`
    )
    const target =
      preferred ?? card?.querySelector<HTMLButtonElement>('[data-mapping-move]:not(:disabled)')
    target?.focus()
  }, [mappings])

  function prepareFocus(
    event: MouseEvent<HTMLElement>,
    index: number,
    direction: MappingMoveDirection
  ) {
    pendingFocus.current =
      event.detail === 0 ? { index, direction, trigger: event.currentTarget } : null
  }

  return { listRef, prepareFocus }
}

function MappingTable({
  mappings,
  processVariableNames,
  onChange,
  processCall = false,
  methodInputs = false,
  allowEffectMetadata = false,
}: {
  mappings: VariableMapping[]
  processVariableNames: string[]
  onChange: (mappings: VariableMapping[]) => void
  processCall?: boolean
  methodInputs?: boolean
  allowEffectMetadata?: boolean
}) {
  const { listRef, prepareFocus } = useMappingMoveFocus(mappings)
  const updateVar = useCallback(
    (index: number, updates: VariableMappingUpdate) => {
      onChange(
        mappings.map((variable, currentIndex) =>
          currentIndex === index ? applyVariableMappingUpdate(variable, updates) : variable
        )
      )
    },
    [mappings, onChange]
  )

  const handleDirectionChange = useCallback(
    (index: number, direction: VariableMapping['direction']) => {
      const variable = mappings[index]
      if (!variable) return
      updateVar(
        index,
        mappingDirectionUpdate(variable, direction, processVariableNames, processCall)
      )
    },
    [mappings, processCall, processVariableNames, updateVar]
  )

  const labels = usePropertyLabels()
  const { t } = useTranslation()
  if (!Array.isArray(mappings) || !mappings.every(hasRenderableMappingFields)) {
    return (
      <Form.Item
        validateStatus="error"
        help={t('designer.props.common.actionMappingsInvalidShape')}
      >
        <Button
          onClick={() =>
            onChange(Array.isArray(mappings) ? mappings.filter(hasRenderableMappingFields) : [])
          }
        >
          {t('designer.props.common.removeInvalidActionMappings')}
        </Button>
      </Form.Item>
    )
  }
  const inputIndices = methodInputs
    ? mappings.flatMap((m, i) => (m.direction === 'input' ? [i] : []))
    : []

  function moveInput(
    from: number,
    to: number,
    direction: MappingMoveDirection,
    event: MouseEvent<HTMLElement>
  ) {
    prepareFocus(event, to, direction)
    const next = mappings.slice()
    next[from] = mappings[to]
    next[to] = mappings[from]
    onChange(next)
  }

  return (
    <>
      <Space style={{ marginBottom: 8 }}>
        {processCall ? labels.varTransfer : labels.varParams}
        <Button
          type="link"
          size="small"
          icon={<PlusOutlined />}
          onClick={() => onChange([...mappings, createDefaultVariableMapping(processCall)])}
        >
          {labels.add}
        </Button>
      </Space>
      {mappings.length === 0 ? (
        <div className="action-mapping-empty" role="status">
          {processCall ? labels.tableEmptySubVars : labels.tableEmptyParams}
        </div>
      ) : (
        <div ref={listRef} className="action-mapping-list">
          {mappings.map((variable, index) => {
            const position = inputIndices.indexOf(index)
            const previous = inputIndices[position - 1]
            const next = position < 0 ? undefined : inputIndices[position + 1]
            return (
              <MappingCard
                key={index}
                variable={variable}
                index={index}
                methodInput={methodInputs && variable.direction === 'input'}
                onMoveUp={
                  previous === undefined
                    ? undefined
                    : (event) => moveInput(index, previous, 'up', event)
                }
                onMoveDown={
                  next === undefined ? undefined : (event) => moveInput(index, next, 'down', event)
                }
                processVariableNames={processVariableNames}
                processCall={processCall}
                allowEffectMetadata={allowEffectMetadata}
                onUpdate={(updates) => updateVar(index, updates)}
                onDirectionChange={(direction) => handleDirectionChange(index, direction)}
                onDelete={() =>
                  onChange(mappings.filter((_, currentIndex) => currentIndex !== index))
                }
              />
            )
          })}
        </div>
      )}
    </>
  )
}

export function VariableMappingsEditor({
  value,
  onChange,
  processCall = false,
}: {
  value: VariableMapping[]
  onChange: (value: VariableMapping[]) => void
  processCall?: boolean
}) {
  const processVariables = useAppSelector(selectCurrentProcess)?.variables
  const processVariableNames = useMemo(
    () => processVariables?.map((variable) => variable.name).filter(Boolean) || [],
    [processVariables]
  )
  return (
    <MappingTable
      mappings={value}
      processVariableNames={processVariableNames}
      processCall={processCall}
      onChange={onChange}
    />
  )
}

export function ActionEditor({ value, onChange, allowedActionTypes }: ActionEditorProps) {
  const labels = usePropertyLabels()
  const { t } = useTranslation()
  const processVariables = useAppSelector(selectCurrentProcess)?.variables
  const processVariableNames = useMemo(
    () => processVariables?.map((variable) => variable.name).filter(Boolean) || [],
    [processVariables]
  )

  const updateAction = useCallback(
    (updates: ActionUpdate) => {
      onChange(mergeAction(value, updates))
    },
    [onChange, value]
  )

  const handleActionTypeChange = useCallback(
    (actionType: ActionType) => {
      updateAction(buildActionTypeUpdate(actionType, 'java'))
    },
    [updateAction]
  )
  if (!isFieldRecord(value)) {
    return (
      <Form.Item validateStatus="error" help={t('designer.props.common.actionInvalidShape')}>
        <Button onClick={() => onChange({ actionType: allowedActionTypes?.[0] ?? 'class' })}>
          {t('designer.props.common.replaceInvalidAction')}
        </Button>
      </Form.Item>
    )
  }
  const invalidFields = ACTION_STRING_FIELDS.filter(
    (field) => value[field] !== undefined && typeof value[field] !== 'string'
  )
  if (invalidFields.length > 0) {
    return (
      <Form.Item validateStatus="error" help={t('designer.props.common.actionFieldsInvalidShape')}>
        <Button
          onClick={() => {
            const repaired = { ...value }
            invalidFields.forEach((field) => Reflect.deleteProperty(repaired, field))
            onChange(repaired)
          }}
        >
          {t('designer.props.common.removeInvalidActionFields')}
        </Button>
      </Form.Item>
    )
  }

  const actionTypeIsFixed =
    allowedActionTypes?.length === 1 && allowedActionTypes[0] === value.actionType

  return (
    <>
      {!actionTypeIsFixed && (
        <ActionTypeSelect
          actionType={value.actionType}
          onChange={handleActionTypeChange}
          allowedActionTypes={allowedActionTypes}
        />
      )}
      <ActionImplementationFields value={value} onUpdate={updateAction} />
      <Form.Item label={labels.execution} help={labels.executionHelp}>
        <Select
          value={value.execution}
          allowClear
          placeholder={labels.executionUnspecified}
          onChange={(execution) => updateAction({ execution })}
          aria-label={labels.execution}
          options={[
            { value: 'replayable', label: labels.executionReplayable },
            { value: 'effect', label: labels.executionEffect },
          ]}
        />
      </Form.Item>
      <MappingTable
        methodInputs={value.actionType === 'class' || value.actionType === 'bean'}
        allowEffectMetadata={value.execution === 'effect'}
        mappings={value.mappings === undefined ? [] : value.mappings}
        processVariableNames={processVariableNames}
        onChange={(mappings) => updateAction({ mappings })}
      />
    </>
  )
}

export function ReconcileActionEditor({
  value,
  onChange,
}: {
  value: ReconcileActionDefinition
  onChange: (value: ReconcileActionDefinition) => void
}) {
  const labels = usePropertyLabels()
  const update = useCallback(
    (changes: Partial<ReconcileActionDefinition>) => onChange({ ...value, ...changes }),
    [onChange, value]
  )
  const targetLabel =
    value.actionType === 'script' ? labels.colLocalVarName : labels.methodParameter
  const updateInput = (index: number, changes: Partial<ReconcileInputMapping>) =>
    update({
      inputs: (value.inputs ?? []).map((input, current) =>
        current === index ? { ...input, ...changes } : input
      ),
    })
  return (
    <>
      <ActionTypeSelect
        actionType={value.actionType}
        onChange={(actionType) => update(buildActionTypeUpdate(actionType))}
      />
      <ActionImplementationFields value={value} onUpdate={update} />
      {value.actionType === 'script' && (!value.language || value.language === 'java') && (
        <p role="note">{labels.reconcileJavaScriptHelp}</p>
      )}
      <Space style={{ marginBottom: 8 }}>
        {labels.varParams}
        <Button
          type="link"
          size="small"
          icon={<PlusOutlined />}
          onClick={() =>
            update({
              inputs: [
                ...(value.inputs ?? []),
                { source: '', target: '', dataType: 'java.lang.String' },
              ],
            })
          }
        >
          {labels.add}
        </Button>
      </Space>
      {(value.inputs ?? []).length === 0 ? (
        <div className="action-mapping-empty" role="status">
          {labels.tableEmptyParams}
        </div>
      ) : (
        <div className="action-mapping-list">
          {(value.inputs ?? []).map((input, index) => (
            <div
              className="action-mapping-card"
              role="group"
              aria-label={`${labels.varParams} ${index + 1}`}
              key={index}
            >
              <div className="action-mapping-card-header">
                <span>{`${labels.varParams} ${index + 1}`}</span>
                <Button
                  type="text"
                  danger
                  size="small"
                  icon={<DeleteOutlined />}
                  aria-label={`${labels.delete} ${index + 1}`}
                  onClick={() =>
                    update({
                      inputs: (value.inputs ?? []).filter(
                        (_, currentIndex) => currentIndex !== index
                      ),
                    })
                  }
                />
              </div>
              <InputValueSourceField
                input={input}
                allowLiteral={false}
                allowGenerated
                onChange={(choice) => {
                  const updatedInput = {
                    ...input,
                    source: choice === 'source' ? (input.source ?? '') : undefined,
                    metadata: choice === 'generated' ? EFFECT_ID_METADATA : undefined,
                  }
                  Reflect.deleteProperty(updatedInput, 'value')
                  update({
                    inputs: (value.inputs ?? []).map((existing, current) =>
                      current === index ? updatedInput : existing
                    ),
                  })
                }}
              />
              {input.metadata === undefined && (
                <Form.Item label={labels.inputFromRequest} help={labels.savedRequestFieldHelp}>
                  <Input
                    size="small"
                    value={input.source ?? ''}
                    onChange={(event) => updateInput(index, { source: event.target.value })}
                    aria-label={labels.inputFromRequest}
                  />
                </Form.Item>
              )}
              <Form.Item label={targetLabel}>
                <Input
                  size="small"
                  value={input.target}
                  onChange={(event) => updateInput(index, { target: event.target.value })}
                  aria-label={targetLabel}
                />
              </Form.Item>
              <Form.Item label={labels.colJavaType} className="action-mapping-card-last-field">
                <Input
                  size="small"
                  value={input.dataType}
                  onChange={(event) => updateInput(index, { dataType: event.target.value })}
                  aria-label={labels.colJavaType}
                />
              </Form.Item>
            </div>
          ))}
        </div>
      )}
    </>
  )
}
