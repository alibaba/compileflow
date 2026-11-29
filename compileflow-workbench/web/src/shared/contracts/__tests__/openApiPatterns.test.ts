import { describe, expect, it } from 'vitest'

import document from '../../../../../../docs/specs/openapi/compileflow-workbench-server.openapi.json'

const identities = [
  [
    'preview code',
    document.components.schemas.PreviewExecutionRequest.properties.code.pattern,
    'draft.payment-1',
  ],
  [
    'preview invocationId',
    document.components.schemas.PreviewExecutionRequest.properties.invocationId.pattern,
    'inv:1@host',
  ],
  [
    'deployment processCode',
    document.paths['/api/deployments'].get.parameters.find(({ name }) => name === 'processCode')
      ?.schema.pattern,
    'payment.approve',
  ],
  [
    'deployment alias',
    document.paths['/api/deployments'].get.parameters.find(({ name }) => name === 'alias')?.schema
      .pattern,
    'regional-blue',
  ],
] as const

describe('OpenAPI identity patterns under ECMAScript semantics', () => {
  it.each(identities)('matches the whole %s value', (_field, pattern, valid) => {
    expect(pattern).toBeTypeOf('string')
    if (typeof pattern !== 'string') {
      throw new Error('Identity pattern must be declared')
    }
    const expression = new RegExp(pattern)
    expect(expression.test(valid)).toBe(true)
    for (const invalid of [
      '!' + valid,
      valid + '!',
      'invalid ' + valid,
      valid + ' invalid',
      '\n' + valid,
      valid + '\n',
      valid + '\r',
      valid + '\r\n',
      valid + String.fromCharCode(0x2028),
      valid + String.fromCharCode(0x2029),
    ]) {
      expect(expression.test(invalid), JSON.stringify(invalid)).toBe(false)
    }
  })
})
