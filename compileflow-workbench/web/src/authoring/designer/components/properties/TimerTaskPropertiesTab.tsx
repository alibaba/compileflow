import { Form, Input, Select } from 'antd'
import { useTranslation } from 'react-i18next'

import { usePropertyChange } from '../../hooks/usePropertyChange'
import type { TbbpmNodePropertyTabProps } from '../../types/propertyTabs'

import { ConflictingScheduleValues } from './ConflictingScheduleValues'
import { PropertiesTabLayout } from './PropertiesTabLayout'
import { PropertyValueGuard } from './PropertyValueGuard'

type ScheduleProperty = 'duration' | 'durationExpression' | 'wakeAt' | 'wakeAtExpression'

const SCHEDULE_PROPERTIES: readonly ScheduleProperty[] = [
  'duration',
  'durationExpression',
  'wakeAt',
  'wakeAtExpression',
]

export function TimerTaskPropertiesTab({ node, onUpdate }: TbbpmNodePropertyTabProps) {
  const { t } = useTranslation()
  const { handleInputChange } = usePropertyChange(node.id, onUpdate)
  const declared = SCHEDULE_PROPERTIES.filter((property) => node.properties[property] !== undefined)
  const conflict = declared.length > 1
  const scheduleProperty = conflict ? null : (declared[0] ?? 'duration')

  const selectSchedule = (selected: ScheduleProperty) => {
    onUpdate(node.id, {
      duration: selected === 'duration' ? (node.properties.duration ?? '') : undefined,
      durationExpression:
        selected === 'durationExpression' ? (node.properties.durationExpression ?? '') : undefined,
      wakeAt: selected === 'wakeAt' ? (node.properties.wakeAt ?? '') : undefined,
      wakeAtExpression:
        selected === 'wakeAtExpression' ? (node.properties.wakeAtExpression ?? '') : undefined,
    })
  }

  return (
    <PropertiesTabLayout
      title={t('designer.props.node.timerTask.title')}
      description={t('designer.props.node.timerTask.desc')}
    >
      <Form.Item
        label={t('designer.props.node.timerTask.scheduleType')}
        required
        validateStatus={conflict ? 'error' : undefined}
        help={conflict ? t('designer.props.common.chooseOneSource') : undefined}
      >
        <Select
          value={scheduleProperty}
          placeholder={t('designer.props.common.chooseOneSource')}
          onChange={selectSchedule}
          aria-label={t('designer.props.node.timerTask.scheduleType')}
        >
          {SCHEDULE_PROPERTIES.map((property) => (
            <Select.Option key={property} value={property}>
              {t(`designer.props.node.timerTask.${property}`)}
            </Select.Option>
          ))}
        </Select>
      </Form.Item>
      {conflict && (
        <ConflictingScheduleValues
          entries={declared.map((key) => ({
            label: t(`designer.props.node.timerTask.${key}`),
            value: node.properties[key],
          }))}
        />
      )}
      {scheduleProperty !== null && (
        <Form.Item
          label={t(`designer.props.node.timerTask.${scheduleProperty}`)}
          required
          help={t(`designer.props.node.timerTask.${scheduleProperty}Help`)}
        >
          <PropertyValueGuard
            value={node.properties[scheduleProperty]}
            kind="string"
            onClear={() => onUpdate(node.id, { [scheduleProperty]: undefined })}
          >
            <Input
              value={node.properties[scheduleProperty] || ''}
              onChange={handleInputChange(scheduleProperty)}
              aria-label={t(`designer.props.node.timerTask.${scheduleProperty}`)}
            />
          </PropertyValueGuard>
        </Form.Item>
      )}
    </PropertiesTabLayout>
  )
}
