import { Divider, Form, Input, Switch } from 'antd'
import { useTranslation } from 'react-i18next'

import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { usePropertyLabels } from '../../hooks/usePropertyLabels'

import { PropertiesTabLayout } from './PropertiesTabLayout'
import { PropertyValueGuard } from './PropertyValueGuard'
import { WaitDeadlineFields } from './WaitDeadlineFields'
import { WaitOutputsField } from './WaitOutputsField'
import { WaitTargetField } from './WaitTargetField'

interface WaitTaskPropertiesTabProps {
  node: TbbpmNode
  onUpdate: (nodeId: string, updates: Partial<TbbpmNode['properties']>) => void
}

function TriggerTip() {
  const { t } = useTranslation()

  return (
    <div
      style={{
        padding: 8,
        background: 'var(--color-warning-bg)',
        border: '1px solid var(--color-warning-border)',
        borderRadius: 4,
        fontSize: 12,
        color: 'var(--warning-dark)',
        marginTop: 8,
      }}
    >
      {t('designer.props.node.waitTask.triggerTip')}
    </div>
  )
}

export function WaitTaskPropertiesTab({ node, onUpdate }: WaitTaskPropertiesTabProps) {
  const { t } = useTranslation()
  const labels = usePropertyLabels()
  const eventEnabled = node.properties.event !== undefined

  return (
    <PropertiesTabLayout
      title={t('designer.props.node.waitTask.title')}
      description={t('designer.props.node.waitTask.desc')}
    >
      <Divider style={{ margin: '0 0 16px 0' }}>{labels.sectionBasic}</Divider>
      <Form.Item label={t('designer.props.node.waitTask.eventEnabled')}>
        <Switch
          checked={eventEnabled}
          aria-label={t('designer.props.node.waitTask.eventEnabled')}
          onChange={(enabled) => onUpdate(node.id, { event: enabled ? '' : undefined })}
        />
      </Form.Item>
      {eventEnabled && (
        <>
          <Form.Item
            label={t('designer.props.node.waitTask.eventName')}
            required
            help={t('designer.props.node.waitTask.eventHelp')}
          >
            <PropertyValueGuard
              value={node.properties.event}
              kind="string"
              onClear={() => onUpdate(node.id, { event: undefined })}
            >
              <Input
                value={node.properties.event || ''}
                onChange={(event) => onUpdate(node.id, { event: event.target.value })}
                placeholder={labels.phEventName}
                aria-label={t('designer.props.node.waitTask.eventName')}
              />
            </PropertyValueGuard>
          </Form.Item>
        </>
      )}
      <WaitDeadlineFields value={node.properties} onChange={(value) => onUpdate(node.id, value)} />

      <WaitTargetField
        value={node.properties.outcomeVariable}
        onChange={(value) => onUpdate(node.id, { outcomeVariable: value })}
      />
      <WaitTargetField
        property="resolvedAtVariable"
        value={node.properties.resolvedAtVariable}
        onChange={(value) => onUpdate(node.id, { resolvedAtVariable: value })}
      />
      <WaitOutputsField
        properties={node.properties}
        onChange={(value) => onUpdate(node.id, { waitOutputs: value })}
      />
      <TriggerTip />
    </PropertiesTabLayout>
  )
}
