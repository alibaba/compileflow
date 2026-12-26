import { Button, Flex } from 'antd'
import { useTranslation } from 'react-i18next'

import { XmlValueTextArea } from './XmlValueTextArea'

export function OptionalConditionField({
  label,
  value,
  onChange,
  placeholder,
}: {
  label: string
  value: string | undefined
  onChange: (value: string | undefined) => void
  placeholder?: string
}) {
  const { t } = useTranslation()
  const incomplete = value !== undefined && !value.trim()
  return (
    <Flex vertical gap={4} align="start">
      <XmlValueTextArea
        value={value}
        onChange={onChange}
        placeholder={placeholder}
        aria-label={label}
        aria-invalid={incomplete}
        status={incomplete ? 'error' : undefined}
        style={{ fontFamily: 'var(--font-family-code)' }}
      />
      {value !== undefined && (
        <Button size="small" onClick={() => onChange(undefined)}>
          {t('designer.edge.removeCondition')}
        </Button>
      )}
    </Flex>
  )
}
