import { Select } from 'antd'

import type { VariableMapping } from '@/shared/processes/types/action'

import { usePropertyLabels } from '../../hooks/usePropertyLabels'

import { XmlValueTextArea } from './XmlValueTextArea'

interface MappedVariableTargetEditorProps {
  variable: VariableMapping
  processVariableNames: string[]
  onChange: (value: string | undefined) => void
}

export function MappedVariableTargetEditor({
  variable,
  processVariableNames,
  onChange,
}: MappedVariableTargetEditorProps) {
  const labels = usePropertyLabels()

  if (variable.direction === 'output') {
    return (
      <Select
        allowClear={false}
        size="small"
        status={!variable.target ? 'error' : undefined}
        value={variable.target || undefined}
        onChange={onChange}
        options={processVariableNames.map((name) => ({ label: name, value: name }))}
        placeholder={labels.phMappingReference}
        aria-label={labels.colMappingTarget}
        style={{ width: '100%' }}
      />
    )
  }

  return (
    <XmlValueTextArea
      size="small"
      value={variable.source || ''}
      onChange={onChange}
      placeholder={labels.phInputExpression}
      aria-label={labels.colMappingReference}
    />
  )
}
