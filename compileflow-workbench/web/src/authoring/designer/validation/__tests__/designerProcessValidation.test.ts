import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'

import { createInstance } from 'i18next'
import { describe, expect, test } from 'vitest'

import enAuthoring from '@/shared/i18n/en/authoring'
import zhAuthoring from '@/shared/i18n/zh/authoring'
import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateTbbpmXml, parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type {
  ProcessVariable,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { validateDesignerProcess } from '../designerProcessValidation'
import { translateValidationIssue } from '../topologyValidationI18n'

const { authoringCases } = JSON.parse(
  readFileSync(
    resolve(process.cwd(), '../../docs/specs/fixtures/engine-workbench-protocol-golden-v1.json'),
    'utf8'
  )
).tbbpm as { authoringCases: Array<{ name: string; xml: string; valid: boolean }> }

test.each(authoringCases)('shares Engine preflight behavior for $name', ({ xml, valid }) => {
  const draft = parsedTbbpm(xml)
  expect(validateDesignerProcess(draft).valid).toBe(valid)
  const roundTrip = parsedTbbpm(generateTbbpmXml(draft))
  expect(validateDesignerProcess(roundTrip).valid).toBe(valid)
})

function flow(variables: ProcessVariable[]): UnifiedProcessDefinition {
  const nodes: TbbpmNode[] = [
    {
      id: 'start',
      type: 'start',
      position: { x: 0, y: 0 },
      properties: {},
    },
    {
      id: 'end',
      type: 'end',
      position: { x: 100, y: 0 },
      properties: {},
    },
  ]

  return {
    id: 'variable-contract',
    code: 'variable-contract',
    name: 'Variable contract',
    type: 'TBBPM',
    nodes,
    connections: [{ id: 'to-end', sourceId: 'start', targetId: 'end' }],
    variables,
  }
}

function parsedTbbpm(xml: string) {
  const parsed = parseTbbpmXml(xml)
  expect(parsed.success).toBe(true)
  if (!parsed.success || !parsed.data) throw new Error('Expected a parsed TBBPM process')
  return parsed.data
}

function expectValidTbbpmRoundTrip(xml: string) {
  const definition = parsedTbbpm(xml)
  const authoredConnections = structuredClone(definition.connections)
  expect(validateDesignerProcess(definition).issues).toEqual([])
  expect(definition.connections).toEqual(authoredConnections)
  const reparsed = parsedTbbpm(generateTbbpmXml(definition))
  expect(validateDesignerProcess(reparsed).issues).toEqual([])
  expect(reparsed.connections.map(({ sourceId, targetId }) => [sourceId, targetId])).toEqual(
    authoredConnections.map(({ sourceId, targetId }) => [sourceId, targetId])
  )
  return definition
}

function abruptLoopXml(
  loop: 'while' | 'foreach',
  abrupt: 'break' | 'continue',
  nestedSubprocess = false
): string {
  const attributes =
    loop === 'while'
      ? 'condition="true" maxIterations="100"'
      : 'collection="items" item="item" itemType="java.lang.String"'
  const body = `
    <start id="bodyStart"><transition to="stop"/></start>
    <${abrupt} id="stop"/>
    <end id="bodyEnd"/>
  `
  return `
    <bpm code="abrupt.loop">
      <var name="items" dataType="java.util.List" inOutType="param"/>
      <start id="start"><transition to="loop"/></start>
      <${loop} id="loop" ${attributes}>
        <transition to="end"/>
        ${
          nestedSubprocess
            ? `<start id="loopStart"><transition to="sub"/></start>
               <subBpm id="sub"><transition to="loopEnd"/>${body}</subBpm>
               <end id="loopEnd"/>`
            : body
        }
      </${loop}>
      <end id="end"/>
    </bpm>
  `
}

describe('designer target-neutral scope validation', () => {
  test('accepts concurrent Waits inside a loop and retains only authored transitions', () => {
    expectValidTbbpmRoundTrip(`
      <bpm code="parallel.loop">
        <start id="start"><transition to="loop"/></start>
        <while id="loop" condition="true" maxIterations="100">
          <transition to="end"/>
          <start id="loopStart"><transition to="fork"/></start>
          <parallel id="fork">
            <transition to="leftWait"/><transition to="rightWait"/>
          </parallel>
          <waitTask id="leftWait" event="left"><transition to="join"/></waitTask>
          <waitTask id="rightWait" event="right"><transition to="join"/></waitTask>
          <parallel id="join"><transition to="stop"/></parallel>
          <break id="stop"/>
          <end id="loopEnd"/>
        </while>
        <end id="end"/>
      </bpm>
    `)
  })

  test.each([
    ['while', 'break'],
    ['while', 'continue'],
    ['foreach', 'break'],
    ['foreach', 'continue'],
  ] as const)('accepts %s completion through a terminal %s', (loop, abrupt) => {
    expectValidTbbpmRoundTrip(abruptLoopXml(loop, abrupt))
  })

  test('accepts an outer-loop break from an embedded subprocess', () => {
    expectValidTbbpmRoundTrip(abruptLoopXml('while', 'break', true))
  })

  test('keeps a disconnected structural end invalid when no abrupt exit reaches it', () => {
    const definition = parsedTbbpm(
      abruptLoopXml('while', 'break').replace('<break id="stop"/>', '<waitTask id="stop"/>')
    )
    expect(validateDesignerProcess(definition).issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ type: 'unreachable', nodeIds: ['bodyEnd'] }),
        expect.objectContaining({ code: 'end.mustHaveIncoming', nodeIds: ['bodyEnd'] }),
      ])
    )
  })

  test('keeps ordinary unreachable nodes invalid beside a valid abrupt exit', () => {
    const definition = parsedTbbpm(
      abruptLoopXml('while', 'break').replace(
        '<end id="bodyEnd"/>',
        '<waitTask id="orphan"><transition to="bodyEnd"/></waitTask><end id="bodyEnd"/>'
      )
    )
    expect(validateDesignerProcess(definition).issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          type: 'unreachable',
          nodeIds: expect.arrayContaining(['orphan']),
        }),
      ])
    )
  })

  test('does not give a top-level end an implicit predecessor', () => {
    const definition = parsedTbbpm(`
      <bpm code="invalid.root">
        <start id="start"><transition to="stop"/></start>
        <break id="stop"/>
        <end id="end"/>
      </bpm>
    `)
    expect(validateDesignerProcess(definition).issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ type: 'unreachable', nodeIds: ['end'] }),
        expect.objectContaining({ code: 'end.mustHaveIncoming', nodeIds: ['end'] }),
        expect.objectContaining({ code: 'loop.rootOnlyChildType', nodeIds: ['stop'] }),
      ])
    )
  })

  test('rejects a subprocess break without an enclosing loop', () => {
    const definition = parsedTbbpm(`
      <bpm code="invalid.subprocess">
        <start id="start"><transition to="sub"/></start>
        <subBpm id="sub">
          <transition to="end"/>
          <start id="bodyStart"><transition to="stop"/></start>
          <break id="stop"/>
          <end id="bodyEnd"/>
        </subBpm>
        <end id="end"/>
      </bpm>
    `)
    expect(validateDesignerProcess(definition).issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ code: 'loop.rootOnlyChildType', nodeIds: ['stop'] }),
      ])
    )
  })

  test('does not infer an end edge for a conditional break with an authored fallback', () => {
    const definition = parsedTbbpm(
      abruptLoopXml('while', 'break').replace(
        '<break id="stop"/>',
        '<break id="stop" condition="false"><transition to="fallback"/></break>' +
          '<waitTask id="fallback"/>'
      )
    )
    expect(validateDesignerProcess(definition).issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ type: 'unreachable', nodeIds: ['bodyEnd'] }),
        expect.objectContaining({ code: 'end.mustHaveIncoming', nodeIds: ['bodyEnd'] }),
      ])
    )
  })

  test('keeps authored cross-container transitions invalid', () => {
    const definition = parsedTbbpm(abruptLoopXml('while', 'break'))
    definition.connections.push({ id: 'cross', sourceId: 'stop', targetId: 'end' })
    expect(validateDesignerProcess(definition).issues).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ code: 'container.crossBoundaryTransition' }),
      ])
    )
  })
})

