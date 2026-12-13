import { describe, expect, it } from 'vitest'

import { BpmnValidator } from '@/authoring/designer/validation/BpmnValidator'
import { TbbpmValidator } from '@/authoring/designer/validation/TbbpmValidator'

import type { ActionDefinition } from '../../types/action'
import { BPMN_NODE_TYPES } from '../../types/bpmnNodeTypes'
import type {
  BpmnNode,
  BpmnProcessDefinition,
  TbbpmProcessDefinition,
  UnifiedProcessDefinition,
} from '../../types/flowDefinition'
import { TBBPM_NODE_TYPES, type TbbpmNode } from '../../types/tbbpm'
import { generateBpmnXml, parseBpmnXml } from '../bpmnXmlCodec'
import { generateProcessXml } from '../flowXml'
import { generateTbbpmXml, parseTbbpmXml } from '../tbbpmXmlCodec'

function tbbpmNode(
  id: string,
  type: TbbpmNode['type'],
  properties: TbbpmNode['properties'] = {}
): TbbpmNode {
  return { id, type, position: { x: 0, y: 0 }, properties }
}

function bpmnNode(
  id: string,
  type: BpmnNode['type'],
  properties: BpmnNode['properties'] = {}
): BpmnNode {
  return { id, type, position: { x: 0, y: 0 }, properties }
}

function tbbpm(nodes: TbbpmNode[]): TbbpmProcessDefinition {
  return { id: 'local-draft', code: 'draft', name: 'Draft', type: 'TBBPM', nodes, connections: [] }
}

function bpmn(nodes: BpmnNode[]): BpmnProcessDefinition {
  return { id: 'local-draft', code: 'draft', name: 'Draft', type: 'BPMN', nodes, connections: [] }
}

function reopenTbbpm(flow: TbbpmProcessDefinition): TbbpmProcessDefinition {
  const parsed = parseTbbpmXml(generateProcessXml(flow))
  expect(parsed.success, parsed.error?.message).toBe(true)
  if (!parsed.data) throw new Error(parsed.error?.message || 'Expected TBBPM draft')
  return parsed.data
}

function reopenBpmn(flow: BpmnProcessDefinition): BpmnProcessDefinition {
  const parsed = parseBpmnXml(generateProcessXml(flow))
  expect(parsed.success, parsed.error?.message).toBe(true)
  if (!parsed.data) throw new Error(parsed.error?.message || 'Expected BPMN draft')
  return parsed.data
}

function reopen(flow: UnifiedProcessDefinition): UnifiedProcessDefinition {
  return flow.type === 'TBBPM' ? reopenTbbpm(flow) : reopenBpmn(flow)
}

function findings(flow: UnifiedProcessDefinition) {
  return flow.type === 'TBBPM'
    ? new TbbpmValidator(flow.nodes, flow.connections, flow.variables).validateNodeRules()
    : new BpmnValidator(
        flow.nodes,
        flow.connections,
        flow.variables,
        flow.messages
      ).validateNodeRules()
}

