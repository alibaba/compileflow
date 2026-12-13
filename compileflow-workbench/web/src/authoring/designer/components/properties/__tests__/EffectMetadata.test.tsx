import { fireEvent, screen, within } from '@testing-library/react'
import { useState } from 'react'
import { expect, it, vi } from 'vitest'

import { safeParseTbbpmNode } from '@/shared/processes/schemas/tbbpmSchemas'
import {
  BPMN_ACTION_XML,
  generateActionElementXml,
} from '@/shared/processes/serialization/actionXml'
import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import {
  type ActionDefinition,
  type ReconcileActionDefinition,
  persistedEffectRequestFields,
} from '@/shared/processes/types/action'
import { isTbbpmNode } from '@/shared/processes/types/typeGuards'
import { renderWithAntd } from '@/test/renderWithAntd'

import { parseClipboardData } from '../../../hooks/clipboardData'
import { actionFindings } from '../../../validation/actionValidation'
import { mappingFindings } from '../../../validation/mappingValidation'
import { ActionEditor, ReconcileActionEditor } from '../ActionEditor'

vi.mock('@/app/hooks', () => ({ useAppSelector: () => ({ variables: [] }) }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('../ScriptSourceEditor', () => ({ ScriptSourceEditor: () => null }))

function assertRoundTrips(action: ActionDefinition) {
  for (const dialect of [{ prefix: '', namespaceUri: null }, BPMN_ACTION_XML]) {
    const actionXml = generateActionElementXml(action, '', '  ', dialect)
    const parse = dialect.namespaceUri ? parseBpmnXml : parseTbbpmXml
    const xml = dialect.namespaceUri
      ? `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
          xmlns:cf="${dialect.namespaceUri}" targetNamespace="urn:effect-metadata">
          <process id="metadata" isExecutable="true"><serviceTask id="send">
            <extensionElements>${actionXml}</extensionElements>
          </serviceTask></process></definitions>`
      : `<bpm code="metadata"><autoTask id="send">${actionXml}</autoTask></bpm>`
    const parsed = parse(xml)
    expect(parsed.success, parsed.error?.message).toBe(true)
    const reopened = parse(generateProcessXml(parsed.data!))
    expect(reopened.success, reopened.error?.message).toBe(true)
    const restored = reopened.data!.nodes[0].properties.action!
    expect(restored).toMatchObject(action)
    expect(actionFindings(restored)).toEqual([])
    expect(
      mappingFindings({
        dialect: dialect.namespaceUri ? 'bpmn' : 'tbbpm',
        mappings: restored.mappings,
        processCall: false,
        singleOutput: true,
        outputDataTypeRequired: true,
        processVariableNames: new Set(),
      })
    ).toEqual([])
    expect(
      safeParseTbbpmNode({
        id: 'send',
        type: 'autoTask',
        position: { x: 0, y: 0 },
        properties: { action: restored },
      }).success
    ).toBe(true)
  }
}

it('selects Effect ID metadata instead of a literal and preserves it through both process formats', async () => {
  let saved: ActionDefinition
  function Editor() {
    const [action, setAction] = useState<ActionDefinition>({
      actionType: 'class',
      className: 'example.Send',
      method: 'send',
      execution: 'effect',
      mappings: [
        { direction: 'input', target: 'key', value: 'old literal', dataType: 'java.lang.String' },
        {
          direction: 'input',
          target: 'requestId',
          source: 'orderId',
          dataType: 'java.lang.String',
        },
      ],
    })
    saved = action
    return <ActionEditor value={action} onChange={setAction} />
  }
  renderWithAntd(<Editor />)
  const keyInput = within(
    screen.getByRole('group', { name: 'designer.props.common.methodParameter · key' })
  )
  fireEvent.mouseDown(
    keyInput.getByRole('combobox', { name: 'designer.props.col.inputValueSource' })
  )
  fireEvent.click(
    await screen.findByText('designer.props.common.inputFromGeneratedRequest', {
      selector: '.ant-select-item-option-content',
    })
  )

  expect(saved!.mappings?.[0]).toMatchObject({
    metadata: 'effectId',
    source: undefined,
    value: undefined,
  })
  expect(persistedEffectRequestFields(saved!.mappings)).toEqual(new Set(['requestId']))
  assertRoundTrips(saved!)
})

it('selects reconcile Effect ID metadata instead of a request-field source in both formats', async () => {
  let saved: ReconcileActionDefinition
  function Editor() {
    const [action, setAction] = useState<ReconcileActionDefinition>({
      actionType: 'class',
      className: 'example.Query',
      method: 'query',
      inputs: [{ source: 'requestId', target: 'key', dataType: 'java.lang.String' }],
    })
    saved = action
    return <ReconcileActionEditor value={action} onChange={setAction} />
  }
  renderWithAntd(<Editor />)
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'designer.props.col.inputValueSource' }))
  fireEvent.click(
    await screen.findByText('designer.props.common.inputFromGeneratedRequest', {
      selector: '.ant-select-item-option-content',
    })
  )

  expect(saved!.inputs?.[0]).toMatchObject({ metadata: 'effectId', source: undefined })
  assertRoundTrips({
    actionType: 'class',
    className: 'example.Send',
    execution: 'effect',
    mappings: [
      { direction: 'input', target: 'requestId', value: 'order-1', dataType: 'java.lang.String' },
    ],
    effectPolicy: {
      recovery: 'reconcile',
      maxAttempts: 1,
      maxReconcileAttempts: 1,
      recoveryDelay: 'PT1S',
      reconcileAction: saved!,
    },
  })
})

