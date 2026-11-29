import { Divider } from 'antd'
import { useCallback } from 'react'
import { useTranslation } from 'react-i18next'

import { usePropertyLabels } from '../../hooks/usePropertyLabels'
import type { ActionDefinition } from '../../types/action'
import type { TbbpmNode } from '../../types/tbbpm'

import { ActionEditor } from './ActionEditor'
import { ActionPolicyFields } from './ActionPolicyFields'
import { PropertiesTabLayout } from './PropertiesTabLayout'

type AutoTaskProperties = TbbpmNode['properties']
const AUTO_TASK_ACTION_TYPES = ['class', 'bean'] as const

interface AutoTaskPropertiesTabProps {
  node: TbbpmNode
  onUpdate: (nodeId: string, updates: Partial<AutoTaskProperties>) => void
}

export function AutoTaskPropertiesTab({ node, onUpdate }: AutoTaskPropertiesTabProps) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()

  const handleActionChange = useCallback(
    (action: ActionDefinition) => {
      onUpdate(node.id, { action })
    },
    [node.id, onUpdate]
  )

  return (
    <PropertiesTabLayout
      title={t('designer.props.node.autoTask.title')}
      description={t('designer.props.node.autoTask.desc')}
    >
      <Divider style={{ margin: '0 0 16px 0' }}>{labels.sectionActionType}</Divider>
      <ActionEditor
        value={node.properties.action || { actionType: 'class' }}
        onChange={handleActionChange}
        allowedActionTypes={AUTO_TASK_ACTION_TYPES}
      />

      <ActionPolicyFields
        node={node}
        action={node.properties.action || { actionType: 'class' }}
        onChange={handleActionChange}
      />
    </PropertiesTabLayout>
  )
}
