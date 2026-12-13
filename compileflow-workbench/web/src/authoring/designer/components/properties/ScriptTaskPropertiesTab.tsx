import { Divider } from 'antd'
import { useTranslation } from 'react-i18next'

import type { ActionDefinition } from '@/shared/processes/types/action'

import { usePropertyLabels } from '../../hooks/usePropertyLabels'
import type { BpmnNodePropertyTabProps } from '../../types/propertyTabs'

import { ActionEditor } from './ActionEditor'
import { ActionPolicyFields } from './ActionPolicyFields'
import { BpmnLoopCharacteristicsFields } from './BpmnLoopCharacteristicsFields'
import { PropertiesTabLayout } from './PropertiesTabLayout'

const SCRIPT_ACTION_TYPES = ['script'] as const

export default function ScriptTaskPropertiesTab({ node, onUpdate }: BpmnNodePropertyTabProps) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()
  const properties = node.properties

  const update = (field: string, value: unknown) => {
    onUpdate(node.id, { [field]: value })
  }
  const action: ActionDefinition = {
    actionType: 'script',
    language: properties.scriptFormat,
    source: properties.script,
    execution: properties.execution,
    mappings: properties.mappings,
    invocationPolicy: properties.invocationPolicy,
    effectPolicy: properties.effectPolicy,
  }
  const updateAction = (value: ActionDefinition) => {
    onUpdate(node.id, {
      scriptFormat: value.language,
      script: value.source,
      execution: value.execution,
      mappings: value.mappings,
      invocationPolicy: value.invocationPolicy,
      effectPolicy: value.effectPolicy,
    })
  }

  return (
    <PropertiesTabLayout title={t('designer.props.section.scriptConfig')}>
      <ActionEditor
        value={action}
        onChange={updateAction}
        allowedActionTypes={SCRIPT_ACTION_TYPES}
      />
      <Divider style={{ margin: '16px 0' }}>{labels.sectionExecControl}</Divider>
      <ActionPolicyFields node={node} action={action} onChange={updateAction} />
      <BpmnLoopCharacteristicsFields
        value={properties.loopCharacteristics}
        onChange={(loopCharacteristics) => update('loopCharacteristics', loopCharacteristics)}
      />
    </PropertiesTabLayout>
  )
}
