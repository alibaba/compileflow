import { useTranslation } from 'react-i18next'

import type { BpmnNodePropertyTabProps } from '../../types/propertyTabs'

import { BpmnGatewayDirectionField } from './BpmnGatewayDirectionField'
import { PropertiesTabLayout } from './PropertiesTabLayout'

export default function ParallelGatewayPropertiesTab({ node, onUpdate }: BpmnNodePropertyTabProps) {
  const { t } = useTranslation()

  return (
    <PropertiesTabLayout
      title={t('designer.props.node.parallelGateway.title')}
      description={t('designer.props.node.parallelGateway.desc')}
    >
      <BpmnGatewayDirectionField
        value={node.properties.gatewayDirection}
        allowMixed={false}
        onChange={(gatewayDirection) => onUpdate(node.id, { gatewayDirection })}
      />
    </PropertiesTabLayout>
  )
}
