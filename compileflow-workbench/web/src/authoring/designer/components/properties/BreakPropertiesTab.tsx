import { Form } from 'antd'
import { useTranslation } from 'react-i18next'

import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { usePropertyLabels } from '../../hooks/usePropertyLabels'

import { OptionalConditionField } from './OptionalConditionField'
import { PropertiesTabLayout } from './PropertiesTabLayout'
import { PropertyValueGuard } from './PropertyValueGuard'

interface BreakPropertiesTabProps {
  node: TbbpmNode
  onUpdate: (_nodeId: string, _updates: Partial<TbbpmNode['properties']>) => void
}

export function BreakPropertiesTab({ node, onUpdate }: BreakPropertiesTabProps) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()

  return (
    <PropertiesTabLayout
      title={t('designer.props.node.break.title')}
      description={t('designer.props.node.break.desc')}
    >
      <Form.Item
        label={t('designer.props.node.conditionOptional')}
        help={t('designer.props.node.conditionBreakHelp')}
      >
        <PropertyValueGuard
          value={node.properties.condition}
          kind="string"
          onClear={() => onUpdate(node.id, { condition: undefined })}
        >
          <OptionalConditionField
            value={node.properties.condition}
            onChange={(condition) => onUpdate(node.id, { condition })}
            placeholder={labels.phCondition}
            label={t('designer.props.node.conditionOptional')}
          />
        </PropertyValueGuard>
      </Form.Item>
    </PropertiesTabLayout>
  )
}
