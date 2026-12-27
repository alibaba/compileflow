import { fireEvent, screen } from '@testing-library/react'
import { useState } from 'react'
import { vi } from 'vitest'

import type { ActionDefinition, VariableMapping } from '@/shared/processes/types/action'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { ActionEditor, VariableMappingsEditor } from '../properties/ActionEditor'

vi.mock('../properties/ScriptSourceEditor', () => ({
  ScriptSourceEditor: ({
    value,
    onChange,
    ariaLabel,
  }: {
    value: string
    onChange: (value: string) => void
    ariaLabel: string
  }) => (
    <textarea
      aria-label={ariaLabel}
      value={value}
      onChange={(event) => onChange(event.target.value)}
    />
  ),
}))

vi.mock('@/app/hooks', () => ({
  useAppSelector: () => ({ variables: [] }),
}))

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}))

function ProcessCallMappingsHarness({
  onChange,
}: {
  onChange: (value: VariableMapping[]) => void
}) {
  const [value, setValue] = useState<VariableMapping[]>([])
  return (
    <VariableMappingsEditor
      value={value}
      processCall
      onChange={(nextValue) => {
        setValue(nextValue)
        onChange(nextValue)
      }}
    />
  )
}

function ActionEditorHarness({ onChange }: { onChange: (value: ActionDefinition) => void }) {
  const [value, setValue] = useState<ActionDefinition>({
    actionType: 'script',
    language: 'qlexpress',
    source: '"Hello"',
    mappings: [],
  })
  return (
    <ActionEditor
      value={value}
      onChange={(nextValue) => {
        setValue(nextValue)
        onChange(nextValue)
      }}
    />
  )
}

describe('VariableMappingsEditor', () => {
  it('repairs unsupported process-call fields explicitly without losing the child return name', () => {
    const onChange = vi.fn()
    const mapping = {
      direction: 'output' as const,
      target: 'result',
      source: 'receipt',
      dataType: 'String',
      unexpected: 'keep until repaired',
    }
    render(<VariableMappingsEditor processCall value={[mapping]} onChange={onChange} />)
    expect(screen.getByText('designer.validation.property.mapping.unsupportedFields')).toBeVisible()
    expect(onChange).not.toHaveBeenCalled()
    fireEvent.click(
      screen.getByRole('button', { name: 'designer.props.common.removeUnsupportedMappingFields' })
    )
    expect(onChange).toHaveBeenCalledExactlyOnceWith([
      { direction: 'output', target: 'result', source: 'receipt' },
    ])
    expect(mapping.unexpected).toBe('keep until repaired')
  })

  it('uses the process-call contract without a Java type field', () => {
    const onChange = vi.fn()
    render(<ProcessCallMappingsHarness onChange={onChange} />)

    expect(screen.getByText('designer.props.section.varTransfer')).toBeInTheDocument()
    expect(screen.getByText('designer.props.table.emptySubVars')).toBeInTheDocument()
    expect(screen.queryByText('designer.props.col.javaType')).not.toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: 'plus designer.props.common.add' }))

    expect(onChange).toHaveBeenLastCalledWith([{ direction: 'input', target: '' }])
    expect(screen.queryByText('designer.props.col.javaType')).not.toBeInTheDocument()
  })

  it('binds a child output name to a variable of the calling process', () => {
    const onChange = vi.fn()
    render(
      <VariableMappingsEditor
        value={[{ direction: 'output', source: 'receipt', target: 'result' }]}
        processCall
        onChange={onChange}
      />
    )
    const child = screen.getByLabelText('designer.props.col.callOutputSource')
    expect(child).toHaveValue('receipt')
    expect(screen.getByRole('combobox', { name: 'designer.props.col.mappingTarget' })).toBeVisible()
    expect(screen.queryByLabelText('designer.props.col.mappingReference')).not.toBeInTheDocument()
    expect(screen.queryByLabelText('designer.props.col.javaType')).not.toBeInTheDocument()
    fireEvent.change(child, { target: { value: 'receiptId' } })
    expect(onChange).toHaveBeenLastCalledWith([
      { direction: 'output', source: 'receiptId', target: 'result' },
    ])
  })

  it('exposes editable mapping fields by accessible labels', () => {
    const onChange = vi.fn()
    render(<ProcessCallMappingsHarness onChange={onChange} />)

    fireEvent.click(screen.getByRole('button', { name: 'plus designer.props.common.add' }))
    fireEvent.change(screen.getByLabelText('designer.props.col.callInputTarget'), {
      target: { value: 'request' },
    })
    fireEvent.change(screen.getByLabelText('designer.props.col.mappingReference'), {
      target: { value: 'payload' },
    })

    expect(onChange).toHaveBeenLastCalledWith([
      { direction: 'input', target: 'request', source: 'payload' },
    ])
  })
})