describe('designer process-variable validation', () => {
  test.each(['rename', 'delete'])(
    'reports dangling output references after variable %s without rewriting source text',
    (operation) => {
      const definition = flow([{ name: 'result', type: 'java.lang.String', inOutType: 'return' }])
      if (definition.type !== 'TBBPM') throw new Error('Expected TBBPM fixture')
      definition.nodes.push({
        id: 'task',
        type: 'autoTask',
        position: { x: 0, y: 0 },
        properties: {
          action: {
            actionType: 'class',
            className: 'example.Service',
            method: 'run',
            mappings: [{ direction: 'output', target: 'result', dataType: 'java.lang.String' }],
          },
        },
      })
      definition.variables =
        operation === 'rename'
          ? [{ name: 'renamed', type: 'java.lang.String', inOutType: 'return' }]
          : []
      expect(validateDesignerProcess(definition).issues).toEqual(
        expect.arrayContaining([
          expect.objectContaining({ code: 'tbbpm.mapping.unknownOutputTarget', nodeIds: ['task'] }),
        ])
      )
      expect(definition.nodes[2].properties.action?.mappings?.[0].target).toBe('result')
    }
  )
  test('connection issues identify actual canvas edges', () => {
    const definition = flow([])
    definition.connections = [{ id: 'real-edge', sourceId: 'start', targetId: 'start' }]
    const issues = validateDesignerProcess(definition).issues.filter(
      (issue) => issue.type === 'property' && issue.code.endsWith('conn.selfLoop')
    )
    expect(issues).toHaveLength(1)
    expect(issues[0].connectionIds).toEqual(['real-edge'])
  })
  test('accepts executable Java variable declarations', () => {
    const result = validateDesignerProcess(
      flow([
        {
          name: 'orderId',
          type: 'java.lang.String',
          inOutType: 'param',
        },
        {
          name: 'items',
          type: 'java.util.List<java.lang.String>',
          inOutType: 'inner',
        },
      ])
    )

    expect(result).toMatchObject({ valid: true, issues: [] })
  })

  test('reports every declaration error before code generation', () => {
    const variables = [
      { name: 'order-id', type: 'java.lang.String', inOutType: 'param' },
      { name: '_cf$state', type: 'java.lang.String', inOutType: 'inner' },
      { name: 'duplicate', type: 'java.lang.String', inOutType: 'param' },
      { name: 'duplicate', type: '', inOutType: 'unknown' },
    ] as unknown as ProcessVariable[]

    const result = validateDesignerProcess(flow(variables))

    expect(result.valid).toBe(false)
    expect(result.issues.map((issue) => issue.code)).toEqual(
      expect.arrayContaining([
        'process.variable.invalidName',
        'process.variable.reservedName',
        'process.variable.duplicateName',
        'process.variable.missingType',
        'process.variable.invalidDirection',
      ])
    )
  })
})

