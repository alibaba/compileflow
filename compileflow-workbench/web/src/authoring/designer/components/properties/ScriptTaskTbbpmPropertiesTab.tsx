import { Divider } from 'antd'
import { useCallback } from 'react'
import { useTranslation } from 'react-i18next'

import type { ActionDefinition } from '@/shared/processes/types/action'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { usePropertyLabels } from '../../hooks/usePropertyLabels'

import { ActionEditor } from './ActionEditor'
import { ActionPolicyFields } from './ActionPolicyFields'
import { PropertiesTabLayout } from './PropertiesTabLayout'

const SCRIPT_ACTION_TYPES = ['script'] as const

interface ScriptTaskTbbpmPropertiesTabProps {
  node: TbbpmNode
  onUpdate: (nodeId: string, updates: Partial<TbbpmNode['properties']>) => void
}

export function ScriptTaskTbbpmPropertiesTab({
  node,
  onUpdate,
}: ScriptTaskTbbpmPropertiesTabProps) {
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
      title={t('designer.props.node.scriptTbbpm.title')}
      description={t('designer.props.node.scriptTbbpm.desc')}
    >
      <Divider style={{ margin: '0 0 16px 0' }}>{t('designer.props.section.scriptConfig')}</Divider>
      <ActionEditor
        value={node.properties.action || { actionType: 'script', language: 'qlexpress' }}
        onChange={handleActionChange}
        allowedActionTypes={SCRIPT_ACTION_TYPES}
      />
      <Divider style={{ margin: '16px 0' }}>{labels.sectionExecControl}</Divider>
      <ActionPolicyFields
        node={node}
        action={node.properties.action || { actionType: 'script', language: 'qlexpress' }}
        onChange={handleActionChange}
      />
    </PropertiesTabLayout>
  )
}
