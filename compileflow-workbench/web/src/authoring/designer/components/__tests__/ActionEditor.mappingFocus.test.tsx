import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import { describe, expect, it, vi } from 'vitest'

import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type { ActionDefinition, VariableMapping } from '@/shared/processes/types/action'

import { ActionEditor } from '../properties/ActionEditor'

vi.mock('@/app/hooks', () => ({
  useAppSelector: () => ({ variables: [{ name: 'result', dataType: 'java.lang.String' }] }),
}))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/components/LazyMonacoEditor', () => ({ MonacoEditor: () => null }))

const UP = 'designer.props.common.moveInputUp'
const DOWN = 'designer.props.common.moveInputDown'
const NAME = 'designer.props.common.methodParameter'

function input(target: string, value = target): VariableMapping {
  return { direction: 'input', target, dataType: 'java.lang.String', value }
}

function Harness({
  mappings,
  onChange,
}: {
  mappings: VariableMapping[]
  onChange: (action: ActionDefinition) => void
}) {
  const [action, setAction] = useState<ActionDefinition>({ actionType: 'class', mappings })
  return (
    <ActionEditor
      value={action}
      onChange={(next) => {
        // Store updates may clone the mappings; object identity is not a row identifier.
        setAction({ ...next, mappings: next.mappings?.map((mapping) => ({ ...mapping })) })
        onChange(next)
      }}
    />
  )
}

function card(index: number) {
  return within(screen.getAllByRole('group')[index])
}

function names() {
  return screen
    .getAllByRole('textbox', { name: NAME })
    .map((field) => (field as HTMLInputElement).value)
}

describe('method input keyboard movement', () => {
  it('keeps the same input focused through repeated moves and reverses at each boundary', async () => {
    render(<Harness mappings={[input('A'), input('B'), input('C')]} onChange={vi.fn()} />)
    const user = userEvent.setup()
    card(0).getByRole('button', { name: DOWN }).focus()

    await user.keyboard('{Enter}')
    expect(names()).toEqual(['B', 'A', 'C'])
    expect(card(1).getByRole('button', { name: DOWN })).toHaveFocus()

    await user.keyboard('{Enter}')
    expect(names()).toEqual(['B', 'C', 'A'])
    expect(card(2).getByRole('button', { name: DOWN })).toBeDisabled()
    expect(card(2).getByRole('button', { name: UP })).toHaveFocus()

    await user.keyboard('{Enter}{Enter}')
    expect(names()).toEqual(['A', 'B', 'C'])
    expect(card(0).getByRole('button', { name: UP })).toBeDisabled()
    expect(card(0).getByRole('button', { name: DOWN })).toHaveFocus()
  })

  it('follows unnamed and duplicate inputs without moving an interleaved output', async () => {
    const output: VariableMapping = { direction: 'output', source: 'execute', target: 'result' }
    const first = input('', 'first')
    const second = input('duplicate', 'second')
    const third = input('duplicate', 'third')
    const onChange = vi.fn()
    render(<Harness mappings={[first, output, second, third]} onChange={onChange} />)
    const user = userEvent.setup()
    card(0).getByRole('button', { name: DOWN }).focus()

    await user.keyboard('{Enter}')
    expect(onChange.mock.lastCall?.[0].mappings).toEqual([second, output, first, third])
    expect(card(2).getByRole('button', { name: DOWN })).toHaveFocus()

    await user.keyboard('{Enter}')
    expect(onChange.mock.lastCall?.[0].mappings).toEqual([second, output, third, first])
    expect(card(3).getByRole('button', { name: UP })).toHaveFocus()

    await user.keyboard('{Enter}')
    expect(onChange.mock.lastCall?.[0].mappings).toEqual([second, output, first, third])
    expect(card(2).getByRole('button', { name: UP })).toHaveFocus()
  })

  it('keeps ordinary input fields mounted and focused while their values are edited', async () => {
    const onChange = vi.fn()
    render(<Harness mappings={[input('')]} onChange={onChange} />)
    const user = userEvent.setup()
    const name = screen.getByRole('textbox', { name: NAME })
    await user.click(name)
    await user.keyboard('customerId')

    expect(screen.getByRole('textbox', { name: NAME })).toBe(name)
    expect(name).toHaveValue('customerId')
    expect(name).toHaveFocus()

    const value = screen.getByRole('textbox', { name: 'designer.props.col.value' })
    await user.click(value)
    await user.keyboard('original-value')
    expect(screen.getByRole('textbox', { name: 'designer.props.col.value' })).toBe(value)
    expect(value).toHaveFocus()
    expect(onChange.mock.lastCall?.[0].mappings).toEqual([input('customerId', 'original-value')])
  })
})

describe('lossless XML text in action mappings', () => {
  it.each(['BPMN', 'TBBPM'])(
    'preserves tabs, spaces and mixed line endings when editing %s literals',
    async (type) => {
      const attrs = 'target="body" dataType="String" value=" A&#10;B&#13;C&#13;&#10;D&#9; "'
      const parse = type === 'BPMN' ? parseBpmnXml : parseTbbpmXml
      const xml =
        type === 'BPMN'
          ? `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org" targetNamespace="urn:test">
      <process id="flow" isExecutable="true"><serviceTask id="send"><extensionElements>
      <cf:action type="class" class="example.Send"><cf:input ${attrs}/></cf:action>
      </extensionElements></serviceTask></process></definitions>`
          : `<bpm code="flow"><autoTask id="send"><action type="class" class="example.Send"><input ${attrs}/></action></autoTask></bpm>`
      const process = parse(xml).data!
      const item = process.nodes[0].properties
      const initial = item.action!.mappings!
      expect(initial[0]).toMatchObject({ value: ' A\nB\rC\r\nD\t ' })
      render(
        <Harness
          mappings={initial}
          onChange={(action) => {
            item.action = action
          }}
        />
      )
      const user = userEvent.setup()
      const field = screen.getByRole('textbox', {
        name: 'designer.props.col.value',
      }) as HTMLTextAreaElement
      expect(field).toHaveValue(' A\nB\nC\nD\t ')
      await user.click(field)
      field.setSelectionRange(5, 5)
      await user.keyboard('x')
      field.setSelectionRange(field.value.length, field.value.length)
      await user.keyboard('!')
      const saved = generateProcessXml(process)
      expect(saved).toContain('value=" A&#10;B&#13;xC&#13;&#10;D&#9; !"')
      expect(parse(saved).data!.nodes[0].properties.action?.mappings?.[0]).toMatchObject({
        value: ' A\nB\rxC\r\nD\t !',
      })
      await user.clear(field)
      expect(generateProcessXml(process)).toContain('value=""')
    }
  )
})
