import { describe, expect, it, vi } from 'vitest'

import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import type { TbbpmNode, TbbpmNodeType } from '@/shared/processes/types/tbbpm'

import { createSimulationEngine, ExecutionState } from '../ProcessSimulationEngine'

function node(
  id: string,
  type: TbbpmNodeType,
  properties: TbbpmNode['properties'] = {}
): TbbpmNode {
  return {
    id,
    type,
    name: id,
    position: { x: 0, y: 0 },
    properties,
  }
}

function linearFlow(
  nodes = [node('start', 'start'), node('end', 'end')]
): UnifiedProcessDefinition {
  return {
    id: 'review-simulation',
    code: 'simulation.test',
    name: 'Review Simulation',
    type: 'TBBPM',
    nodes,
    connections: nodes.slice(1).map((target, index) => ({
      id: `edge-${index}`,
      sourceId: nodes[index].id,
      targetId: target.id,
    })),
  }
}

function bpmnScriptFlow(
  attributes: string,
  extensions = '',
  source = 'return 42;'
): UnifiedProcessDefinition {
  const parsed = parseBpmnXml(`<bpmn:definitions
    xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
    xmlns:cf="http://www.compileflow.org"
    targetNamespace="urn:compileflow:simulation">
    <bpmn:process id="script_preview" isExecutable="true">
      <bpmn:extensionElements>
        <cf:var name="amount" dataType="int" inOutType="param"/>
        <cf:var name="other" dataType="int" inOutType="param"/>
        <cf:var name="result" dataType="int" inOutType="return"/>
      </bpmn:extensionElements>
      <bpmn:startEvent id="start"/>
      <bpmn:scriptTask id="script" ${attributes}>
        <bpmn:extensionElements>${extensions}</bpmn:extensionElements>
        <bpmn:script>${source}</bpmn:script>
      </bpmn:scriptTask>
      <bpmn:endEvent id="end"/>
      <bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="script"/>
      <bpmn:sequenceFlow id="leave" sourceRef="script" targetRef="end"/>
    </bpmn:process>
  </bpmn:definitions>`)
  expect(parsed.success, parsed.error?.message).toBe(true)
  return parsed.data!
}