describe('ActionEditor', () => {
  it('uses the single action result without asking for a source field', () => {
    const onChange = vi.fn()
    render(
      <ActionEditor
        value={{
          actionType: 'class',
          mappings: [{ direction: 'output', target: 'result', dataType: 'String' }],
        }}
        onChange={onChange}
      />
    )
    expect(screen.getByText('designer.props.common.actionOutputHelp')).toBeVisible()
    expect(screen.getByRole('combobox', { name: 'designer.props.col.mappingTarget' })).toBeVisible()
    expect(screen.queryByLabelText('designer.props.col.localVarName')).not.toBeInTheDocument()
    expect(screen.queryByLabelText('designer.props.col.callOutputSource')).not.toBeInTheDocument()
    expect(onChange).not.toHaveBeenCalled()
  })

  it('preserves an unexpected source in a pasted action output until explicitly removed', () => {
    const onChange = vi.fn()
    render(
      <ActionEditor
        value={{
          actionType: 'class',
          mappings: [
            { direction: 'output', source: 'stale', target: 'result', dataType: 'String' },
          ],
        }}
        onChange={onChange}
      />
    )
    expect(screen.getByText('stale')).toBeVisible()
    expect(onChange).not.toHaveBeenCalled()
    fireEvent.click(
      screen.getByRole('button', { name: 'designer.props.common.removeActionOutputSource' })
    )
    expect(onChange.mock.lastCall?.[0].mappings).toEqual([
      { direction: 'output', target: 'result', dataType: 'String' },
    ])
  })

  it('writes a literal input value and leaves the variable default contract alone', () => {
    const onChange = vi.fn()
    render(<ProcessCallMappingsHarness onChange={onChange} />)
    fireEvent.click(screen.getByRole('button', { name: 'plus designer.props.common.add' }))
    fireEvent.mouseDown(
      screen.getByRole('combobox', { name: 'designer.props.col.inputValueSource' })
    )
    fireEvent.click(
      screen.getByText('designer.props.common.inputFromLiteral', {
        selector: '.ant-select-item-option-content',
      })
    )
    fireEvent.change(screen.getByLabelText('designer.props.col.value'), {
      target: { value: 'constant' },
    })
    expect(onChange.mock.lastCall?.[0][0]).toMatchObject({ value: 'constant' })
    expect(onChange.mock.lastCall?.[0][0]).not.toHaveProperty('defaultValue')
  })

  it('exposes script action fields by accessible labels', () => {
    const onChange = vi.fn()
    render(<ActionEditorHarness onChange={onChange} />)

    fireEvent.change(screen.getByLabelText('designer.props.common.scriptLanguage'), {
      target: { value: 'java' },
    })
    fireEvent.change(screen.getByLabelText('designer.props.common.scriptSource'), {
      target: { value: 'return true;' },
    })

    expect(onChange).toHaveBeenLastCalledWith(expect.objectContaining({ source: 'return true;' }))
    expect(onChange.mock.lastCall?.[0].execution).toBeUndefined()
  })
})