async function selectInputSource(group: ReturnType<typeof within>, option: string) {
  fireEvent.mouseDown(group.getByRole('combobox', { name: 'designer.props.col.inputValueSource' }))
  fireEvent.click(await screen.findByText(option, { selector: '.ant-select-item-option-content' }))
}

it('switches Effect inputs between three mutually exclusive sources and preserves an empty string literal', async () => {
  let saved: ActionDefinition
  function Editor() {
    const [action, setAction] = useState<ActionDefinition>({
      actionType: 'class',
      className: 'example.Send',
      execution: 'effect',
      mappings: [{ direction: 'input', target: 'key', source: 'orderId', dataType: 'String' }],
    })
    saved = action
    return <ActionEditor value={action} onChange={setAction} />
  }
  renderWithAntd(<Editor />)
  const group = within(
    screen.getByRole('group', { name: 'designer.props.common.methodParameter · key' })
  )

  expect(group.getByRole('textbox', { name: 'designer.props.col.mappingReference' })).toHaveValue(
    'orderId'
  )
  expect(group.queryByRole('textbox', { name: 'designer.props.col.value' })).not.toBeInTheDocument()
  await selectInputSource(group, 'designer.props.common.inputFromLiteral')
  expect(saved!.mappings?.[0]).toMatchObject({ source: undefined, value: '', metadata: undefined })
  expect(group.getByRole('textbox', { name: 'designer.props.col.value' })).toHaveValue('')
  assertRoundTrips(saved!)
  fireEvent.change(group.getByRole('textbox', { name: 'designer.props.col.value' }), {
    target: { value: 'fixed-id' },
  })
  expect(saved!.mappings?.[0]).toMatchObject({ value: 'fixed-id' })

  await selectInputSource(group, 'designer.props.common.inputFromGeneratedRequest')
  expect(saved!.mappings?.[0]).toMatchObject({
    metadata: 'effectId',
    source: undefined,
    value: undefined,
  })
  expect(group.getByText('designer.props.common.generatedRequestHelp')).toBeInTheDocument()
  expect(group.queryByRole('textbox', { name: 'designer.props.col.value' })).not.toBeInTheDocument()
  expect(
    group.queryByRole('textbox', { name: 'designer.props.col.mappingReference' })
  ).not.toBeInTheDocument()
  assertRoundTrips(saved!)

  await selectInputSource(group, 'designer.props.common.inputFromProcess')
  expect(saved!.mappings?.[0]).toMatchObject({
    metadata: undefined,
    source: undefined,
    value: undefined,
  })
  fireEvent.change(group.getByRole('textbox', { name: 'designer.props.col.mappingReference' }), {
    target: { value: 'requestId' },
  })
  expect(saved!.mappings?.[0]).toMatchObject({
    source: 'requestId',
    metadata: undefined,
    value: undefined,
  })
  assertRoundTrips(saved!)
})

