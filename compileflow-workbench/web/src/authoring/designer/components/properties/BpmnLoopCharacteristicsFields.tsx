import { AutoComplete, Divider, Form, Input, InputNumber, Select, Switch } from 'antd'
import { useTranslation } from 'react-i18next'

import { useAppSelector } from '@/app/hooks'
import type {
  LoopCharacteristics,
  MultiInstanceLoopCharacteristics,
  StandardLoopCharacteristics,
} from '@/shared/processes/types/bpmnNodeTypes'
import { suggestCollectionItemType } from '@/shared/processes/types/collectionItemType'
import { MAX_LOOP_ITERATIONS } from '@/shared/processes/types/loopLimits'

import { selectCurrentProcess } from '../../store/editorSlice'

import { InvalidPropertyValue } from './InvalidPropertyValue'
import { OptionalConditionField } from './OptionalConditionField'
import { PropertyValueGuard } from './PropertyValueGuard'

interface BpmnLoopCharacteristicsFieldsProps {
  value?: LoopCharacteristics
  onChange: (value: LoopCharacteristics | undefined) => void
}

type LoopMode = 'none' | 'standard' | 'multiInstance'

export function BpmnLoopCharacteristicsFields({
  value,
  onChange,
}: BpmnLoopCharacteristicsFieldsProps) {
  const { t } = useTranslation()
  const clearInvalidMode = () => {
    if (typeof value !== 'object' || value === null || Array.isArray(value)) {
      onChange(undefined)
      return
    }
    const cleared = { ...value }
    Reflect.deleteProperty(cleared, 'type')
    onChange(cleared)
  }
  if (
    value !== undefined &&
    (typeof value !== 'object' ||
      value === null ||
      Array.isArray(value) ||
      (value.type !== undefined && typeof value.type !== 'string'))
  ) {
    return (
      <>
        <Divider style={{ fontSize: 12 }}>{t('designer.props.bpmnLoop.title')}</Divider>
        <Form.Item label={t('designer.props.bpmnLoop.mode')}>
          <InvalidPropertyValue onClear={clearInvalidMode} />
        </Form.Item>
      </>
    )
  }
  const mode: LoopMode = value?.type || 'none'

  const changeMode = (nextMode: LoopMode) => {
    if (nextMode === 'none') {
      onChange(undefined)
    } else if (nextMode === 'standard') {
      onChange({ type: 'standard', testBefore: true, loopMaximum: 1 })
    } else {
      onChange({
        type: 'multiInstance',
        isSequential: true,
        collection: '',
        item: 'item',
      })
    }
  }

  return (
    <>
      <Divider style={{ fontSize: 12 }}>{t('designer.props.bpmnLoop.title')}</Divider>
      <Form.Item label={t('designer.props.bpmnLoop.mode')}>
        <Select<LoopMode>
          value={mode}
          onChange={changeMode}
          aria-label={t('designer.props.bpmnLoop.mode')}
          options={[
            { value: 'none', label: t('designer.props.bpmnLoop.none') },
            { value: 'standard', label: t('designer.props.bpmnLoop.standard') },
            { value: 'multiInstance', label: t('designer.props.bpmnLoop.multiInstance') },
          ]}
        />
      </Form.Item>

      {value?.type === 'standard' && <StandardLoopFields value={value} onChange={onChange} />}
      {value?.type === 'multiInstance' && (
        <MultiInstanceLoopFields value={value} onChange={onChange} />
      )}
    </>
  )
}

function StandardLoopFields({
  value,
  onChange,
}: {
  value: StandardLoopCharacteristics
  onChange: (value: LoopCharacteristics) => void
}) {
  const { t } = useTranslation()
  const update = (updates: Partial<StandardLoopCharacteristics>) =>
    onChange({ ...value, ...updates })
  return (
    <>
      <Form.Item
        label={t('designer.props.bpmnLoop.testBefore')}
        help={t('designer.props.bpmnLoop.testBeforeHelp')}
      >
        <PropertyValueGuard
          value={value.testBefore}
          kind="boolean"
          onClear={() => update({ testBefore: undefined })}
        >
          <Switch
            checked={value.testBefore ?? false}
            onChange={(testBefore) => update({ testBefore })}
            aria-label={t('designer.props.bpmnLoop.testBefore')}
          />
        </PropertyValueGuard>
      </Form.Item>
      <Form.Item label={t('designer.props.node.loop.whileExpr')}>
        <PropertyValueGuard
          value={value.loopCondition}
          kind="string"
          onClear={() => update({ loopCondition: undefined })}
        >
          <OptionalConditionField
            value={value.loopCondition}
            onChange={(loopCondition) => update({ loopCondition })}
            label={t('designer.props.node.loop.whileExpr')}
          />
        </PropertyValueGuard>
      </Form.Item>
      <Form.Item label={t('designer.props.bpmnLoop.maximum')}>
        <PropertyValueGuard
          value={value.loopMaximum}
          kind="number"
          onClear={() => update({ loopMaximum: undefined })}
        >
          <InputNumber
            min={1}
            max={MAX_LOOP_ITERATIONS}
            precision={0}
            value={value.loopMaximum}
            onChange={(loopMaximum) =>
              update({ loopMaximum: loopMaximum === null ? undefined : loopMaximum })
            }
            aria-label={t('designer.props.bpmnLoop.maximum')}
            style={{ width: '100%' }}
          />
        </PropertyValueGuard>
      </Form.Item>
    </>
  )
}

