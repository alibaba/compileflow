import { Divider, Form, Input } from 'antd'
import { useTranslation } from 'react-i18next'

import { usePropertyLabels } from '../../hooks/usePropertyLabels'
import type { BpmnNodePropertyTabProps } from '../../types/propertyTabs'

import { VariableMappingsEditor } from './ActionEditor'
import { BpmnLoopCharacteristicsFields } from './BpmnLoopCharacteristicsFields'
import { ProcessCallTargetFields } from './ProcessCallTargetFields'
import { PropertyValueGuard } from './PropertyValueGuard'

export default function CallActivityPropertiesTab({ node, onUpdate }: BpmnNodePropertyTabProps) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()
  const properties = node.properties

  const update = (field: string, value: unknown) => {
    onUpdate(node.id, { ...properties, [field]: value })
  }

  return (
    <div style={{ padding: '16px 16px 24px' }}>
      <Form layout="vertical" size="small">
        <Divider style={{ fontSize: 12 }}>{t('designer.props.section.callConfig')}</Divider>
        <Form.Item
          label={t('designer.props.node.callActivity.calledElement')}
          required
          help={t('designer.props.node.callActivity.calledElementHelp')}
        >
          <PropertyValueGuard
            value={properties.calledElement}
            kind="string"
            onClear={() => update('calledElement', undefined)}
          >
            <Input
              value={(properties.calledElement as string) || ''}
              onChange={(event) => update('calledElement', event.target.value)}
              placeholder={labels.phCallActivity}
              aria-label={t('designer.props.node.callActivity.calledElement')}
            />
          </PropertyValueGuard>
        </Form.Item>
        <ProcessCallTargetFields
          value={properties}
          onChange={(target) => onUpdate(node.id, { ...properties, ...target })}
        />
        <VariableMappingsEditor
          value={properties.mappings || []}
          processCall
          onChange={(mappings) => update('mappings', mappings)}
        />
        <BpmnLoopCharacteristicsFields
          value={properties.loopCharacteristics}
          onChange={(loopCharacteristics) => update('loopCharacteristics', loopCharacteristics)}
        />
      </Form>
    </div>
  )
}
