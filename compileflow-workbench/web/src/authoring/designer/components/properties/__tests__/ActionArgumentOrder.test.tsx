import { fireEvent, render, screen, within } from '@testing-library/react'
import { useState } from 'react'
import { describe, expect, test, vi } from 'vitest'

import {
  BPMN_ACTION_XML,
  generateActionElementXml,
  parseActionElement,
} from '@/shared/processes/serialization/actionXml'
import type { ActionDefinition } from '@/shared/processes/types/action'

import { ActionEditor } from '../ActionEditor'

vi.mock('@/app/hooks', () => ({ useAppSelector: () => ({ variables: [] }) }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

describe.each(['class', 'bean'] as const)('%s named method inputs', (actionType) => {
  test('changes evaluation order while keeping each source and literal bound to its named parameter in both formats', () => {
    let saved: ActionDefinition
    function Editor() {
      const [action, setAction] = useState<ActionDefinition>({
        actionType,
        className: 'sample.Service',
        method: 'send',
        ...(actionType === 'bean' ? { bean: 'service' } : {}),
        mappings: [
          { direction: 'input', target: 'to', source: 'emailAddress', dataType: 'String' },
          { direction: 'output', target: 'result', dataType: 'String' },
          { direction: 'input', target: 'body', value: 'Hello', dataType: 'String' },
        ],
      })
      saved = action
      return <ActionEditor value={action} onChange={setAction} />
    }
    render(<Editor />)
    const first = within(
      screen.getByRole('group', { name: 'designer.props.common.methodParameter · to' })
    )
    expect(first.getByRole('button', { name: 'designer.props.common.moveInputUp' })).toBeDisabled()
    fireEvent.click(first.getByRole('button', { name: 'designer.props.common.moveInputDown' }))
    expect(
      screen
        .getAllByLabelText('designer.props.common.methodParameter')
        .map((field) => (field as HTMLInputElement).value)
    ).toEqual(['body', 'to'])
    for (const dialect of [{ prefix: '', namespaceUri: null }, BPMN_ACTION_XML]) {
      const xml = generateActionElementXml(saved!, '', '  ', dialect)
      const document = new DOMParser().parseFromString(
        `<root xmlns:cf="${BPMN_ACTION_XML.namespaceUri}">${xml}</root>`,
        'text/xml'
      )
      const parsed = parseActionElement(document.documentElement.firstElementChild!, dialect)
      expect(parsed.mappings).toEqual([
        { direction: 'input', target: 'body', value: 'Hello', dataType: 'String' },
        { direction: 'input', target: 'to', source: 'emailAddress', dataType: 'String' },
        { direction: 'output', target: 'result', dataType: 'String' },
      ])
    }
  })
})