it('keeps conflicting bindings unchanged on opening and supports explicit repair', async () => {
  const onChange = vi.fn()
  const base: ActionDefinition = {
    actionType: 'class',
    className: 'example.Send',
    execution: 'effect',
    mappings: [
      {
        direction: 'input',
        target: 'key',
        source: 'orderId',
        metadata: 'effectId',
        dataType: 'String',
      },
    ],
  }
  renderWithAntd(<ActionEditor value={base} onChange={onChange} />)
  const group = within(
    screen.getByRole('group', { name: 'designer.props.common.methodParameter · key' })
  )
  expect(group.getByText('designer.props.common.invalidInputSource')).toBeInTheDocument()
  expect(onChange).not.toHaveBeenCalled()

  await selectInputSource(group, 'designer.props.common.inputFromProcess')
  expect(onChange).toHaveBeenLastCalledWith(
    expect.objectContaining({
      mappings: [
        expect.objectContaining({ source: 'orderId', metadata: undefined, value: undefined }),
      ],
    })
  )
})

it('does not silently rewrite a generated ID when execution changes and prevents selecting it again', async () => {
  const onChange = vi.fn()
  const base: ActionDefinition = {
    actionType: 'class',
    className: 'example.Send',
    execution: 'effect',
    mappings: [{ direction: 'input', target: 'key', metadata: 'effectId', dataType: 'String' }],
  }
  const view = renderWithAntd(<ActionEditor value={base} onChange={onChange} />)
  expect(screen.getByText('designer.props.common.generatedRequestHelp')).toBeInTheDocument()
  view.rerender(<ActionEditor value={{ ...base, execution: 'replayable' }} onChange={onChange} />)
  const group = within(
    screen.getByRole('group', { name: 'designer.props.common.methodParameter · key' })
  )
  expect(group.getByText('designer.props.common.invalidInputSource')).toBeInTheDocument()
  expect(
    group.queryByText('designer.props.common.inputFromGeneratedRequest')
  ).not.toBeInTheDocument()
  expect(onChange).not.toHaveBeenCalled()
  fireEvent.mouseDown(group.getByRole('combobox', { name: 'designer.props.col.inputValueSource' }))
  const source = await screen.findByText('designer.props.common.inputFromProcess', {
    selector: '.ant-select-item-option-content',
  })
  expect(
    screen.queryByText('designer.props.common.inputFromGeneratedRequest', {
      selector: '.ant-select-item-option-content',
    })
  ).not.toBeInTheDocument()
  fireEvent.click(source)
  expect(onChange).toHaveBeenLastCalledWith(
    expect.objectContaining({
      mappings: [
        expect.objectContaining({ metadata: undefined, value: undefined, source: undefined }),
      ],
    })
  )
})

it('does not expose the generated request ID to an ordinary Action with valid inputs', async () => {
  renderWithAntd(
    <ActionEditor
      value={{
        actionType: 'class',
        className: 'example.Send',
        execution: 'replayable',
        mappings: [{ direction: 'input', target: 'key', source: 'orderId', dataType: 'String' }],
      }}
      onChange={vi.fn()}
    />
  )
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'designer.props.col.inputValueSource' }))
  expect(
    await screen.findByText('designer.props.common.inputFromLiteral', {
      selector: '.ant-select-item-option-content',
    })
  ).toBeInTheDocument()
  expect(
    screen.queryByText('designer.props.common.inputFromGeneratedRequest', {
      selector: '.ant-select-item-option-content',
    })
  ).not.toBeInTheDocument()
  expect(screen.getByRole('textbox', { name: 'designer.props.col.mappingReference' })).toHaveValue(
    'orderId'
  )
})

it('switches reconciliation back to the saved request field without allowing a literal', async () => {
  let saved: ReconcileActionDefinition
  function Editor() {
    const [action, setAction] = useState<ReconcileActionDefinition>({
      actionType: 'class',
      className: 'example.Query',
      inputs: [{ metadata: 'effectId', target: 'key', dataType: 'String' }],
    })
    saved = action
    return <ReconcileActionEditor value={action} onChange={setAction} />
  }
  renderWithAntd(<Editor />)
  const group = within(screen.getByRole('group', { name: 'designer.props.section.varParams 1' }))
  expect(group.getByText('designer.props.common.generatedRequestHelp')).toBeInTheDocument()
  await selectInputSource(group, 'designer.props.common.inputFromRequest')
  expect(saved!.inputs?.[0]).toMatchObject({ metadata: undefined, source: '' })
  fireEvent.change(group.getByRole('textbox', { name: 'designer.props.common.inputFromRequest' }), {
    target: { value: 'requestId' },
  })
  expect(saved!.inputs?.[0]).toMatchObject({ source: 'requestId', metadata: undefined })
  expect(group.getByText('designer.props.common.savedRequestFieldHelp')).toBeInTheDocument()
  fireEvent.mouseDown(group.getByRole('combobox', { name: 'designer.props.col.inputValueSource' }))
  expect(
    screen.queryByText('designer.props.common.inputFromLiteral', {
      selector: '.ant-select-item-option-content',
    })
  ).not.toBeInTheDocument()
})

