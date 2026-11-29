import { Form, Input, Select } from 'antd'
import { useTranslation } from 'react-i18next'

import { InvalidPropertyValue } from './InvalidPropertyValue'

type CallTarget = { classpath?: string; version?: string }

export function ProcessCallTargetFields({
  value,
  onChange,
}: {
  value: CallTarget
  onChange: (value: CallTarget) => void
}) {
  const { t } = useTranslation()
  const conflict = value.classpath !== undefined && value.version !== undefined
  const selected = conflict ? null : value.version !== undefined ? 'version' : 'classpath'
  const selectedValue = selected === null ? undefined : value[selected]
  const invalidSelectedValue = selectedValue !== undefined && typeof selectedValue !== 'string'
  const select = (target: 'classpath' | 'version') =>
    onChange({
      classpath: target === 'classpath' ? (value.classpath ?? '') : undefined,
      version: target === 'version' ? (value.version ?? '') : undefined,
    })

  return (
    <>
      <Form.Item
        label={t('designer.props.processCall.targetType')}
        required
        validateStatus={conflict ? 'error' : undefined}
        help={conflict ? t('designer.props.common.chooseOneSource') : undefined}
      >
        <Select<'classpath' | 'version'>
          value={selected}
          placeholder={t('designer.props.common.chooseOneSource')}
          aria-label={t('designer.props.processCall.targetType')}
          options={[
            { value: 'classpath', label: t('designer.props.processCall.targetType.classpath') },
            { value: 'version', label: t('designer.props.processCall.targetType.version') },
          ]}
          onChange={select}
        />
      </Form.Item>
      {selected !== null && (
        <Form.Item
          label={t(`designer.props.processCall.${selected}`)}
          required
          validateStatus={invalidSelectedValue ? 'error' : undefined}
        >
          {invalidSelectedValue ? (
            <InvalidPropertyValue onClear={() => onChange({ [selected]: undefined })} />
          ) : (
            <Input
              value={selectedValue ?? ''}
              onChange={(event) => onChange({ [selected]: event.target.value })}
              placeholder={t(`designer.props.processCall.${selected}Placeholder`)}
              aria-label={t(`designer.props.processCall.${selected}`)}
            />
          )}
        </Form.Item>
      )}
    </>
  )
}
