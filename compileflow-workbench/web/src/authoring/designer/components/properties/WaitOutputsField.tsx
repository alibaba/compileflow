import { DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import { Alert, Button, Form, Input, Select, Space } from 'antd'
import { useTranslation } from 'react-i18next'

import { useAppSelector } from '@/app/hooks'

import { selectCurrentProcess } from '../../store/editorSlice'
import type { OutputMapping } from '../../types/action'
import type { ProcessNode } from '../../types/flowDefinition'
import { isPolicyObject } from '../../types/policyShape'
import { WAIT_DEADLINE_PROPERTIES } from '../../types/waitDeadline'

function hasRenderableOutputFields(value: unknown): boolean {
  if (!isPolicyObject(value)) return false
  const mapping = value as Record<string, unknown>
  return ['source', 'target'].every(
    (field) => mapping[field] === undefined || typeof mapping[field] === 'string'
  )
}

export function WaitOutputsField({
  properties,
  onChange,
}: {
  properties: ProcessNode['properties']
  onChange: (value: OutputMapping[]) => void
}) {
  const { t } = useTranslation()
  const process = useAppSelector(selectCurrentProcess)
  const variables = process?.variables ?? []
  const value = properties.waitOutputs === undefined ? [] : properties.waitOutputs
  if (!Array.isArray(value) || !value.every(hasRenderableOutputFields)) {
    return (
      <Form.Item
        label={t('designer.props.wait.outputs')}
        validateStatus="error"
        help={t('designer.props.common.actionMappingsInvalidShape')}
      >
        <Button
          onClick={() =>
            onChange(Array.isArray(value) ? value.filter(hasRenderableOutputFields) : [])
          }
        >
          {t('designer.props.common.removeInvalidActionMappings')}
        </Button>
      </Form.Item>
    )
  }
  const showTimeoutHint =
    value.length > 0 &&
    !properties.outcomeVariable &&
    WAIT_DEADLINE_PROPERTIES.some((key) => properties[key] !== undefined)
  const update = (index: number, patch: Partial<OutputMapping>) =>
    onChange(
      value.map((mapping, position) => (position === index ? { ...mapping, ...patch } : mapping))
    )
  return (
    <Form.Item label={t('designer.props.wait.outputs')} help={t('designer.props.wait.outputsHelp')}>
      <Space orientation="vertical" style={{ width: '100%' }}>
        {showTimeoutHint && (
          <Alert
            type="warning"
            role="note"
            showIcon
            title={t('designer.props.wait.timeoutOutputsHint')}
          />
        )}
        {value.map((mapping, index) => (
          <Space key={index} align="start" style={{ width: '100%' }}>
            <Input
              value={mapping.source ?? ''}
              aria-label={t('designer.props.wait.outputSource')}
              placeholder={t('designer.props.wait.outputSource')}
              onChange={(event) => update(index, { source: event.target.value })}
            />
            <Select
              value={mapping.target || undefined}
              showSearch
              style={{ minWidth: 130 }}
              aria-label={t('designer.props.wait.outputTarget')}
              placeholder={t('designer.props.wait.outputTarget')}
              options={variables.map((variable) => ({
                value: variable.name,
                label: variable.name,
              }))}
              onChange={(target: string) => update(index, { target })}
            />
            <Button
              icon={<DeleteOutlined />}
              aria-label={t('designer.props.wait.removeOutput')}
              onClick={() => onChange(value.filter((_, position) => position !== index))}
            />
          </Space>
        ))}
        <Button
          icon={<PlusOutlined />}
          onClick={() => onChange([...value, { direction: 'output', source: '', target: '' }])}
        >
          {t('designer.props.wait.addOutput')}
        </Button>
      </Space>
    </Form.Item>
  )
}
