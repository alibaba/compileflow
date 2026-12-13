import { Form, Select } from 'antd'
import { useTranslation } from 'react-i18next'

import type { BpmnNode } from '@/shared/processes/types/flowDefinition'

import { PropertyValueGuard } from './PropertyValueGuard'

type GatewayDirection = NonNullable<BpmnNode['properties']['gatewayDirection']>

export function BpmnGatewayDirectionField({
  value,
  allowMixed,
  onChange,
}: {
  value: BpmnNode['properties']['gatewayDirection']
  allowMixed: boolean
  onChange: (value: GatewayDirection | undefined) => void
}) {
  const { t } = useTranslation()
  const directions = ['Unspecified', 'Converging', 'Diverging', 'Mixed'] as const

  return (
    <Form.Item
      label={t('designer.props.gateway.direction')}
      help={t('designer.props.gateway.directionHelp')}
    >
      <PropertyValueGuard value={value} kind="string" onClear={() => onChange(undefined)}>
        <Select<GatewayDirection>
          allowClear
          value={value}
          placeholder={t('designer.props.gateway.directionAbsent')}
          aria-label={t('designer.props.gateway.direction')}
          onChange={onChange}
          options={directions.map((direction) => ({
            value: direction,
            label: t(`designer.props.gateway.direction.${direction}`),
            disabled: direction === 'Mixed' && !allowMixed,
          }))}
        />
      </PropertyValueGuard>
    </Form.Item>
  )
}
