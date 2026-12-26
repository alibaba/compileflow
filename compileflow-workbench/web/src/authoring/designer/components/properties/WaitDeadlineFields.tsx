import { Form, Select } from 'antd'
import { useTranslation } from 'react-i18next'

import {
  WAIT_DEADLINE_PROPERTIES,
  type WaitDeadline,
  type WaitDeadlineProperty,
} from '@/shared/processes/types/waitDeadline'

import { ConflictingScheduleValues } from './ConflictingScheduleValues'
import { PropertyValueGuard } from './PropertyValueGuard'
import { XmlValueTextArea } from './XmlValueTextArea'

export function WaitDeadlineFields({
  value,
  onChange,
}: {
  value: WaitDeadline
  onChange: (value: WaitDeadline) => void
}) {
  const { t } = useTranslation()
  const declared = WAIT_DEADLINE_PROPERTIES.filter((key) => value[key] !== undefined)
  const conflict = declared.length > 1
  const selected: WaitDeadlineProperty | 'none' | null = conflict
    ? null
    : declared.length === 0
      ? 'none'
      : declared[0]
  const select = (key: WaitDeadlineProperty | 'none') =>
    onChange({
      timeout: key === 'timeout' ? (value.timeout ?? '') : undefined,
      timeoutExpression: key === 'timeoutExpression' ? (value.timeoutExpression ?? '') : undefined,
      deadlineAt: key === 'deadlineAt' ? (value.deadlineAt ?? '') : undefined,
      deadlineAtExpression:
        key === 'deadlineAtExpression' ? (value.deadlineAtExpression ?? '') : undefined,
    })
  return (
    <>
      <Form.Item
        label={t('designer.props.wait.deadline')}
        validateStatus={conflict ? 'error' : undefined}
        help={conflict ? t('designer.props.common.chooseOneSource') : undefined}
      >
        <Select
          value={selected}
          placeholder={t('designer.props.common.chooseOneSource')}
          onChange={select}
          aria-label={t('designer.props.wait.deadline')}
          options={['none', ...WAIT_DEADLINE_PROPERTIES].map((key) => ({
            value: key,
            label: t(`designer.props.wait.${key}`),
          }))}
        />
      </Form.Item>
      {conflict && (
        <ConflictingScheduleValues
          entries={declared.map((key) => ({
            label: t(`designer.props.wait.${key}`),
            value: value[key],
          }))}
        />
      )}
      {selected !== null && selected !== 'none' && (
        <Form.Item
          label={t(`designer.props.wait.${selected}`)}
          required
          help={t('designer.props.wait.deadlineHelp')}
        >
          <PropertyValueGuard
            value={value[selected]}
            kind="string"
            onClear={() => onChange({ [selected]: undefined })}
          >
            <XmlValueTextArea
              value={value[selected] || ''}
              onChange={(text) => onChange({ [selected]: text })}
              aria-label={t(`designer.props.wait.${selected}`)}
            />
          </PropertyValueGuard>
        </Form.Item>
      )}
    </>
  )
}
