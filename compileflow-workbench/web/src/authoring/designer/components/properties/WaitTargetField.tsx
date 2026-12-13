import { Form, Select } from 'antd'
import { useTranslation } from 'react-i18next'

import { useAppSelector } from '@/app/hooks'
import {
  validateOutcomeVariable,
  validateWaitResolvedAtVariable,
} from '@/shared/processes/types/waitTargets'

import { selectCurrentProcess } from '../../store/editorSlice'

import { PropertyValueGuard } from './PropertyValueGuard'

export function WaitTargetField({
  property = 'outcomeVariable',
  value,
  onChange,
}: {
  property?: 'outcomeVariable' | 'resolvedAtVariable'
  value: string | undefined
  onChange: (value: string | undefined) => void
}) {
  const { t } = useTranslation()
  const process = useAppSelector(selectCurrentProcess)
  const variables = new Map((process?.variables ?? []).map((variable) => [variable.name, variable]))
  const isValidTarget = (target: string) => {
    try {
      const validate =
        property === 'outcomeVariable' ? validateOutcomeVariable : validateWaitResolvedAtVariable
      validate(target, variables)
      return true
    } catch {
      return false
    }
  }
  const renderable = value === undefined || typeof value === 'string'
  const invalid = value !== undefined && (!renderable || !isValidTarget(value))
  const options = [...variables.keys()]
    .filter(isValidTarget)
    .map((name) => ({ value: name, label: name, disabled: false }))
  if (invalid && renderable) options.push({ value, label: value, disabled: true })

  return (
    <Form.Item
      label={t(`designer.props.wait.${property}`)}
      validateStatus={invalid ? 'error' : undefined}
      help={t(
        invalid ? `designer.props.wait.${property}Invalid` : `designer.props.wait.${property}Help`
      )}
    >
      <PropertyValueGuard value={value} kind="string" onClear={() => onChange(undefined)}>
        <Select
          value={value}
          onChange={onChange}
          options={options}
          allowClear
          showSearch
          optionFilterProp="label"
          aria-label={t(`designer.props.wait.${property}`)}
          placeholder={t('designer.props.common.optional')}
          notFoundContent={t(`designer.props.wait.${property}Empty`)}
        />
      </PropertyValueGuard>
    </Form.Item>
  )
}