describe('exact XML identities and conditions', () => {
  test.each([' 2026.orders', '2026.orders ', '订单/创建', 'a'.repeat(129)])(
    'reports the invalid root code %s without normalizing the document',
    (code) => {
      const process = parsedTbbpm(
        `<bpm code="${code}"><start id="s"><transition to="e"/></start><end id="e"/></bpm>`
      )
      expect(validateDesignerProcess(process).issues).toMatchObject([
        { code: 'process.invalidCode', nodeIds: [] },
      ])
      expect(process.code).toBe(code)
    }
  )

  test.each([' s ', 's\u200b', 's\u2060', 'a'.repeat(513), '😀'.repeat(513), '$root'])(
    'rejects an invalid or reserved TBBPM node ID %s',
    (id) => {
      const process = parsedTbbpm(
        `<bpm code="ok"><start id="${id}"><transition to="e"/></start><end id="e"/></bpm>`
      )
      expect(validateDesignerProcess(process).issues).toMatchObject([
        {
          code: id === '$root' ? 'node.reservedRootId' : 'node.invalidIdentity',
          nodeIds: [id],
        },
      ])
    }
  )

  test('counts code points and lets a non-executable note use the root scope spelling', () => {
    expectValidTbbpmRoundTrip(
      `<bpm code="${'a'.repeat(128)}"><start id="${'😀'.repeat(512)}"><transition to="e"/></start><end id="e"/><note id="$root"/></bpm>`
    )
  })

  test.each(['', '  ', '&#9;', '&#10;'])(
    'retains an unfinished TBBPM condition %s and flags the specific edge',
    (condition) => {
      const process = parsedTbbpm(`<bpm code="demo">
      <start id="s"><transition to="g"/></start>
      <exclusive id="g"><transition to="e" condition="${condition}"/><transition to="e"/></exclusive>
      <end id="e"/>
    </bpm>`)
      const result = validateDesignerProcess(process)
      expect(result.issues).toMatchObject([
        { code: 'condition.blank', connectionIds: [process.connections[1].id] },
      ])
      const reopened = parsedTbbpm(generateTbbpmXml(process))
      expect(reopened.connections[1].condition).toBe(process.connections[1].condition)
      expect(reopened.connections[2].condition).toBeUndefined()
      expect(validateDesignerProcess(reopened).valid).toBe(false)
    }
  )

  test('forbids an empty condition on an ordinary transition', () => {
    const process = parsedTbbpm(
      '<bpm code="demo"><start id="s"><transition to="e" condition=""/></start><end id="e"/></bpm>'
    )
    expect(validateDesignerProcess(process).issues.map((issue) => issue.code)).toEqual(
      expect.arrayContaining(['condition.blank', 'node.conditionRequiresGateway'])
    )
  })
})

