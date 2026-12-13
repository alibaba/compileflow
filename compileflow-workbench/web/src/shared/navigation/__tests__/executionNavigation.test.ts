import { describe, expect, it } from 'vitest'

import { executionPath } from '../executionNavigation'
import { createDurableRunPath } from '../routes'

describe('execution navigation', () => {
  it('retains exact process and version context for either confirmed execution target', () => {
    const context = { processCode: 'order.review/甲', version: 'v1+2' }
    for (const [target, route, codeKey] of [
      ['PROCESS', '/operate/executions', 'processCode'],
      ['DURABLE', '/operate/durable-runs', 'code'],
    ] as const) {
      const url = new URL(executionPath(target, context)!, 'https://example.test')
      expect(url.pathname).toBe(route)
      expect(url.searchParams.get(codeKey)).toBe(context.processCode)
      expect(url.searchParams.get('version')).toBe(context.version)
    }
    expect(executionPath(null, context)).toBeNull()
    expect(executionPath('PROCESS')).toBe('/operate/executions')
    expect(executionPath('DURABLE')).toBe('/operate/durable-runs')
  })

  it('retains the list context when opening a particular durable run', () => {
    const url = new URL(
      createDurableRunPath({ runId: 'run-1', code: 'order', version: 'v1' }),
      'https://example.test'
    )
    expect(url.searchParams.get('runId')).toBe('run-1')
    expect(url.searchParams.get('code')).toBe('order')
    expect(url.searchParams.get('version')).toBe('v1')
  })
})