describe('ProcessSimulationEngine', () => {
  it('traces class methods and reports unsupported action types', async () => {
    const task = node('task', 'autoTask', {
      action: { actionType: 'class', className: 'example.Task', method: 'run' },
    })
    const flow = linearFlow([node('start', 'start'), task, node('end', 'end')])
    expect((await createSimulationEngine(flow).start()).state).toBe(ExecutionState.TRACED)

    Object.assign(task.properties.action!, { actionType: 'unknown' })
    const result = await createSimulationEngine(flow).start()
    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe('SIM_ERROR_SERVICE_ACTION_UNSUPPORTED:task')
  })

  it.each(['class', 'bean'] as const)(
    'never invents a successful %s Effect',
    async (actionType) => {
      const flow = linearFlow([
        node('start', 'start'),
        node('charge', 'autoTask', {
          action: {
            actionType,
            className: 'example.Charge',
            bean: 'chargeService',
            method: 'charge',
            execution: 'effect',
          },
        }),
        node('end', 'end'),
      ])
      const result = await createSimulationEngine(flow).start()
      expect(result.state).toBe(ExecutionState.ERROR)
      expect(result.error).toBe('SIM_ERROR_SERVICE_SEMANTICS_UNSUPPORTED:charge')
      expect(result.finalVariables.charge_result).toBeUndefined()
      expect(result.context.path).not.toContain('end')
    }
  )

  it.each([
    {
      mappings: [{ direction: 'output' as const, target: 'result', dataType: 'java.lang.String' }],
    },
    { invocationPolicy: { maxAttempts: 2 } },
  ])(
    'does not fabricate service task results for unsupported policy or mappings: %j',
    async (fields) => {
      const flow = linearFlow([
        node('start', 'start'),
        node('task', 'autoTask', {
          action: { actionType: 'bean', bean: 'service', method: 'run', ...fields },
        }),
        node('end', 'end'),
      ])
      const result = await createSimulationEngine(flow).start()
      expect(result.error).toBe('SIM_ERROR_SERVICE_SEMANTICS_UNSUPPORTED:task')
      expect(result.finalVariables.task_result).toBeUndefined()
      expect(result.context.path).not.toContain('end')
    }
  )

  it('rejects a parsed BPMN service Effect after a pause, without synthesizing a result', async () => {
    const parsed =
      parseBpmnXml(`<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
      xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:simulation">
      <bpmn:process id="effect_preview" isExecutable="true">
        <bpmn:startEvent id="start"/>
        <bpmn:serviceTask id="charge">
          <bpmn:extensionElements>
            <cf:action type="bean" bean="chargeService" method="charge" execution="effect">
              <cf:effectPolicy recovery="manual" maxAttempts="1"/>
            </cf:action>
          </bpmn:extensionElements>
        </bpmn:serviceTask>
        <bpmn:endEvent id="end"/>
        <bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="charge"/>
        <bpmn:sequenceFlow id="leave" sourceRef="charge" targetRef="end"/>
      </bpmn:process>
    </bpmn:definitions>`)
    expect(parsed.success, parsed.error?.message).toBe(true)
    const engine = createSimulationEngine(parsed.data!)
    engine.addBreakpoint('charge')
    expect((await engine.start()).state).toBe(ExecutionState.PAUSED)
    await expect(engine.continue()).rejects.toThrow(
      'SIM_ERROR_SERVICE_SEMANTICS_UNSUPPORTED:charge'
    )
    expect(engine.getState()).toBe(ExecutionState.ERROR)
    expect(engine.getContext().variables.has('charge_result')).toBe(false)
    expect(engine.getContext().path).not.toContain('end')
  })

  it.each([undefined, '', '  '])(
    'rejects ambiguous or explicitly blank default routing: %j',
    async (condition) => {
      const flow = linearFlow([
        node('start', 'start'),
        node('gateway', 'exclusive'),
        node('end', 'end'),
      ])
      flow.connections.push({ id: 'other', sourceId: 'gateway', targetId: 'end', condition })
      const result = await createSimulationEngine(flow).start()
      expect(result.error).toBe('SIM_ERROR_ROUTING_UNSUPPORTED:gateway')
      expect(result.context.path).not.toContain('end')
    }
  )

  it('rejects multiple root starts without choosing an arbitrary entry', async () => {
    const flow = linearFlow([node('start', 'start'), node('end', 'end'), node('other', 'start')])
    flow.connections.pop()
    const result = await createSimulationEngine(flow).start()
    expect(result.error).toBe('SIM_ERROR_MULTIPLE_STARTS')
    expect(result.context.path).toEqual([])
  })

  it.each([
    {
      name: 'multiple outgoing transitions',
      extra: { id: 'branch', sourceId: 'task', targetId: 'end' },
    },
    { name: 'conditional transition outside a gateway', condition: 'true' },
    {
      name: 'outgoing transition from end',
      extra: { id: 'after-end', sourceId: 'end', targetId: 'task' },
    },
  ])('rejects invalid routing: $name', async ({ extra, condition }) => {
    const flow = linearFlow([node('start', 'start'), node('task', 'autoTask'), node('end', 'end')])
    if (extra) flow.connections.push(extra)
    if (condition) flow.connections[1].condition = condition
    const result = await createSimulationEngine(flow).start()
    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe('SIM_ERROR_ROUTING_UNSUPPORTED:' + (extra?.sourceId ?? 'task'))
    expect(
      result.events.some((event) => event.connectionId === extra?.id && extra !== undefined)
    ).toBe(false)
    if (extra?.sourceId !== 'end') expect(result.finalVariables.task_result).toBeUndefined()
  })

  it.each(['stepNext', 'continue'] as const)(
    'does not complete while a breakpoint listener awaits %s',
    async (method) => {
      const engine = createSimulationEngine(linearFlow())
      engine.addBreakpoint('start')
      let resolve!: () => void
      const pending = new Promise<void>((res) => {
        resolve = res
      })
      const internals = engine as unknown as { executeNodeLogic: () => Promise<void> }
      vi.spyOn(internals, 'executeNodeLogic').mockImplementationOnce(() => pending)
      let resumed: Promise<void> | undefined
      engine.on((event) => {
        if (event.type === 'breakpoint-hit') resumed = engine[method]()
      })

      const result = await engine.start()
      const stateWhileAwaiting = engine.getState()
      const contextWhileAwaiting = engine.getContext()
      resolve()
      await resumed

      expect(result.state).toBe(ExecutionState.RUNNING)
      expect(stateWhileAwaiting).toBe(ExecutionState.RUNNING)
      expect(contextWhileAwaiting.endTime).toBeUndefined()
      expect(contextWhileAwaiting.path).toEqual(['start'])
      expect(engine.getState()).toBe(
        method === 'stepNext' ? ExecutionState.PAUSED : ExecutionState.COMPLETED
      )
    }
  )

  it.each(['stepNext', 'continue'] as const)(
    'isolates reset from an old awaited %s',
    async (method) => {
      const engine = createSimulationEngine({
        ...linearFlow(),
        variables: [{ name: 'run', type: 'String', inOutType: 'param' }],
      })
      engine.addBreakpoint('start')
      await engine.start({ run: 'old' })
      let resolve!: () => void
      const pending = new Promise<void>((res) => {
        resolve = res
      })
      const internals = engine as unknown as { executeNodeLogic: () => Promise<void> }
      vi.spyOn(internals, 'executeNodeLogic').mockImplementationOnce(() => pending)
      const oldResume = engine[method]()
      const rejected = expect(oldResume).rejects.toThrow('SIM_ERROR_RUN_SUPERSEDED')
      engine.reset()
      const current = await engine.start({ run: 'new' })
      resolve()
      await rejected
      expect(engine.getState()).toBe(ExecutionState.PAUSED)
      expect(engine.getContext()).toEqual(current.context)
      expect(engine.getEvents()).toEqual(current.events)
    }
  )

  it.each([
    { language: 'python' },
    { execution: 'effect' as const },
    { effectPolicy: { recovery: 'manual' as const } },
    { invocationPolicy: { maxAttempts: 2 } },
  ])('never simulates a provider or policy it cannot execute: %j', async (unsupported) => {
    const flow = linearFlow([
      node('start', 'start'),
      node('script', 'scriptTask', {
        action: {
          actionType: 'script',
          language: 'java',
          source: 'return 1;',
          mappings: [{ direction: 'output', target: 'result', dataType: 'int' }],
          ...unsupported,
        },
      }),
      node('end', 'end'),
    ])
    flow.variables = [{ name: 'result', type: 'int', inOutType: 'return', defaultValue: '7' }]
    const result = await createSimulationEngine(flow).start()
    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe('SIM_ERROR_SCRIPT_UNSUPPORTED:script')
    expect(result.finalVariables.result).toBe(7)
  })

  it.each([
    { name: 'provider language', attributes: 'scriptFormat="python"', extensions: '' },
    { name: 'missing language', attributes: '', extensions: '' },
    {
      name: 'Effect execution',
      attributes: 'scriptFormat="java" cf:execution="effect"',
      extensions: '<cf:effectPolicy recovery="manual" maxAttempts="1"/>',
    },
    {
      name: 'invocation policy',
      attributes: 'scriptFormat="java"',
      extensions: '<cf:invocationPolicy maxAttempts="2"/>',
    },
  ])('stops at BPMN $name', async ({ attributes, extensions }) => {
    const result = await createSimulationEngine(bpmnScriptFlow(attributes, extensions)).start()
    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe('SIM_ERROR_SCRIPT_UNSUPPORTED:script')
    expect(result.finalVariables.result).toBeNull()
    expect(result.context.path).not.toContain('end')
  })

  describe.each(['TBBPM', 'BPMN'])('%s mapped script preview', (model) => {
    function scriptFlow(language: string, source: string, mappings = '') {
      if (model === 'BPMN') {
        return bpmnScriptFlow(
          'scriptFormat="' + language + '"',
          mappings.replace(/</g, '<cf:'),
          source
        )
      }
      const parsed = parseTbbpmXml(`<bpm code="script_preview">
        <var name="amount" dataType="int" inOutType="param"/>
        <var name="other" dataType="int" inOutType="param"/>
        <var name="result" dataType="int" inOutType="return"/>
        <start id="start"><transition to="script"/></start>
        <scriptTask id="script"><action type="script" language="${language}">
          ${mappings}<code>${source}</code></action><transition to="end"/></scriptTask>
        <end id="end"/>
      </bpm>`)
      expect(parsed.success, parsed.error?.message).toBe(true)
      return parsed.data!
    }
    const output = '<output target="result" dataType="int"/>'
    const input = '<input target="quantity" source="(amount)" dataType="int"/>'
    const factor = '<input target="factor" value="2" dataType="int"/>'
    it.each([
      ['undeclared', null, 'INPUT'],
      ['temp', 7, 'INPUT'],
      ['result', null, 'INPUT'],
      ['other', 2147483648, 'TYPE'],
      ['other', '3.14', 'TYPE'],
    ] as const)('rejects illegal input %s=%j before the first step', async (name, value, code) => {
      const flow = scriptFlow('java', 'return 42;', output)
      flow.variables!.push({ name: 'temp', type: 'Integer', inOutType: 'inner' })
      const engine = createSimulationEngine(flow)
      engine.addBreakpoint('start')
      const result = await engine.start({ amount: 5, [name]: value })
      expect(result.error).toBe(`SIM_ERROR_VARIABLE_${code}:${name}`)
      expect(result.finalVariables).toEqual({})
      expect(result.context.path).toEqual([])
    })
    it('converts inputs once, preserves explicit null and writes a stepped result just once', async () => {
      const flow = scriptFlow('java', 'return quantity * factor;', input + factor + output)
      flow.variables!.find((v) => v.name === 'other')!.defaultValue = '9'
      const engine = createSimulationEngine(flow)
      engine.addBreakpoint('script')
      const paused = await engine.start({ amount: ' 21 ', other: null })
      expect(paused.finalVariables).toEqual({ amount: 21, other: null, result: null })
      await engine.stepNext()
      expect(engine.getContext().variables.get('result')).toBe(42)
      await engine.continue()
      expect(engine.getState()).toBe(ExecutionState.COMPLETED)
      expect(engine.getEvents().filter((e) => e.type === 'variable-change')).toHaveLength(1)
      expect(paused.finalVariables.result).toBeNull()
    })
    it.each(['java', 'qlexpress'])(
      'does not treat a %s assignment as a root write',
      async (language) => {
        const flow = scriptFlow(language, 'result = 42;')
        flow.variables!.find((v) => v.name === 'result')!.defaultValue = '0'
        const result = await createSimulationEngine(flow).start()
        expect(result.error).toBe('SIM_ERROR_SCRIPT_EXPRESSION:script')
        expect(result.finalVariables.result).toBe(0)
        expect(result.context.path).toEqual(['start', 'script'])
        expect(result.events.some((e) => e.type === 'variable-change')).toBe(false)
      }
    )
    it.each(['java', 'qlexpress'])('exposes only the mapped %s input names', async (language) => {
      const body = language === 'java' ? 'return amount;' : 'amount'
      const result = await createSimulationEngine(scriptFlow(language, body, input + output)).start(
        { amount: 21 }
      )
      expect(result.error).toBe('SIM_ERROR_SCRIPT_EXPRESSION:script')
      expect(result.finalVariables.result).toBeNull()
      expect(result.events.some((e) => e.type === 'variable-change')).toBe(false)
    })
    it.each([
      ['java', 'return 42;', output],
      ['java', 'return quantity * factor;', input + factor + output],
      ['qlexpress', 'quantity * factor', factor + input + output],
    ])('writes exactly the mapped result for %s %s', async (language, body, mappings) => {
      const result = await createSimulationEngine(scriptFlow(language, body, mappings)).start({
        amount: 21,
        other: 999,
      })
      expect(result.state).toBe(ExecutionState.COMPLETED)
      expect(result.finalVariables).toEqual({ amount: 21, other: 999, result: 42 })
      expect(result.events.filter((e) => e.type === 'variable-change')).toEqual([
        expect.objectContaining({ variableName: 'result', variableValue: 42 }),
      ])
    })
    it.each([
      ['java', 'return quantity;'],
      ['qlexpress', 'quantity'],
    ])('discards %s results without output', async (language, body) => {
      const flow = scriptFlow(language, body, input)
      flow.variables!.find((v) => v.name === 'result')!.defaultValue = '7'
      const result = await createSimulationEngine(flow).start({ amount: 21 })
      expect(result.state).toBe(ExecutionState.COMPLETED)
      expect(result.finalVariables.result).toBe(7)
      expect(result.events.some((e) => e.type === 'variable-change')).toBe(false)
    })
  })

  it.each(['resolve', 'reject'] as const)(
    'isolates reset and restart from an old awaited node: %s',
    async (outcome) => {
      const engine = createSimulationEngine({
        ...linearFlow(),
        variables: [{ name: 'generation', type: 'String', inOutType: 'param' }],
      })
      let resolve!: () => void
      let reject!: (error: Error) => void
      const pending = new Promise<void>((res, rej) => {
        resolve = res
        reject = rej
      })
      const internals = engine as unknown as { executeNodeLogic: () => Promise<void> }
      vi.spyOn(internals, 'executeNodeLogic').mockImplementationOnce(() => pending)
      const oldRun = engine.start({ generation: 'old' })
      await vi.waitFor(() => expect(internals.executeNodeLogic).toHaveBeenCalledOnce())
      engine.reset()
      engine.addBreakpoint('end')
      const newRun = await engine.start({ generation: 'new' })
      const newEvents = engine.getEvents()
      if (outcome === 'resolve') resolve()
      else reject(new Error('old node failed'))
      const oldResult = await oldRun
      expect(engine.getState()).toBe(ExecutionState.PAUSED)
      expect(engine.getContext()).toEqual(newRun.context)
      expect(engine.getEvents()).toEqual(newEvents)
      expect(oldResult.state).toBe(ExecutionState.ERROR)
      expect(oldResult.error).toBe('SIM_ERROR_RUN_SUPERSEDED')
      expect(oldResult.finalVariables.generation).toBe('old')
    }
  )

  it('stops immediately when an event listener resets traversal', async () => {
    const engine = createSimulationEngine(linearFlow())
    engine.on((event) => {
      if (event.type === 'node-enter') engine.reset()
    })
    const result = await engine.start()
    expect(engine.getState()).toBe(ExecutionState.READY)
    expect(engine.getContext().path).toEqual([])
    expect(engine.getEvents()).toEqual([])
    expect(result.error).toBe('SIM_ERROR_RUN_SUPERSEDED')
  })

  it('reports cycles as errors rather than completed simulations', async () => {
    const flow = linearFlow([node('start', 'start'), node('task', 'autoTask')])
    flow.connections.push({ id: 'cycle', sourceId: 'task', targetId: 'start' })
    const result = await createSimulationEngine(flow).start()
    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe('SIM_ERROR_CYCLE:start')
  })

  it('reports the traversal bound without pretending to reach the end', async () => {
    const flow = linearFlow([
      node('start', 'start'),
      ...Array.from({ length: 999 }, (_, index) => node(`task-${index}`, 'autoTask')),
      node('end', 'end'),
    ])
    const result = await createSimulationEngine(flow).start()
    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe('SIM_ERROR_STEP_LIMIT:end')
    expect(result.context.path).not.toContain('end')
  })

  it('detaches input, context, result and event snapshots from live state', async () => {
    const engine = createSimulationEngine({
      ...linearFlow(),
      variables: [{ name: 'nested', type: 'java.util.Map', inOutType: 'param' }],
    })
    engine.addBreakpoint('end')
    const input = { nested: { count: 1 } }
    const result = await engine.start(input)
    const context = engine.getContext()
    context.path.push('forged')
    context.variables.set('forged', true)
    ;(context.variables.get('nested') as { count: number }).count = 2
    input.nested.count = 3
    result.context.path.push('also-forged')
    result.context.variables.clear()
    ;(result.finalVariables.nested as { count: number }).count = 4
    engine.getEvents()[0].nodeId = 'forged'
    result.events[0].nodeId = 'also-forged'
    engine.getBreakpoints()[0].enabled = false
    expect(engine.getContext().variables.get('nested')).toEqual({ count: 1 })
    expect(engine.getContext().variables.has('forged')).toBe(false)
    expect(engine.getContext().path).toEqual(['start', 'end'])
    expect(engine.getEvents()[0].nodeId).toBe('start')
    expect(engine.getBreakpoints()[0].enabled).toBe(true)
  })

  it.each([
    'if (false) result = 1',
    'object.result = 1',
    'int result = 1',
    '',
    'result = 1; other = 2',
  ])('rejects Java outside one supported return statement: %s', async (source) => {
    const flow = linearFlow([
      node('start', 'start'),
      node('script', 'scriptTask', {
        action: { actionType: 'script', language: 'java', source },
      }),
      node('end', 'end'),
    ])
    const result = await createSimulationEngine(flow).start()
    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe('SIM_ERROR_SCRIPT_EXPRESSION:script')
    expect(result.context.path).not.toContain('end')
  })

  it('does not ignore invalid breakpoint conditions', async () => {
    const engine = createSimulationEngine(linearFlow())
    engine.addBreakpoint('end', '1 && true')
    const result = await engine.start()
    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe('SIM_ERROR_EXPRESSION_EVALUATION_FAILED:end')
  })

  it('routes using a mapped script output', async () => {
    const flow: UnifiedProcessDefinition = {
      id: 'safe-simulation',
      code: 'safe.simulation',
      name: 'Safe Simulation',
      type: 'TBBPM',
      variables: [
        { name: 'amount', type: 'int', inOutType: 'param' },
        { name: 'discount', type: 'double', inOutType: 'inner' },
      ],
      nodes: [
        node('start', 'start'),
        node('script', 'scriptTask', {
          action: {
            actionType: 'script',
            language: 'java',
            source: 'return cost * 0.1;',
            mappings: [
              { direction: 'input', source: 'amount', target: 'cost', dataType: 'int' },
              { direction: 'output', target: 'discount', dataType: 'double' },
            ],
          },
        }),
        node('exclusive', 'exclusive'),
        node('approved', 'end'),
        node('rejected', 'end'),
      ],
      connections: [
        { id: 'c1', sourceId: 'start', targetId: 'script' },
        { id: 'c2', sourceId: 'script', targetId: 'exclusive' },
        {
          id: 'c3',
          sourceId: 'exclusive',
          targetId: 'approved',
          condition: 'discount == 25',
        },
        { id: 'c4', sourceId: 'exclusive', targetId: 'rejected', condition: 'true' },
      ],
    }
    const engine = createSimulationEngine(flow)

    const result = await engine.start({ amount: 250 })

    expect(result.state).toBe(ExecutionState.COMPLETED)
    expect(result.finalVariables.discount).toBe(25)
    expect(result.context.path).toContain('approved')
    expect(result.context.path).not.toContain('rejected')
  })

  it('matches declaration order and evaluates an unguarded flow only as fallback', async () => {
    const flow: UnifiedProcessDefinition = {
      id: 'declaration-order-simulation',
      code: 'declaration-order.simulation',
      name: 'Declaration Order Simulation',
      type: 'TBBPM',
      variables: [{ name: 'amount', type: 'int', inOutType: 'param' }],
      nodes: [
        node('start', 'start'),
        node('exclusive', 'exclusive'),
        node('low', 'end'),
        node('fallback', 'end'),
        node('high', 'end'),
      ],
      connections: [
        { id: 'enter', sourceId: 'start', targetId: 'exclusive' },
        {
          id: 'low-flow',
          sourceId: 'exclusive',
          targetId: 'low',
          condition: 'amount > 0',
        },
        {
          id: 'fallback-flow',
          sourceId: 'exclusive',
          targetId: 'fallback',
        },
        {
          id: 'high-flow',
          sourceId: 'exclusive',
          targetId: 'high',
          condition: 'amount > 0',
        },
      ],
    }
    const engine = createSimulationEngine(flow)

    const result = await engine.start({ amount: 1 })

    expect(result.state).toBe(ExecutionState.COMPLETED)
    expect(result.context.path).toContain('low')
    expect(result.context.path).not.toContain('high')
    expect(result.context.path).not.toContain('fallback')
  })

  it('fails closed when a exclusive uses JavaScript-only or ambiguous Java equality', async () => {
    const flow: UnifiedProcessDefinition = {
      id: 'invalid-condition-simulation',
      code: 'invalid.condition.simulation',
      name: 'Invalid Condition Simulation',
      variables: [{ name: 'status', type: 'String', inOutType: 'param' }],
      type: 'TBBPM',
      nodes: [
        node('start', 'start'),
        node('exclusive', 'exclusive'),
        node('matched', 'end'),
        node('fallback', 'end'),
      ],
      connections: [
        { id: 'enter', sourceId: 'start', targetId: 'exclusive' },
        {
          id: 'invalid',
          sourceId: 'exclusive',
          targetId: 'matched',
          condition: 'status == "APPROVED"',
        },
        { id: 'fallback-flow', sourceId: 'exclusive', targetId: 'fallback' },
      ],
    }

    const result = await createSimulationEngine(flow).start({ status: 'APPROVED' })

    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe('SIM_ERROR_EXPRESSION_EVALUATION_FAILED:invalid')
    expect(result.context.path).not.toContain('matched')
    expect(result.context.path).not.toContain('fallback')
  })

  it('resumes the paused node without skipping task logic or gateway routing', async () => {
    const flow: UnifiedProcessDefinition = {
      id: 'breakpoint-simulation',
      code: 'breakpoint.simulation',
      name: 'Breakpoint Simulation',
      type: 'TBBPM',
      variables: [
        { name: 'amount', type: 'int', inOutType: 'param' },
        { name: 'discount', type: 'double', inOutType: 'inner' },
      ],
      nodes: [
        node('start', 'start'),
        node('script', 'scriptTask', {
          action: {
            actionType: 'script',
            language: 'java',
            source: 'return cost * 0.1;',
            mappings: [
              { direction: 'input', source: 'amount', target: 'cost', dataType: 'int' },
              { direction: 'output', target: 'discount', dataType: 'double' },
            ],
          },
        }),
        node('exclusive', 'exclusive'),
        node('approved', 'end'),
        node('rejected', 'end'),
      ],
      connections: [
        { id: 'enter', sourceId: 'start', targetId: 'script' },
        { id: 'route', sourceId: 'script', targetId: 'exclusive' },
        {
          id: 'approve',
          sourceId: 'exclusive',
          targetId: 'approved',
          condition: 'discount == 25',
        },
        { id: 'reject', sourceId: 'exclusive', targetId: 'rejected' },
      ],
    }
    const engine = createSimulationEngine(flow)
    engine.addBreakpoint('script')

    const paused = await engine.start({ amount: 250 })

    expect(paused.state).toBe(ExecutionState.PAUSED)
    expect(paused.finalVariables.discount).toBeNull()
    expect(paused.context.path).toEqual(['start', 'script'])
    expect(engine.getEvents().filter((event) => event.type === 'breakpoint-hit')).toHaveLength(1)

    await engine.stepNext()

    expect(engine.getState()).toBe(ExecutionState.PAUSED)
    expect(engine.getContext().variables.get('discount')).toBe(25)
    expect(engine.getContext().currentNodeId).toBe('exclusive')
    expect(engine.getContext().path).not.toContain('approved')

    await engine.continue()

    expect(engine.getState()).toBe(ExecutionState.COMPLETED)
    expect(engine.getContext().path).toContain('approved')
    expect(engine.getContext().path).not.toContain('rejected')
  })

  it('starts each completed run from an isolated context', async () => {
    const flow: UnifiedProcessDefinition = {
      id: 'restart-simulation',
      code: 'restart.simulation',
      name: 'Restart Simulation',
      variables: [
        { name: 'amount', type: 'int', inOutType: 'param' },
        { name: 'result', type: 'int', inOutType: 'return' },
      ],
      type: 'TBBPM',
      nodes: [
        node('start', 'start'),
        node('script', 'scriptTask', {
          action: {
            actionType: 'script',
            language: 'java',
            source: 'return amount;',
            mappings: [
              { direction: 'input', source: 'amount', target: 'amount', dataType: 'int' },
              { direction: 'output', target: 'result', dataType: 'int' },
            ],
          },
        }),
        node('end', 'end'),
      ],
      connections: [
        { id: 'enter', sourceId: 'start', targetId: 'script' },
        { id: 'leave', sourceId: 'script', targetId: 'end' },
      ],
    }
    const engine = createSimulationEngine(flow)

    const first = await engine.start({ amount: 1 })
    const second = await engine.start({ amount: 2 })

    expect(first.state).toBe(ExecutionState.COMPLETED)
    expect(second.state).toBe(ExecutionState.COMPLETED)
    expect(first.finalVariables).toEqual({ amount: 1, result: 1 })
    expect(second.finalVariables).toEqual({ amount: 2, result: 2 })
    expect(second.context.path).toEqual(['start', 'script', 'end'])
  })

  it('fails closed instead of pretending to execute concurrent branch semantics', async () => {
    const flow: UnifiedProcessDefinition = {
      id: 'parallel-simulation',
      code: 'parallel.simulation',
      name: 'Parallel Simulation',
      type: 'TBBPM',
      nodes: [
        node('start', 'start'),
        node('split', 'parallel'),
        node('left', 'end'),
        node('right', 'end'),
      ],
      connections: [
        { id: 'enter', sourceId: 'start', targetId: 'split' },
        { id: 'left-flow', sourceId: 'split', targetId: 'left' },
        { id: 'right-flow', sourceId: 'split', targetId: 'right' },
      ],
    }

    const result = await createSimulationEngine(flow).start()

    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe('SIM_ERROR_CONCURRENT_GATEWAY_UNSUPPORTED')
    expect(result.context.path).not.toContain('left')
    expect(result.context.path).not.toContain('right')
  })

  it('fails when an exclusive gateway has no matching branch or default', async () => {
    const flow: UnifiedProcessDefinition = {
      id: 'no-match-simulation',
      code: 'no.match.simulation',
      name: 'No Match Simulation',
      type: 'TBBPM',
      variables: [{ name: 'amount', type: 'int', inOutType: 'param' }],
      nodes: [node('start', 'start'), node('exclusive', 'exclusive'), node('end', 'end')],
      connections: [
        { id: 'enter', sourceId: 'start', targetId: 'exclusive' },
        {
          id: 'never',
          sourceId: 'exclusive',
          targetId: 'end',
          condition: 'amount > 100',
        },
      ],
    }

    const result = await createSimulationEngine(flow).start({ amount: 1 })

    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe('SIM_ERROR_NO_BRANCH_MATCHED:exclusive')
    expect(result.context.path).not.toContain('end')
  })

  it.each([
    ['waitTask', 'SIM_ERROR_TRIGGER_ENTRY_UNSUPPORTED:unsupported'],
    ['timerTask', 'SIM_ERROR_TIMER_UNSUPPORTED:unsupported'],
    ['while', 'SIM_ERROR_LOOP_UNSUPPORTED:unsupported'],
    ['foreach', 'SIM_ERROR_LOOP_UNSUPPORTED:unsupported'],
    ['subBpm', 'SIM_ERROR_EMBEDDED_PROCESS_UNSUPPORTED:unsupported'],
    ['bpmCall', 'SIM_ERROR_CALLED_PROCESS_UNSUPPORTED:unsupported'],
  ] as const)('fails closed for unsupported %s semantics', async (type, expectedError) => {
    const flow: UnifiedProcessDefinition = {
      id: `${type}-simulation`,
      code: `${type}.simulation`,
      name: `${type} Simulation`,
      type: 'TBBPM',
      nodes: [node('start', 'start'), node('unsupported', type), node('end', 'end')],
      connections: [
        { id: 'enter', sourceId: 'start', targetId: 'unsupported' },
        { id: 'leave', sourceId: 'unsupported', targetId: 'end' },
      ],
    }

    const result = await createSimulationEngine(flow).start()

    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toBe(expectedError)
    expect(result.context.path).not.toContain('end')
  })
})
