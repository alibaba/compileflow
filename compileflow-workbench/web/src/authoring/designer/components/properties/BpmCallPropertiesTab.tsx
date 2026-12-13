import { Divider, Form, Input } from 'antd'
import { useTranslation } from 'react-i18next'

import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { usePropertyChange } from '../../hooks/usePropertyChange'
import { usePropertyLabels } from '../../hooks/usePropertyLabels'

import { VariableMappingsEditor } from './ActionEditor'
import { ProcessCallTargetFields } from './ProcessCallTargetFields'
import { PropertiesTabLayout } from './PropertiesTabLayout'
import { PropertyValueGuard } from './PropertyValueGuard'

interface BpmCallPropertiesTabProps {
  node: TbbpmNode
  onUpdate: (_nodeId: string, _updates: Partial<TbbpmNode['properties']>) => void
}

export function BpmCallPropertiesTab({ node, onUpdate }: BpmCallPropertiesTabProps) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()
  const { handleInputChange } = usePropertyChange(node.id, onUpdate)

  return (
    <PropertiesTabLayout
      title={t('designer.props.node.bpmCall.title')}
      description={t('designer.props.node.bpmCall.desc')}
    >
      <Divider style={{ margin: '0 0 16px 0' }}>{labels.sectionBasic}</Divider>

      <Form.Item
        label={t('designer.props.node.bpmCall.code')}
        required
        help={t('designer.props.node.bpmCall.codeHelp')}
      >
        <PropertyValueGuard
          value={node.properties.code}
          kind="string"
          onClear={() => onUpdate(node.id, { code: undefined })}
        >
          <Input
            value={node.properties.code || ''}
            onChange={handleInputChange('code')}
            placeholder={labels.phProcessCode}
            aria-label={t('designer.props.node.bpmCall.code')}
          />
        </PropertyValueGuard>
      </Form.Item>

      <ProcessCallTargetFields
        value={node.properties}
        onChange={(target) => onUpdate(node.id, target)}
      />

      <VariableMappingsEditor
        value={node.properties.callMappings || []}
        processCall
        onChange={(callMappings) => onUpdate(node.id, { callMappings })}
      />
    </PropertiesTabLayout>
  )
}