describe('designer diagnostic ownership', () => {
  function definition(type: 'TBBPM' | 'BPMN') {
    const parsed =
      type === 'TBBPM'
        ? parseTbbpmXml(`<bpm code="diagnostics">
            <start id="start"><transition to="process"/></start>
            <autoTask id="process"><transition to="end"/></autoTask>
            <end id="end"/>
          </bpm>`)
        : parseBpmnXml(`<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
            targetNamespace="diagnostics">
            <process id="diagnostics" isExecutable="true">
              <startEvent id="start"/>
              <serviceTask id="process"/>
              <endEvent id="end"/>
              <sequenceFlow id="first" sourceRef="start" targetRef="process"/>
              <sequenceFlow id="last" sourceRef="process" targetRef="end"/>
            </process>
          </definitions>`)
    expect(parsed.success).toBe(true)
    if (!parsed.data) throw new Error('Expected a representable diagnostic fixture')
    return parsed.data
  }

  test.each(['TBBPM', 'BPMN'] as const)(
    'keeps a %s node named process addressable from its property diagnostic',
    (type) => {
      const issues = validateDesignerProcess(definition(type)).issues.filter(
        (issue) => issue.type === 'property'
      )
      expect(issues).toHaveLength(1)
      expect(issues[0].nodeIds).toEqual(['process'])
      expect(issues[0].connectionIds).toBeUndefined()
    }
  )

  test.each(['TBBPM', 'BPMN'] as const)('checks the root code against the %s format', (type) => {
    const flow = definition(type)
    flow.code = '2026.orders'
    const issues = validateDesignerProcess(flow).issues.filter(
      (issue) => issue.code === 'bpmn.invalidProcessCode'
    )
    expect(issues).toHaveLength(type === 'BPMN' ? 1 : 0)
    expect(issues.every((issue) => issue.nodeIds.length === 0)).toBe(true)
  })

  test('keeps global BPMN message diagnostics out of canvas node references', () => {
    const process = definition('BPMN')
    process.messages = [
      { id: '', name: 'Missing ID' },
      { id: 'notice', name: '' },
      { id: 'notice', name: 'Duplicate' },
      { id: 'start', name: 'Collides with a node' },
    ]
    const issues = validateDesignerProcess(process).issues.filter(
      (issue) => issue.type === 'property' && issue.code.startsWith('bpmn.message.')
    )
    expect(issues.map((issue) => issue.code)).toEqual([
      'bpmn.message.missingId',
      'bpmn.message.missingName',
      'bpmn.message.duplicateId',
      'bpmn.message.idCollision',
    ])
    expect(issues.every((issue) => issue.nodeIds.length === 0)).toBe(true)
    expect(issues.every((issue) => issue.connectionIds === undefined)).toBe(true)
    expect(issues[1].params).toEqual({ messageId: 'notice' })
  })
})

describe('process-variable diagnostic translation', () => {
  test.each([
    ['en', enAuthoring],
    ['zh', zhAuthoring],
  ] as const)(
    'renders all declaration errors through the real %s catalog',
    async (language, catalog) => {
      const i18n = createInstance()
      await i18n.init({
        lng: language,
        fallbackLng: false,
        keySeparator: false,
        resources: { [language]: { translation: catalog } },
      })
      const variables = [
        { name: '', type: 'String', inOutType: 'param' },
        { name: 'invalid-name', type: 'String', inOutType: 'param' },
        { name: '_cf$state', type: 'String', inOutType: 'inner' },
        { name: 'duplicate', type: 'String', inOutType: 'param' },
        { name: 'duplicate', type: '', inOutType: 'unknown' },
      ] as unknown as ProcessVariable[]
      const issues = validateDesignerProcess(flow(variables)).issues
      expect(issues).toHaveLength(6)
      for (const issue of issues) {
        expect(issue.type).toBe('property')
        if (issue.type !== 'property') throw new Error('Expected a property issue')
        const key = `designer.validation.property.${issue.code}`
        const rendered = translateValidationIssue(issue, i18n.t.bind(i18n)).message
        expect(rendered).not.toContain('designer.validation.')
        expect(Object.prototype.hasOwnProperty.call(catalog, key)).toBe(true)
        expect(rendered).toBe(i18n.t(key, issue.params ?? {}))
      }
    }
  )
})
