import { describe, expect, test } from 'vitest'

import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import type {
  BpmnConnection,
  BpmnNode,
  BpmnNodeType,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'

import { BpmnValidator } from '../BpmnValidator'
import { validateDesignerProcess } from '../designerProcessValidation'
import { validateProcessTopology, ValidationLevel } from '../ProcessTopologyValidator'

function node(id: string, type: BpmnNodeType, properties: Record<string, unknown> = {}): BpmnNode {
  return {
    id,
    type,
    name: id,
    position: { x: 0, y: 0 },
    properties,
  }
}

function codes(nodes: BpmnNode[], connections: BpmnConnection[]): string[] {
  return new BpmnValidator(nodes, connections).validateNodeRules().map((error) => error.code)
}

describe('BpmnValidator executable control-flow contract', () => {
  test.each(['', 'left_flow ', ' left_flow'])(
    'requires an exact default flow ID rather than %j',
    (value) => {
      const nodes = [
        node('s', 'bpmn:StartEvent'),
        node('g', 'bpmn:ExclusiveGateway', { default: value }),
        node('e', 'bpmn:EndEvent'),
      ]
      expect(
        codes(nodes, [
          { id: 'start', sourceId: 's', targetId: 'g' },
          { id: 'left_flow', sourceId: 'g', targetId: 'e' },
          { id: 'right_flow', sourceId: 'g', targetId: 'e', condition: 'enabled' },
        ])
      ).toContain('bpmn.gateway.invalidDefault')
    }
  )

  test.each(['', '   ', '\n'])(
    'rejects a blank condition %j even on a declared default flow',
    (condition) => {
      const nodes = [
        node('s', 'bpmn:StartEvent'),
        node('g', 'bpmn:InclusiveGateway', { default: 'left_flow' }),
        node('e', 'bpmn:EndEvent'),
      ]
      const errors = new BpmnValidator(nodes, [
        { id: 'start', sourceId: 's', targetId: 'g' },
        { id: 'left_flow', sourceId: 'g', targetId: 'e', condition },
        { id: 'right_flow', sourceId: 'g', targetId: 'e', condition: 'enabled' },
      ]).validateNodeRules()
      expect(errors).toEqual(
        expect.arrayContaining([
          expect.objectContaining({
            code: 'condition.blank',
            elementType: 'connection',
            elementId: 'left_flow',
          }),
          expect.objectContaining({
            code: 'bpmn.gateway.defaultHasCondition',
            elementType: 'node',
            elementId: 'g',
          }),
        ])
      )
    }
  )

  test('checks the execution identity in addition to NCName for BPMN nodes', () => {
    const root = node('s', 'bpmn:StartEvent')
    const end = node('e', 'bpmn:EndEvent')
    expect(codes([root, end], [{ id: 'x'.repeat(513), sourceId: 's', targetId: 'e' }])).toEqual([])
    for (const id of ['x'.repeat(513), 'x\u200C']) {
      expect(
        codes([root, node(id, 'bpmn:EndEvent')], [{ id: 'edge', sourceId: 's', targetId: id }])
      ).toContain('node.invalidIdentity')
    }
  })

  test('rejects properties that do not belong to the node type', () => {
    const gateway = node('route', 'bpmn:ParallelGateway', {
      invocationPolicy: { timeout: 'PT1S' },
    })

    expect(codes([gateway], [])).toContain('bpmn.node.inapplicableProperty')
  })

  test('rejects unsupported attributes that are not part of the executable node model', () => {
    expect(codes([node('start', 'bpmn:StartEvent', { isInterrupting: false })], [])).toContain(
      'bpmn.node.inapplicableProperty'
    )
  })

  test('requires explicit gateways for branches and conditions', () => {
    const nodes = [
      node('start', 'bpmn:StartEvent'),
      node('task', 'bpmn:ServiceTask', {
        action: { actionType: 'class', className: 'example.Action', method: 'run' },
      }),
      node('left', 'bpmn:EndEvent'),
      node('right', 'bpmn:EndEvent'),
    ]
    const connections = [
      { id: 'to_task', sourceId: 'start', targetId: 'task' },
      { id: 'left_flow', sourceId: 'task', targetId: 'left', condition: 'enabled' },
      { id: 'right_flow', sourceId: 'task', targetId: 'right' },
    ]

    expect(codes(nodes, connections)).toEqual(
      expect.arrayContaining([
        'bpmn.node.requiresExplicitGateway',
        'bpmn.node.conditionRequiresGateway',
      ])
    )
  })

  test('validates receive-task message identity separately from runtime event name', () => {
    const receive = node('receive', 'bpmn:ReceiveTask', {
      messageRef: 'paymentMessage',
    })
    const valid = new BpmnValidator(
      [receive],
      [],
      [],
      [{ id: 'paymentMessage', name: 'payment.received' }]
    ).validateNodeRules()
    const missing = new BpmnValidator([receive], [], [], []).validateNodeRules()
    const blankEvent = new BpmnValidator(
      [receive],
      [],
      [],
      [{ id: 'paymentMessage', name: ' ' }]
    ).validateNodeRules()

    expect(valid).toEqual([])
    expect(missing.map((error) => error.code)).toContain('bpmn.receiveTask.unknownMessageRef')
    expect(blankEvent.map((error) => error.code)).toContain('bpmn.message.missingName')
  })

  test.each([
    { label: 'zero-width joiner', name: 'order\u200Dpaid', valid: false },
    { label: 'soft hyphen', name: 'order\u00ADpaid', valid: false },
    { label: '513 ASCII code points', name: 'a'.repeat(513), valid: false },
    { label: '513 supplementary code points', name: '😀'.repeat(513), valid: false },
    { label: 'internal space', name: 'order paid', valid: true },
    { label: 'internal non-breaking space', name: 'order\u00A0paid', valid: true },
    { label: 'combining mark', name: 'cafe\u0301', valid: true },
    { label: '512 ASCII code points', name: 'a'.repeat(512), valid: true },
    { label: '512 supplementary code points', name: '😀'.repeat(512), valid: true },
  ])('checks referenced message event identity: $label', ({ name, valid }) => {
    const parsed = parseBpmnXml(`
      <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="urn:test">
        <message id="event" name="${name}"/>
        <process id="event_identity" isExecutable="true">
          <startEvent id="start"/>
          <receiveTask id="wait" messageRef="event"/>
          <endEvent id="end"/>
          <sequenceFlow id="enter" sourceRef="start" targetRef="wait"/>
          <sequenceFlow id="leave" sourceRef="wait" targetRef="end"/>
        </process>
      </definitions>`)

    expect(parsed.success, parsed.error?.message).toBe(true)
    if (!parsed.data) throw new Error('Expected parsed BPMN process')
    expect(parsed.data.messages?.[0].name).toBe(name)
    const result = validateDesignerProcess(parsed.data)
    expect(result.valid).toBe(valid)
    if (!valid) {
      expect(result.issues).toContainEqual(
        expect.objectContaining({
          code: 'bpmn.receiveTask.invalidEventName',
          nodeIds: ['wait'],
        })
      )
    }
  })

  test('does not apply runtime event constraints to unreferenced messages', () => {
    expect(
      new BpmnValidator(
        [],
        [],
        [],
        [{ id: 'unused', name: 'display\u200Dname'.repeat(64) }]
      ).validateNodeRules()
    ).toEqual([])
  })

  test('rejects BPMN message IDs that are duplicated or collide with executable elements', () => {
    const errors = new BpmnValidator(
      [node('sharedId', 'bpmn:StartEvent')],
      [],
      [],
      [
        { id: 'sharedId', name: 'first' },
        { id: 'sharedId', name: 'second' },
      ]
    ).validateNodeRules()

    expect(errors.map((error) => error.code)).toEqual(
      expect.arrayContaining(['bpmn.message.duplicateId', 'bpmn.message.idCollision'])
    )
  })

  test('accepts an exclusive split with conditioned branches and one unconditioned default', () => {
    const nodes = [
      node('start', 'bpmn:StartEvent'),
      node('split', 'bpmn:ExclusiveGateway', { default: 'fallback' }),
      node('left', 'bpmn:ServiceTask', {
        action: { actionType: 'class', className: 'example.Left', method: 'run' },
      }),
      node('right', 'bpmn:ServiceTask', {
        action: { actionType: 'class', className: 'example.Right', method: 'run' },
      }),
    ]
    const connections = [
      { id: 'to_split', sourceId: 'start', targetId: 'split' },
      { id: 'selected', sourceId: 'split', targetId: 'left', condition: 'enabled' },
      { id: 'fallback', sourceId: 'split', targetId: 'right' },
    ]

    expect(codes(nodes, connections).filter((code) => code.startsWith('bpmn.gateway.'))).toEqual([])
  })

  test.each(['bpmn:ExclusiveGateway', 'bpmn:InclusiveGateway'] as const)(
    'validates the explicit default on a %s join against its outgoing flow',
    (type) => {
      const join = node('join', type)
      const nodes = [
        node('start', 'bpmn:StartEvent'),
        node('split', type, { default: 'fallback' }),
        ...['left', 'right'].map((id) =>
          node(id, 'bpmn:ServiceTask', {
            action: { actionType: 'class', className: 'example.Action', method: 'run' },
          })
        ),
        join,
        node('end', 'bpmn:EndEvent'),
      ]
      const connections = [
        { id: 'entry', sourceId: 'start', targetId: 'split' },
        { id: 'selected', sourceId: 'split', targetId: 'left', condition: 'enabled' },
        { id: 'fallback', sourceId: 'split', targetId: 'right' },
        { id: 'leftJoin', sourceId: 'left', targetId: 'join' },
        { id: 'rightJoin', sourceId: 'right', targetId: 'join' },
        { id: 'joinExit', sourceId: 'join', targetId: 'end' },
      ]

      for (const defaultFlow of [undefined, 'joinExit']) {
        join.properties.default = defaultFlow
        expect(codes(nodes, connections)).toEqual([])
      }
      for (const defaultFlow of ['missing', 'leftJoin']) {
        join.properties.default = defaultFlow
        expect(codes(nodes, connections)).toEqual(['bpmn.gateway.invalidDefault'])
      }
    }
  )

  test('rejects an invalid default but allows repeated inclusive conditions', () => {
    const nodes = [
      node('start', 'bpmn:StartEvent'),
      node('split', 'bpmn:InclusiveGateway', { default: 'missing' }),
      node('left', 'bpmn:EndEvent'),
      node('right', 'bpmn:EndEvent'),
    ]
    const connections = [
      { id: 'to_split', sourceId: 'start', targetId: 'split' },
      { id: 'left_flow', sourceId: 'split', targetId: 'left', condition: 'enabled' },
      { id: 'right_flow', sourceId: 'split', targetId: 'right', condition: 'enabled' },
    ]

    const validationCodes = codes(nodes, connections)

    expect(validationCodes).toContain('bpmn.gateway.invalidDefault')
    expect(validationCodes).not.toContain('bpmn.gateway.duplicateCondition')
  })

  test('rejects mixed gateways, parallel conditions, and non-immediate flows', () => {
    const nodes = [
      node('one', 'bpmn:ServiceTask', {
        action: { actionType: 'class', className: 'example.One', method: 'run' },
      }),
      node('two', 'bpmn:ServiceTask', {
        action: { actionType: 'class', className: 'example.Two', method: 'run' },
      }),
      node('parallel', 'bpmn:ParallelGateway'),
      node('left', 'bpmn:EndEvent'),
      node('right', 'bpmn:EndEvent'),
    ]
    const connections = [
      { id: 'one_in', sourceId: 'one', targetId: 'parallel' },
      { id: 'two_in', sourceId: 'two', targetId: 'parallel' },
      {
        id: 'left_flow',
        sourceId: 'parallel',
        targetId: 'left',
        condition: 'enabled',
      },
      { id: 'right_flow', sourceId: 'parallel', targetId: 'right' },
    ]

    expect(codes(nodes, connections)).toEqual(
      expect.arrayContaining([
        'bpmn.gateway.invalidShape',
        'bpmn.gateway.parallelConditionUnsupported',
      ])
    )
  })

  test('treats multiple process boundaries as errors', () => {
    const flow = {
      id: 'test',
      code: 'test',
      name: 'test',
      type: 'BPMN',
      variables: [],
      connections: [],
      nodes: [
        node('start_one', 'bpmn:StartEvent'),
        node('start_two', 'bpmn:StartEvent'),
        node('end_one', 'bpmn:EndEvent'),
        node('end_two', 'bpmn:EndEvent'),
      ],
    } satisfies UnifiedProcessDefinition

    const result = validateProcessTopology(flow)

    expect(result.issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ type: 'multi-start', level: ValidationLevel.ERROR }),
        expect.objectContaining({ type: 'multi-end', level: ValidationLevel.ERROR }),
      ])
    )
  })

  test('validates each embedded subprocess as an independent graph container', () => {
    const nodes = [
      node('start', 'bpmn:StartEvent'),
      node('sub', 'bpmn:SubProcess'),
      node('end', 'bpmn:EndEvent'),
      { ...node('nestedStart', 'bpmn:StartEvent'), parentId: 'sub' },
      { ...node('nestedEnd', 'bpmn:EndEvent'), parentId: 'sub' },
    ]
    const connections = [
      { id: 'enter', sourceId: 'start', targetId: 'sub' },
      { id: 'leave', sourceId: 'sub', targetId: 'end' },
      { id: 'nested', sourceId: 'nestedStart', targetId: 'nestedEnd' },
    ]
    const flow = {
      id: 'nested',
      code: 'nested',
      name: 'nested',
      type: 'BPMN',
      nodes,
      connections,
    } satisfies UnifiedProcessDefinition

    expect(validateProcessTopology(flow).issues).toEqual([])
    expect(new BpmnValidator(nodes, connections).validateNodeRules()).toEqual([])
  })

  test.each([
    {
      name: 'a nested Wait',
      messages: '<bpmn:message id="message_order" name="order-received"/>',
      body: `
        <bpmn:startEvent id="nested_start"/>
        <bpmn:receiveTask id="nested_wait" messageRef="message_order"/>
        <bpmn:endEvent id="nested_end"/>
        <bpmn:sequenceFlow id="nested_to_wait" sourceRef="nested_start" targetRef="nested_wait"/>
        <bpmn:sequenceFlow id="nested_to_end" sourceRef="nested_wait" targetRef="nested_end"/>
      `,
    },
    {
      name: 'nested concurrent Waits',
      messages: `
        <bpmn:message id="message_left" name="left"/>
        <bpmn:message id="message_right" name="right"/>
      `,
      body: `
        <bpmn:startEvent id="nested_start"/>
        <bpmn:parallelGateway id="nested_fork"/>
        <bpmn:receiveTask id="left_wait" messageRef="message_left"/>
        <bpmn:receiveTask id="right_wait" messageRef="message_right"/>
        <bpmn:parallelGateway id="nested_join"/>
        <bpmn:endEvent id="nested_end"/>
        <bpmn:sequenceFlow id="nested_to_fork" sourceRef="nested_start" targetRef="nested_fork"/>
        <bpmn:sequenceFlow id="fork_to_left" sourceRef="nested_fork" targetRef="left_wait"/>
        <bpmn:sequenceFlow id="fork_to_right" sourceRef="nested_fork" targetRef="right_wait"/>
        <bpmn:sequenceFlow id="left_to_join" sourceRef="left_wait" targetRef="nested_join"/>
        <bpmn:sequenceFlow id="right_to_join" sourceRef="right_wait" targetRef="nested_join"/>
        <bpmn:sequenceFlow id="join_to_end" sourceRef="nested_join" targetRef="nested_end"/>
      `,
    },
  ])('accepts $name supported by Durable execution', ({ messages, body }) => {
    const parsed = parseBpmnXml(`
      <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                        targetNamespace="urn:compileflow:durable">
        ${messages}
        <bpmn:process id="durable_profile" isExecutable="true">
          <bpmn:startEvent id="start"/>
          <bpmn:subProcess id="subprocess">${body}</bpmn:subProcess>
          <bpmn:endEvent id="end"/>
          <bpmn:sequenceFlow id="to_subprocess" sourceRef="start" targetRef="subprocess"/>
          <bpmn:sequenceFlow id="to_end" sourceRef="subprocess" targetRef="end"/>
        </bpmn:process>
      </bpmn:definitions>
    `)

    expect(parsed.success).toBe(true)
    if (!parsed.success || !parsed.data) throw new Error('Expected a parsed BPMN process')
    expect(validateDesignerProcess(parsed.data).issues).toEqual([])
  })

  test('rejects subprocess boundary violations', () => {
    const nodes = [
      node('sub', 'bpmn:SubProcess'),
      { ...node('nestedStart', 'bpmn:StartEvent'), parentId: 'sub' },
      {
        ...node('receive', 'bpmn:ReceiveTask', { messageRef: 'message' }),
        parentId: 'sub',
      },
      node('end', 'bpmn:EndEvent'),
    ]
    const connections = [{ id: 'cross', sourceId: 'nestedStart', targetId: 'end' }]

    expect(codes(nodes, connections)).toContain('bpmn.subProcess.crossContainerTransition')
  })

  test('allows multiple called-process outputs but keeps action returns singular', () => {
    const outputMappings = [
      { dataType: 'java.lang.String', direction: 'output' as const, target: 'first' },
      { dataType: 'java.lang.String', direction: 'output' as const, target: 'second' },
    ]
    const call = node('call', 'bpmn:CallActivity', {
      calledElement: 'child',
      classpath: 'flows/child.bpmn',
      mappings: [
        { source: 'first', direction: 'output', target: 'first' },
        { source: 'second', direction: 'output', target: 'second' },
      ],
    })
    const action = node('action', 'bpmn:ServiceTask', {
      action: {
        actionType: 'class',
        className: 'example.Action',
        method: 'run',
        mappings: outputMappings,
      },
    })
    const variables = [
      { name: 'first', type: 'java.lang.String', inOutType: 'return' as const },
      { name: 'second', type: 'java.lang.String', inOutType: 'return' as const },
    ]

    const callCodes = new BpmnValidator([call], [], variables)
      .validateNodeRules()
      .map((error) => error.code)
    const actionCodes = new BpmnValidator([action], [], variables)
      .validateNodeRules()
      .map((error) => error.code)

    expect(callCodes).toEqual([])
    expect(actionCodes).toEqual(['bpmn.mapping.multipleOutputs'])
  })

  test('rejects multiple called-process outputs mapped to the same parent variable', () => {
    const call = node('call', 'bpmn:CallActivity', {
      calledElement: 'child',
      classpath: 'flows/child.bpmn',
      mappings: [
        {
          source: 'first',
          direction: 'output',
          target: 'result',
        },
        {
          source: 'second',
          direction: 'output',
          target: 'result',
        },
      ],
    })

    const result = new BpmnValidator(
      [call],
      [],
      [{ name: 'result', type: 'java.lang.String', inOutType: 'return' }]
    )
      .validateNodeRules()
      .map((error) => error.code)

    expect(result).toEqual(['bpmn.mapping.duplicateOutputTarget'])
  })

  test('rejects mapping defaults that generated invocations would ignore', () => {
    const action = node('action', 'bpmn:ServiceTask', {
      action: {
        actionType: 'class',
        className: 'example.Action',
        method: 'run',
        mappings: [
          {
            name: 'input',
            dataType: 'java.lang.String',
            direction: 'input',
            source: 'input',
            value: '',
          },
          {
            name: 'output',
            dataType: 'java.lang.String',
            direction: 'output',
            target: 'output',
            value: 'ignored',
          },
        ],
      },
    })

    const result = new BpmnValidator(
      [action],
      [],
      [
        { name: 'input', type: 'java.lang.String', inOutType: 'param' },
        { name: 'output', type: 'java.lang.String', inOutType: 'return' },
      ]
    )
      .validateNodeRules()
      .filter((error) => error.code === 'mapping.inapplicableValue')

    expect(result.map((error) => error.params?.reason)).toEqual(['source', 'output'])
  })

  test('validates loop references and lexical variable isolation before XML generation', () => {
    const loop = node('loop', 'bpmn:ServiceTask', {
      action: { actionType: 'class', className: 'example.Action', method: 'run' },
      loopCharacteristics: {
        type: 'multiInstance',
        itemType: 'java.lang.String',
        isSequential: true,
        collection: 'missing',
        item: 'items',
        index: 'index',
      },
    })
    const result = new BpmnValidator(
      [loop],
      [],
      [{ name: 'items', type: 'java.util.List<java.lang.String>', inOutType: 'param' }]
    )
      .validateNodeRules()
      .map((error) => error.code)

    expect(result).toEqual(
      expect.arrayContaining(['bpmn.loop.unknownCollection', 'bpmn.loop.variableShadowing'])
    )
  })

  test('resolves and protects enclosing multi-instance variables', () => {
    const outer = node('outer', 'bpmn:SubProcess', {
      loopCharacteristics: {
        type: 'multiInstance',
        isSequential: true,
        collection: 'items',
        item: 'outerItem',
        itemType: 'java.util.List',
        index: 'outerIndex',
      },
    })
    const inner = {
      ...node('inner', 'bpmn:ServiceTask', {
        action: { actionType: 'class', className: 'example.Action', method: 'run' },
        loopCharacteristics: {
          type: 'multiInstance',
          itemType: 'java.lang.String',
          isSequential: true,
          collection: 'outerItem',
          item: 'innerItem',
          index: 'outerIndex',
        },
      }),
      parentId: 'outer',
    }

    const result = new BpmnValidator(
      [outer, inner],
      [],
      [
        {
          name: 'items',
          type: 'java.util.List<java.util.List<java.lang.String>>',
          inOutType: 'param',
        },
      ]
    )
      .validateNodeRules()
      .filter((error) => error.elementId === 'inner')

    expect(result.map((error) => error.code)).not.toContain('bpmn.loop.unknownCollection')
    expect(result.map((error) => error.code)).toContain('bpmn.loop.variableShadowing')
  })

  test('validates parallel multi-instance output variables and element role', () => {
    const loop = node('loop', 'bpmn:ServiceTask', {
      action: { actionType: 'class', className: 'example.Action', method: 'run' },
      loopCharacteristics: {
        type: 'multiInstance',
        itemType: 'java.lang.String',
        isSequential: false,
        collection: 'items',
        item: 'item',
        target: 'missingResults',
        source: 'iterationResult',
      },
    })

    const result = new BpmnValidator(
      [loop],
      [],
      [
        { name: 'items', type: 'java.util.List<java.lang.String>', inOutType: 'param' },
        { name: 'iterationResult', type: 'java.lang.String', inOutType: 'return' },
      ]
    )
      .validateNodeRules()
      .map((error) => error.code)

    expect(result).toEqual(
      expect.arrayContaining(['bpmn.loop.unknownOutputReference', 'bpmn.loop.outputSourceNotInner'])
    )
  })

  test('accepts parallel multi-instance without output aggregation', () => {
    const loop = node('loop', 'bpmn:ServiceTask', {
      action: { actionType: 'class', className: 'example.Action', method: 'run' },
      loopCharacteristics: {
        type: 'multiInstance',
        itemType: 'java.lang.String',
        isSequential: false,
        collection: 'items',
        item: 'item',
      },
    })

    const result = new BpmnValidator(
      [loop],
      [],
      [{ name: 'items', type: 'java.util.List<java.lang.String>', inOutType: 'param' }]
    ).validateNodeRules()

    expect(result.map((error) => error.code)).not.toContain('bpmn.loop.invalid')
  })

  test('does not report an element-role error for an unknown output variable', () => {
    const loop = node('loop', 'bpmn:ServiceTask', {
      action: { actionType: 'class', className: 'example.Action', method: 'run' },
      loopCharacteristics: {
        type: 'multiInstance',
        itemType: 'java.lang.String',
        isSequential: false,
        collection: 'items',
        item: 'item',
        target: 'results',
        source: 'missingResult',
      },
    })

    const result = new BpmnValidator(
      [loop],
      [],
      [
        { name: 'items', type: 'java.util.List<java.lang.String>', inOutType: 'param' },
        { name: 'results', type: 'java.util.List<java.lang.String>', inOutType: 'return' },
      ]
    )
      .validateNodeRules()
      .map((error) => error.code)

    expect(result).toContain('bpmn.loop.unknownOutputReference')
    expect(result).not.toContain('bpmn.loop.outputSourceNotInner')
  })

  test('rejects direct state mutation in gateway and loop conditions', () => {
    const gateway = node('gateway', 'bpmn:ExclusiveGateway')
    const loop = node('loop', 'bpmn:ServiceTask', {
      action: { actionType: 'class', className: 'example.Action', method: 'run' },
      loopCharacteristics: {
        type: 'standard',
        testBefore: true,
        loopCondition: 'remaining-- > 0',
      },
    })
    const connections = [
      {
        id: 'mutating',
        sourceId: 'gateway',
        targetId: 'loop',
        condition: 'approved = true',
      },
    ]

    const result = new BpmnValidator([gateway, loop], connections)
      .validateNodeRules()
      .filter((error) => error.code === 'condition.directMutation')

    expect(result).toHaveLength(2)
    expect(result.map((error) => error.params?.operator)).toEqual(
      expect.arrayContaining(['=', '--'])
    )
  })

  test('validates InvocationPolicy values for explicit scripts', () => {
    const task = node('task', 'bpmn:ServiceTask', {
      action: {
        actionType: 'script',
        language: 'java',
        source: 'counter++;',
        invocationPolicy: { maxAttempts: 101 },
      },
    })

    expect(codes([task], [])).toEqual(expect.arrayContaining(['bpmn.invocationPolicy.invalid']))
  })

  test('accepts concurrent branches that converge directly at the single end event', () => {
    const flow = {
      id: 'direct-end',
      code: 'direct.end',
      name: 'Direct End',
      type: 'BPMN',
      variables: [],
      nodes: [
        node('start', 'bpmn:StartEvent'),
        node('fork', 'bpmn:ParallelGateway'),
        node('end', 'bpmn:EndEvent'),
      ],
      connections: [
        { id: 'enter', sourceId: 'start', targetId: 'fork' },
        { id: 'left', sourceId: 'fork', targetId: 'end' },
        { id: 'right', sourceId: 'fork', targetId: 'end' },
      ],
    } satisfies UnifiedProcessDefinition

    expect(validateProcessTopology(flow).issues).not.toEqual(
      expect.arrayContaining([expect.objectContaining({ type: 'deadlock' })])
    )
  })
})