function MultiInstanceLoopFields({
  value,
  onChange,
}: {
  value: MultiInstanceLoopCharacteristics
  onChange: (value: LoopCharacteristics) => void
}) {
  const { t } = useTranslation()
  const processVariables = useAppSelector(selectCurrentProcess)?.variables || []
  const suggestedType = suggestCollectionItemType(
    processVariables.find((variable) => variable.name === value.collection)?.type
  )
  const update = (updates: Partial<MultiInstanceLoopCharacteristics>) =>
    onChange({ ...value, ...updates })
  return (
    <>
      <Form.Item label={t('designer.props.node.loop.collection')} required>
        <PropertyValueGuard
          value={value.collection}
          kind="string"
          onClear={() => update({ collection: '' })}
        >
          <AutoComplete
            value={value.collection}
            onChange={(collection) => update({ collection })}
            options={processVariables.map((variable) => ({
              value: variable.name,
              label: `${variable.name} (${variable.type})`,
            }))}
            filterOption={(input, option) =>
              String(option?.label ?? option?.value ?? '')
                .toLowerCase()
                .includes(input.toLowerCase())
            }
            aria-label={t('designer.props.node.loop.collection')}
          />
        </PropertyValueGuard>
      </Form.Item>
      <Form.Item
        label={t('designer.props.node.loop.execution')}
        help={t('designer.props.node.loop.executionHelp')}
      >
        <PropertyValueGuard
          value={value.isSequential}
          kind="boolean"
          onClear={() => {
            const cleared = { ...value }
            Reflect.deleteProperty(cleared, 'isSequential')
            onChange(cleared)
          }}
        >
          <Select<'sequential' | 'parallel'>
            value={value.isSequential ? 'sequential' : 'parallel'}
            onChange={(execution) => update({ isSequential: execution === 'sequential' })}
            aria-label={t('designer.props.node.loop.execution')}
            options={[
              {
                value: 'sequential',
                label: t('designer.props.node.loop.sequentialExecution'),
              },
              {
                value: 'parallel',
                label: t('designer.props.node.loop.parallelExecution'),
              },
            ]}
          />
        </PropertyValueGuard>
      </Form.Item>
      <Form.Item label={t('designer.props.node.loop.item')} required>
        <PropertyValueGuard value={value.item} kind="string" onClear={() => update({ item: '' })}>
          <Input
            value={value.item}
            onChange={(event) => update({ item: event.target.value })}
            aria-label={t('designer.props.node.loop.item')}
          />
        </PropertyValueGuard>
      </Form.Item>
      <Form.Item label={t('designer.props.node.loop.itemType')} required>
        <PropertyValueGuard
          value={value.itemType}
          kind="string"
          onClear={() => update({ itemType: undefined })}
        >
          <AutoComplete
            value={value.itemType || ''}
            onChange={(itemType) => update({ itemType: itemType || undefined })}
            options={suggestedType ? [{ value: suggestedType }] : []}
            placeholder="java.lang.String"
            aria-label={t('designer.props.node.loop.itemType')}
          />
        </PropertyValueGuard>
      </Form.Item>
      <Form.Item label={t('designer.props.node.loop.index')}>
        <PropertyValueGuard
          value={value.index}
          kind="string"
          onClear={() => update({ index: undefined })}
        >
          <Input
            value={value.index || ''}
            onChange={(event) => update({ index: event.target.value || undefined })}
            placeholder="index"
            aria-label={t('designer.props.node.loop.index')}
          />
        </PropertyValueGuard>
      </Form.Item>
      <MultiInstanceOutputFields value={value} onChange={onChange} />
    </>
  )
}

function MultiInstanceOutputFields({
  value,
  onChange,
}: {
  value: MultiInstanceLoopCharacteristics
  onChange: (value: LoopCharacteristics) => void
}) {
  const { t } = useTranslation()
  const processVariables = useAppSelector(selectCurrentProcess)?.variables || []
  const update = (updates: Partial<MultiInstanceLoopCharacteristics>) =>
    onChange({ ...value, ...updates })
  return (
    <>
      <Form.Item
        label={t('designer.props.node.loop.outputTarget')}
        help={t('designer.props.node.loop.outputTargetHelp')}
      >
        <PropertyValueGuard
          value={value.target}
          kind="string"
          onClear={() => update({ target: undefined })}
        >
          <Select
            value={value.target}
            onChange={(target) => update({ target })}
            options={processVariables.map((variable) => ({
              value: variable.name,
              label: `${variable.name} (${variable.type})`,
            }))}
            allowClear
            showSearch
            optionFilterProp="label"
            aria-label={t('designer.props.node.loop.outputTarget')}
          />
        </PropertyValueGuard>
      </Form.Item>
      <Form.Item
        label={t('designer.props.node.loop.outputSource')}
        help={t('designer.props.node.loop.outputSourceHelp')}
      >
        <PropertyValueGuard
          value={value.source}
          kind="string"
          onClear={() => update({ source: undefined })}
        >
          <Select
            value={value.source}
            onChange={(source) => update({ source })}
            options={processVariables
              .filter((variable) => variable.inOutType === 'inner')
              .map((variable) => ({
                value: variable.name,
                label: `${variable.name} (${variable.type})`,
              }))}
            allowClear
            showSearch
            optionFilterProp="label"
            aria-label={t('designer.props.node.loop.outputSource')}
          />
        </PropertyValueGuard>
      </Form.Item>
    </>
  )
}
