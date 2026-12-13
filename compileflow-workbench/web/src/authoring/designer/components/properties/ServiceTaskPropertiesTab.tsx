import type { ActionDefinition } from '@/shared/processes/types/action'

import { usePropertyLabels } from '../../hooks/usePropertyLabels'
import type { BpmnNodePropertyTabProps } from '../../types/propertyTabs'

import { ActionEditor, createDefaultAction } from './ActionEditor'
import { ActionPolicyFields } from './ActionPolicyFields'
import { BpmnLoopCharacteristicsFields } from './BpmnLoopCharacteristicsFields'
import { PropertiesTabLayout } from './PropertiesTabLayout'

const SERVICE_TASK_ACTION_TYPES = ['class', 'bean'] as const

export default function ServiceTaskPropertiesTab({ node, onUpdate }: BpmnNodePropertyTabProps) {
  const labels = usePropertyLabels()
  const properties = node.properties
  const action = (properties.action as ActionDefinition | undefined) || createDefaultAction()

  const update = (field: string, value: unknown) => {
    onUpdate(node.id, { [field]: value })
  }

  return (
    <PropertiesTabLayout title={labels.sectionActionConfig}>
      <ActionEditor
        value={action}
        onChange={(value) => update('action', value)}
        allowedActionTypes={SERVICE_TASK_ACTION_TYPES}
      />
      <ActionPolicyFields
        node={node}
        action={action}
        onChange={(value) => update('action', value)}
      />
      <BpmnLoopCharacteristicsFields
        value={properties.loopCharacteristics}
        onChange={(loopCharacteristics) => update('loopCharacteristics', loopCharacteristics)}
      />
    </PropertiesTabLayout>
  )
}