describe('unfinished XML drafts', () => {
  it.each(TBBPM_NODE_TYPES)('reopens an unconfigured TBBPM %s node', (type) => {
    const node = tbbpmNode('node', type)
    const nodes =
      type === 'break' || type === 'continue'
        ? [tbbpmNode('loop', 'while'), { ...node, parentId: 'loop' }]
        : [node]
    const reopened = reopenTbbpm(tbbpm(nodes))

    expect(reopened.nodes.find((candidate) => candidate.id === 'node')?.type).toBe(type)
    expect(
      reopened.nodes.find((candidate) => candidate.id === 'node')?.properties.action
    ).toBeUndefined()
  })

  it.each(BPMN_NODE_TYPES)('reopens an unconfigured BPMN %s node', (type) => {
    const reopened = reopenBpmn(bpmn([bpmnNode('node', type)]))

    expect(reopened.nodes[0].type).toBe(type)
    expect(reopened.nodes[0].properties.action).toBeUndefined()
  })

  it.each(['TBBPM', 'BPMN'] as const)(
    'preserves unfinished %s actions, mappings, and policy values with execution diagnostics',
    (type) => {
      const action: ActionDefinition = {
        actionType: 'class',
        className: '',
        method: 'execute',
        mappings: [
          {
            direction: 'input',
            source: ' ',
            target: '',
            dataType: ' java.lang.String ',
            value: '\t \r\n',
          },
        ],
        invocationPolicy: { timeout: ' ', maxAttempts: 101 },
      }
      const flow =
        type === 'TBBPM'
          ? tbbpm([tbbpmNode('task', 'autoTask', { action })])
          : bpmn([bpmnNode('task', 'bpmn:ServiceTask', { action })])
      const reopened = reopen(flow)
      const codes = findings(reopened).map((issue) => issue.code)

      expect(reopened.nodes[0].properties.action).toMatchObject(action)
      expect(codes).toContain('action.missingClass')
      expect(codes).toContain(`${type === 'TBBPM' ? 'tbbpm' : 'bpmn'}.mapping.incomplete`)
      expect(codes).toContain(
        type === 'TBBPM' ? 'invocationPolicy.invalid' : 'bpmn.invocationPolicy.invalid'
      )
    }
  )

  it.each(['TBBPM', 'BPMN'] as const)(
    'roundtrips safe %s policy integers outside executable bounds',
    (type) => {
      for (const value of [
        2_147_483_648,
        -2_147_483_649,
        Number.MAX_SAFE_INTEGER,
        Number.MIN_SAFE_INTEGER,
      ]) {
        const action: ActionDefinition = {
          actionType: 'class',
          className: 'com.example.Task',
          method: 'execute',
          execution: 'effect',
          invocationPolicy: { maxAttempts: value },
          effectPolicy: {
            recovery: 'reconcile',
            maxAttempts: value,
            maxReconcileAttempts: value,
            recoveryDelay: 'PT1S',
            reconcileAction: {
              actionType: 'class',
              className: 'com.example.Query',
              method: 'execute',
            },
          },
        }
        const flow =
          type === 'TBBPM'
            ? tbbpm([tbbpmNode('task', 'autoTask', { action })])
            : bpmn([bpmnNode('task', 'bpmn:ServiceTask', { action })])
        const reopened = reopen(flow)

        expect(reopened.nodes[0].properties.action).toMatchObject(action)
        expect(findings(reopened).map((issue) => issue.code)).toEqual(
          expect.arrayContaining([
            type === 'TBBPM' ? 'invocationPolicy.invalid' : 'bpmn.invocationPolicy.invalid',
            'effectPolicy.invalid',
          ])
        )
      }
    }
  )

  it.each(['TBBPM', 'BPMN'] as const)(
    'rejects unsafe %s policy integers during formal draft serialization',
    (type) => {
      for (const value of [Number.MAX_SAFE_INTEGER + 1, Number.MIN_SAFE_INTEGER - 1]) {
        const policies: Partial<ActionDefinition>[] = [
          { invocationPolicy: { maxAttempts: value } },
          { execution: 'effect', effectPolicy: { maxAttempts: value } },
          { execution: 'effect', effectPolicy: { maxReconcileAttempts: value } },
        ]
        for (const policy of policies) {
          const action: ActionDefinition = {
            actionType: 'class',
            className: 'com.example.Task',
            method: 'execute',
            ...policy,
          }
          const flow =
            type === 'TBBPM'
              ? tbbpm([tbbpmNode('task', 'autoTask', { action })])
              : bpmn([bpmnNode('task', 'bpmn:ServiceTask', { action })])

          expect(() => generateProcessXml(flow)).toThrow(/safe integer/)
        }
      }
    }
  )

  it.each(['TBBPM', 'BPMN'] as const)(
    'preserves %s script whitespace and unfinished reconciliation inputs',
    (type) => {
      const source = '\r\n\t  '
      const effectPolicy: NonNullable<ActionDefinition['effectPolicy']> = {
        recovery: 'reconcile',
        maxAttempts: 2,
        maxReconcileAttempts: 2,
        recoveryDelay: 'PT1S',
        reconcileAction: {
          actionType: 'bean',
          bean: '',
          className: '',
          method: '',
          inputs: [{ source: ' ', target: '', dataType: '' }],
        },
      }
      const flow =
        type === 'TBBPM'
          ? tbbpm([
              tbbpmNode('script', 'scriptTask', {
                action: {
                  actionType: 'script',
                  language: '',
                  source,
                  execution: 'effect',
                  effectPolicy,
                },
              }),
            ])
          : bpmn([
              bpmnNode('script', 'bpmn:ScriptTask', {
                scriptFormat: '',
                script: source,
                execution: 'effect',
                effectPolicy,
              }),
            ])
      const reopened = reopen(flow)
      if (reopened.type === 'TBBPM') {
        expect(reopened.nodes[0].properties.action?.source).toBe(source)
        expect(reopened.nodes[0].properties.action?.effectPolicy).toMatchObject(effectPolicy)
      } else {
        expect(reopened.nodes[0].properties.script).toBe(source)
        expect(reopened.nodes[0].properties.effectPolicy).toMatchObject(effectPolicy)
      }
      expect(findings(reopened).map((issue) => issue.code)).toContain('effectPolicy.invalid')
    }
  )

  it('preserves unfinished TBBPM waits, conflicting targets, and loop fields', () => {
    const flow = tbbpm([
      tbbpmNode('wait', 'waitTask', {
        event: '',
        timeout: 'PT1S',
        deadlineAt: '2026-11-09T00:00:00Z',
        outcomeVariable: ' ',
      }),
      tbbpmNode('timer', 'timerTask', { duration: 'PT1S', durationExpression: 'delay' }),
      tbbpmNode('call', 'bpmCall', { code: 'child', classpath: 'child.bpm', version: 'v1' }),
      tbbpmNode('while', 'while', { condition: ' ', index: '', maxIterations: 0 }),
      tbbpmNode('each', 'foreach', {
        collection: '',
        item: '',
        index: '',
        itemType: '',
        output: { target: '', source: '' },
      }),
    ])
    const reopened = reopenTbbpm(flow)
    const issues = findings(reopened)

    flow.nodes.forEach((node) => {
      expect(
        reopened.nodes.find((candidate) => candidate.id === node.id)?.properties
      ).toMatchObject(node.properties)
      expect(issues).toContainEqual(
        expect.objectContaining({
          elementId: node.id,
          severity: 'error',
          category: 'property',
        })
      )
    })
    expect(issues.map((issue) => issue.code)).toEqual(
      expect.arrayContaining([
        'wait.event.invalid',
        'wait.deadline.invalid',
        'wait.outcome.invalid',
        'loop.invalidMaxIterations',
      ])
    )
  })

  it('preserves unresolved BPMN messages, conflicting calls, and unfinished loops', () => {
    const flow = bpmn([
      bpmnNode('receive', 'bpmn:ReceiveTask', { messageRef: 'not-selected' }),
      bpmnNode('call', 'bpmn:CallActivity', {
        calledElement: 'child',
        classpath: 'child.bpmn',
        version: 'v1',
      }),
      bpmnNode('standard', 'bpmn:ServiceTask', {
        loopCharacteristics: { type: 'standard', loopCondition: '', loopMaximum: 0 },
      }),
      bpmnNode('multi', 'bpmn:ServiceTask', {
        loopCharacteristics: {
          type: 'multiInstance',
          isSequential: false,
          collection: '',
          item: '',
          index: '',
          target: '',
          source: '',
        },
      }),
    ])
    const reopened = reopenBpmn(flow)
    const issues = findings(reopened)

    flow.nodes.forEach((node) => {
      expect(
        reopened.nodes.find((candidate) => candidate.id === node.id)?.properties
      ).toMatchObject(node.properties)
      expect(issues).toContainEqual(
        expect.objectContaining({
          elementId: node.id,
          severity: 'error',
          category: 'property',
        })
      )
    })
    expect(issues.map((issue) => issue.code)).toContain('bpmn.receiveTask.unknownMessageRef')
    expect(issues.filter((issue) => issue.code === 'bpmn.loop.invalid')).toHaveLength(2)
  })

  it('reports missing loop fields without inventing collisions between empty names', () => {
    const flow = tbbpm([
      tbbpmNode('each', 'foreach', {
        collection: '',
        item: '',
        index: '',
        itemType: '',
        output: { target: '', source: '' },
      }),
    ])
    const codes = findings(reopenTbbpm(flow)).map((issue) => issue.code)

    expect(codes).toEqual(
      expect.arrayContaining([
        'loop.missingCollection',
        'loop.missingItem',
        'loop.invalidLocalVariable',
        'loop.unknownOutputReference',
      ])
    )
    expect(codes).not.toContain('loop.itemIndexCollision')
    expect(codes).not.toContain('loop.outputReferenceCollision')

    flow.nodes[0].properties.item = 'entry'
    flow.nodes[0].properties.index = 'entry'
    flow.nodes[0].properties.output = { target: 'result', source: 'result' }
    const collisions = findings(reopenTbbpm(flow)).map((issue) => issue.code)
    expect(collisions).toContain('loop.itemIndexCollision')
    expect(collisions).toContain('loop.outputReferenceCollision')
  })

  it.each(['TBBPM', 'BPMN'] as const)(
    'preserves empty %s labels, documentation, variable defaults, and condition whitespace',
    (type) => {
      const flow =
        type === 'TBBPM'
          ? tbbpm([tbbpmNode('route', 'exclusive'), tbbpmNode('end', 'end')])
          : bpmn([bpmnNode('route', 'bpmn:ExclusiveGateway'), bpmnNode('end', 'bpmn:EndEvent')])
      flow.name = ''
      flow.description = ''
      flow.nodes[0].name = ''
      flow.nodes[0].documentation = ''
      flow.variables = [
        {
          name: 'value',
          type: 'java.lang.String',
          inOutType: 'param',
          defaultValue: '\t \r\n',
          description: '',
        },
      ]
      flow.connections = [
        {
          id: 'flow',
          sourceId: 'route',
          targetId: 'end',
          name: '',
          condition: '  value != null \t ',
        },
      ]
      const reopened = reopen(flow)

      expect(reopened.name).toBe('')
      expect(reopened.description).toBe('')
      expect(reopened.nodes[0].name).toBe('')
      expect(reopened.nodes[0].documentation).toBe('')
      expect(reopened.variables).toEqual(flow.variables)
      expect(reopened.connections[0].name).toBe('')
      expect(reopened.connections[0].condition).toBe('  value != null \t ')
    }
  )

  it.each(['TBBPM', 'BPMN'] as const)('requires an explicit %s process code', (type) => {
    const flow = type === 'TBBPM' ? tbbpm([]) : bpmn([])
    flow.code = ''

    expect(() => generateProcessXml(flow)).toThrow()
  })

  it.each(['TBBPM', 'BPMN'] as const)(
    'rejects unrepresentable %s structure and XML text',
    (type) => {
      const flow =
        type === 'TBBPM'
          ? tbbpm([tbbpmNode('node', 'autoTask'), tbbpmNode('node', 'autoTask')])
          : bpmn([bpmnNode('node', 'bpmn:ServiceTask'), bpmnNode('node', 'bpmn:ServiceTask')])
      expect(() => generateProcessXml(flow)).toThrow()

      flow.nodes.pop()
      flow.nodes[0].parentId = 'missing-container'
      expect(() => generateProcessXml(flow)).toThrow()

      delete flow.nodes[0].parentId
      flow.nodes[0].name = 'invalid\u0000name'
      expect(() => generateProcessXml(flow)).toThrow()
    }
  )

  it.each(['TBBPM', 'BPMN'] as const)(
    'rejects unknown %s node and action fields instead of dropping them',
    (type) => {
      const flow =
        type === 'TBBPM'
          ? tbbpm([tbbpmNode('node', 'autoTask')])
          : bpmn([bpmnNode('node', 'bpmn:ServiceTask')])
      Object.assign(flow.nodes[0].properties, { unexpected: 'value' })
      expect(() => generateProcessXml(flow)).toThrow()

      flow.nodes[0].properties = {
        action: {
          actionType: 'class',
          className: 'com.example.Task',
          unexpected: 'value',
        } as ActionDefinition,
      }
      expect(() => generateProcessXml(flow)).toThrow()
    }
  )

  it.each(['TBBPM', 'BPMN'] as const)(
    'uses the declared %s integer and decimal value types',
    (type) => {
      const policyXml = (attributes: string) =>
        type === 'TBBPM'
          ? `<bpm code="draft">
          <autoTask id="task">
            <action type="class" class="com.example.Task">
              <invocationPolicy ${attributes}/>
            </action>
          </autoTask>
        </bpm>`
          : `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                          xmlns:cf="http://www.compileflow.org" targetNamespace="urn:test">
          <bpmn:process id="draft" isExecutable="true">
            <bpmn:serviceTask id="task">
              <bpmn:extensionElements>
                <cf:action type="class" class="com.example.Task">
                  <cf:invocationPolicy ${attributes}/>
                </cf:action>
              </bpmn:extensionElements>
            </bpmn:serviceTask>
          </bpmn:process>
        </bpmn:definitions>`
      const parsePolicy = (attributes: string) =>
        type === 'TBBPM'
          ? parseTbbpmXml(policyXml(attributes))
          : parseBpmnXml(policyXml(attributes))

      for (const value of ['', ' ', '0x10', '1e1', '10.0', ' 10 ']) {
        const parsed = parsePolicy(`maxAttempts="${value}"`)
        expect(parsed.success, `maxAttempts=${JSON.stringify(value)}`).toBe(false)
      }
      for (const value of ['', ' ', '0x10', ' 1e1', '1e1 ', 'NaN', 'Infinity', '1e309']) {
        const parsed = parsePolicy(`backoffMultiplier="${value}"`)
        expect(parsed.success, `backoffMultiplier=${JSON.stringify(value)}`).toBe(false)
      }
      for (const [value, maxAttempts] of [
        ['+0010', 10],
        ['0', 0],
        ['101', 101],
      ] as const) {
        const parsed = parsePolicy(`maxAttempts="${value}" backoffMultiplier="1e1"`)
        expect(parsed.success, parsed.error?.message).toBe(true)
        expect(parsed.data?.nodes[0].properties.action?.invocationPolicy).toMatchObject({
          maxAttempts,
          backoffMultiplier: 10,
        })
        const generated =
          parsed.data!.type === 'TBBPM'
            ? generateTbbpmXml(parsed.data!)
            : generateBpmnXml(parsed.data!)
        expect(generated).toContain(`maxAttempts="${maxAttempts}"`)
        expect(generated).toContain('backoffMultiplier="10"')
      }
    }
  )
})
