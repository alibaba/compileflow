import { useTranslation } from 'react-i18next'

import { useAppDispatch } from '@/app/hooks'

import { setBpmnDefaultConnection } from '../../store/editorSlice'
import type { BpmnNodePropertyTabProps } from '../../types/propertyTabs'

import { BpmnGatewayDirectionField } from './BpmnGatewayDirectionField'
import { GatewayRoutingProperties } from './GatewayRoutingProperties'
import { PropertiesTabLayout } from './PropertiesTabLayout'

export default function ExclusiveGatewayPropertiesTab({
  node,
  onUpdate,
}: BpmnNodePropertyTabProps) {
  const { t } = useTranslation()
  const dispatch = useAppDispatch()
  const p = node.properties

  return (
    <PropertiesTabLayout
      title={t('designer.props.node.exclusiveGateway.title')}
      description={t('designer.props.node.exclusiveGateway.desc')}
    >
      <GatewayRoutingProperties
        nodeId={node.id}
        defaultConnectionId={p.default as string | undefined}
        onDefaultConnectionChange={(connectionId) =>
          dispatch(setBpmnDefaultConnection({ nodeId: node.id, connectionId }))
        }
      />
      <BpmnGatewayDirectionField
        value={p.gatewayDirection}
        allowMixed
        onChange={(gatewayDirection) => onUpdate(node.id, { gatewayDirection })}
      />
    </PropertiesTabLayout>
  )
}