it.each([
  {
    choice: 'inputFromRequest',
    expected: { source: 'requestId', metadata: undefined },
  },
  {
    choice: 'inputFromGeneratedRequest',
    expected: { source: undefined, metadata: 'effectId' },
  },
])(
  'repairs a pasted reconciliation literal only after choosing $choice',
  async ({ choice, expected }) => {
    const clipboard = parseClipboardData(
      JSON.stringify({
        modelType: 'TBBPM',
        timestamp: Date.now(),
        connections: [],
        messages: [],
        nodes: [
          {
            id: 'send',
            type: 'autoTask',
            position: { x: 0, y: 0 },
            properties: {
              action: {
                actionType: 'class',
                className: 'example.Send',
                execution: 'effect',
                effectPolicy: {
                  recovery: 'reconcile',
                  reconcileAction: {
                    actionType: 'class',
                    className: 'example.Query',
                    inputs: [
                      {
                        source: 'requestId',
                        value: 'unsupported literal',
                        target: 'key',
                        dataType: 'String',
                        unrelated: 'preserve',
                      },
                    ],
                  },
                },
              },
            },
          },
        ],
      })
    )
    const node = clipboard?.nodes[0]
    if (!node || !isTbbpmNode(node)) throw new Error('Expected a parsed TBBPM clipboard node')
    const initial = node.properties.action?.effectPolicy?.reconcileAction
    if (!initial) throw new Error('Expected the pasted reconciliation action')
    expect(initial.inputs?.[0]).toHaveProperty('value', 'unsupported literal')
    const onChange = vi.fn()
    let saved = initial
    function Editor() {
      const [action, setAction] = useState(initial!)
      saved = action
      return (
        <ReconcileActionEditor
          value={action}
          onChange={(next) => {
            onChange(next)
            setAction(next)
          }}
        />
      )
    }
    renderWithAntd(<Editor />)
    const group = within(screen.getByRole('group', { name: 'designer.props.section.varParams 1' }))
    expect(group.getByText('designer.props.common.invalidInputSource')).toBeInTheDocument()
    expect(onChange).not.toHaveBeenCalled()
    expect(saved.inputs?.[0]).toHaveProperty('value', 'unsupported literal')

    await selectInputSource(group, 'designer.props.common.' + choice)

    expect(onChange).toHaveBeenCalledTimes(1)
    expect(saved.inputs?.[0]).toMatchObject({ ...expected, unrelated: 'preserve' })
    expect(saved.inputs?.[0]).not.toHaveProperty('value')
    expect(group.queryByText('designer.props.common.invalidInputSource')).not.toBeInTheDocument()
  }
)

it.each([{ source: 'orderId' }, { value: 'literal' }])(
  'rejects Effect metadata combined with another input binding: %j',
  (conflict) => {
    const findings = mappingFindings({
      dialect: 'tbbpm',
      mappings: [
        {
          direction: 'input',
          target: 'key',
          dataType: 'java.lang.String',
          metadata: 'effectId',
          ...conflict,
        },
      ],
      processCall: false,
      singleOutput: true,
      outputDataTypeRequired: true,
      processVariableNames: new Set(),
    })
    expect(findings).toContainEqual({ code: 'mapping.inapplicableMetadata' })
  }
)

it('rejects metadata on a process-call input and on a Direct Action', () => {
  const mapping = {
    direction: 'input' as const,
    target: 'key',
    dataType: 'java.lang.String',
    metadata: 'effectId',
  }
  expect(
    mappingFindings({
      dialect: 'bpmn',
      mappings: [mapping],
      processCall: true,
      singleOutput: false,
      outputDataTypeRequired: false,
      processVariableNames: new Set(),
    })
  ).toContainEqual({ code: 'mapping.inapplicableMetadata' })
  expect(
    actionFindings({ actionType: 'class', className: 'example.Send', mappings: [mapping] })
  ).toContainEqual({
    code: 'effectPolicy.invalid',
    params: { message: 'Effect ID input requires execution="effect"' },
  })
})
