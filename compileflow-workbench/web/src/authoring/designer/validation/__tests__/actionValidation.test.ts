import { describe, expect, test } from 'vitest'

import type { ActionDefinition } from '@/shared/processes/types/action'

import { actionFindings } from '../actionValidation'

describe('actionFindings', () => {
  test('validates every built-in implementation shape with one shared contract', () => {
    expect(actionFindings({ actionType: 'class' }).map(({ code }) => code)).toEqual([
      'action.missingClass',
    ])
    expect(
      actionFindings({
        actionType: 'bean',
        bean: ' ',
        className: 'invalid/class',
        method: '1run',
      }).map(({ code }) => code)
    ).toEqual(['action.missingBean', 'action.invalidClass', 'action.invalidMethod'])
    expect(
      actionFindings({ actionType: 'script', language: 'java', source: ' ' }).map(
        ({ code }) => code
      )
    ).toEqual(['action.missingScriptSource'])
    expect(
      actionFindings({ actionType: 'script', source: 'return 1;' }).map(({ code }) => code)
    ).toEqual(['action.missingScriptLanguage'])
  })

  test.each([
    { method: undefined, invalid: false },
    { method: 'execute', invalid: false },
    { method: '', invalid: true },
    { method: '   ', invalid: true },
    { method: '\t\r\n', invalid: true },
    { method: ' execute ', invalid: true },
  ])('defaults only an omitted Java method: %j', ({ method, invalid }) => {
    const invocations: ActionDefinition[] = [
      { actionType: 'class', className: 'com.example.Handler', method },
      {
        actionType: 'bean',
        bean: 'handler',
        className: 'com.example.Handler',
        method,
      },
    ]
    const expected = invalid ? [{ code: 'action.invalidMethod' }] : []

    for (const invocation of invocations) {
      expect(actionFindings(invocation)).toEqual(expected)
      expect(
        actionFindings({
          actionType: 'class',
          className: 'com.example.Send',
          execution: 'effect',
          effectPolicy: {
            recovery: 'reconcile',
            maxAttempts: 1,
            maxReconcileAttempts: 1,
            recoveryDelay: 'PT1S',
            reconcileAction: invocation,
          },
        })
      ).toEqual(expected)
    }
  })

  test('rejects action types outside the stable three-variant surface', () => {
    expect(actionFindings({ actionType: 'groovy' } as unknown as ActionDefinition)).toEqual([
      { code: 'action.unsupportedType', params: { actionType: 'groovy' } },
    ])
  })

  describe('bean identity', () => {
    function findings(bean: string) {
      const invocation: ActionDefinition = {
        actionType: 'bean',
        bean,
        className: 'com.example.Handler',
      }
      return [
        actionFindings(invocation),
        actionFindings({
          actionType: 'class',
          className: 'com.example.Send',
          execution: 'effect',
          effectPolicy: {
            recovery: 'reconcile',
            maxAttempts: 1,
            maxReconcileAttempts: 1,
            recoveryDelay: 'PT1S',
            reconcileAction: invocation,
          },
        }),
      ]
    }

    test.each([
      { name: 'surrounding ASCII spaces', bean: ' orderService ' },
      { name: 'a leading non-breaking space', bean: '\u00A0orderService' },
      { name: 'a trailing ideographic space', bean: 'orderService\u3000' },
      { name: 'an embedded tab', bean: 'order\tService' },
      { name: 'an embedded next-line control', bean: 'order\u0085Service' },
      { name: 'an embedded format character', bean: 'order\u200DService' },
      { name: 'an embedded byte order mark', bean: 'order\uFEFFService' },
      { name: 'an unpaired high surrogate', bean: 'order\uD800Service' },
      { name: 'an unpaired low surrogate', bean: 'order\uDC00Service' },
    ])('rejects $name for actions and reconcile adapters', ({ bean }) => {
      for (const result of findings(bean)) {
        expect(result).toEqual([{ code: 'action.invalidBean' }])
      }
    })

    test.each([
      { name: 'an internal space', bean: 'order service' },
      { name: 'an internal non-breaking space', bean: 'order\u00A0service' },
      { name: 'supplementary Unicode text', bean: '订单😀' },
      { name: 'decomposed Unicode text', bean: 'cafe\u0301' },
      { name: 'an identity longer than an event name', bean: '😀'.repeat(513) },
    ])('accepts $name for actions and reconcile adapters', ({ bean }) => {
      for (const result of findings(bean)) {
        expect(result).toEqual([])
      }
    })
  })

  test('enforces the canonical script language length boundary', () => {
    expect(
      actionFindings({ actionType: 'script', language: 'x'.repeat(257), source: 'return 1;' }).map(
        ({ code }) => code
      )
    ).toEqual(['action.invalidScriptLanguage'])
  })

  test('restricts reconcile inputs to the persisted Effect request', () => {
    const findings = actionFindings({
      actionType: 'class',
      className: 'com.example.Send',
      execution: 'effect',
      mappings: [
        { direction: 'input', source: 'order.id', target: 'orderId', dataType: 'java.lang.String' },
      ],
      effectPolicy: {
        recovery: 'reconcile',
        maxAttempts: 1,
        maxReconcileAttempts: 1,
        recoveryDelay: 'PT1S',
        reconcileAction: {
          actionType: 'class',
          className: 'com.example.Query',
          inputs: [
            { source: 'missing', target: 'requestId', dataType: 'java.lang.String' },
            { metadata: 'effectId', target: '__cf_reserved_target', dataType: 'java.lang.String' },
          ],
        },
      },
    })

    expect(findings).toEqual([
      {
        code: 'effectPolicy.invalid',
        params: { message: 'Reconcile input references unknown Effect request field: missing' },
      },
      {
        code: 'effectPolicy.invalid',
        params: { message: 'Invalid reconcile input target: __cf_reserved_target' },
      },
    ])
  })

  test('does not treat injected Effect metadata targets as persisted request fields', () => {
    const findings = actionFindings({
      actionType: 'class',
      className: 'com.example.Send',
      execution: 'effect',
      mappings: [
        {
          direction: 'input',
          metadata: 'effectId',
          target: 'effectId',
          dataType: 'java.lang.String',
        },
      ],
      effectPolicy: {
        recovery: 'reconcile',
        maxAttempts: 1,
        maxReconcileAttempts: 1,
        recoveryDelay: 'PT1S',
        reconcileAction: {
          actionType: 'class',
          className: 'com.example.Query',
          inputs: [{ source: 'effectId', target: 'effectId', dataType: 'java.lang.String' }],
        },
      },
    })

    expect(findings).toEqual([
      {
        code: 'effectPolicy.invalid',
        params: {
          message: 'Reconcile input references unknown Effect request field: effectId',
        },
      },
    ])
  })

  test.each(['_cf$state', '__cf_metadata'])(
    'rejects engine-reserved input source %s for actions and reconcile adapters',
    (source) => {
      const findings = actionFindings({
        actionType: 'class',
        className: 'com.example.Send',
        execution: 'effect',
        mappings: [{ direction: 'input', source, target: 'value', dataType: 'java.lang.String' }],
        effectPolicy: {
          recovery: 'reconcile',
          maxAttempts: 1,
          maxReconcileAttempts: 1,
          recoveryDelay: 'PT1S',
          reconcileAction: {
            actionType: 'class',
            className: 'com.example.Query',
            inputs: [{ source, target: 'value', dataType: 'java.lang.String' }],
          },
        },
      })
      const finding = {
        code: 'effectPolicy.invalid',
        params: { message: `Input source uses an engine-reserved name: ${source}` },
      }

      expect(findings).toEqual([finding, finding])
    }
  )

  test('accepts business expressions and explicit Effect ID metadata', () => {
    const ordinary: ActionDefinition = {
      actionType: 'class',
      className: 'com.example.Send',
      mappings: [
        { direction: 'input', source: 'order.id', target: 'orderId', dataType: 'java.lang.String' },
      ],
    }
    const metadata = { metadata: 'effectId', target: 'key', dataType: 'java.lang.String' }

    expect(actionFindings(ordinary)).toEqual([])
    expect(
      actionFindings({
        ...ordinary,
        execution: 'effect',
        mappings: [...(ordinary.mappings ?? []), { direction: 'input', ...metadata }],
        effectPolicy: {
          recovery: 'reconcile',
          maxAttempts: 1,
          maxReconcileAttempts: 1,
          recoveryDelay: 'PT1S',
          reconcileAction: {
            actionType: 'class',
            className: 'com.example.Query',
            inputs: [
              { source: 'orderId', target: 'originalOrder', dataType: 'java.lang.String' },
              metadata,
            ],
          },
        },
      })
    ).toEqual([])
  })

  test.each([
    ['String', true],
    ['java.lang.CharSequence', true],
    ['Object', true],
    ['java.lang.Comparable<String>', true],
    ['java.util.UUID', false],
    ['int', false],
    ['java.lang.String[]', false],
  ])('checks the Effect ID type %s on the invocation and its reconcile action', (type, valid) => {
    const dataType = String(type)
    const input = { metadata: 'effectId', target: 'id', dataType }
    const findings = actionFindings({
      actionType: 'class',
      className: 'example.Send',
      execution: 'effect',
      mappings: [{ direction: 'input', ...input }],
      effectPolicy: {
        recovery: 'reconcile',
        maxAttempts: 1,
        maxReconcileAttempts: 1,
        recoveryDelay: 'PT1S',
        reconcileAction: { actionType: 'class', className: 'example.Lookup', inputs: [input] },
      },
    })
    expect(findings.map(({ code }) => code)).toEqual(
      valid ? [] : ['effectPolicy.effectIdType', 'effectPolicy.effectIdType']
    )
  })
})
