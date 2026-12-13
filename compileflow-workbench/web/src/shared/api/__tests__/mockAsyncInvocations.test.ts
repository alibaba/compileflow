import { beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('../client', () => ({ default: { get: vi.fn(), post: vi.fn() } }))
vi.mock('@/shared/config/buildConfig', () => ({
  isOperateMockMode: () => true,
  isStandaloneMode: () => false,
}))

const exact = '{"amount":1.00,"large":9007199254740993,"zero":-0.0}'
const request = {
  invocationId: 'inv-mock-replay',
  routing: { version: 'v1' },
  paramsJson: exact,
} as const

beforeEach(() => {
  vi.resetModules()
})

describe('mock async admission identity', () => {
  it('returns the current invocation on replay without executing or appending another attempt', async () => {
    const api = await import('../processes')
    const accepted = await api.submitAsyncInvocation('payment.approve', request)
    const completed = await api.getAsyncInvocationDocument(request.invocationId)
    const replay = await api.submitAsyncInvocation('payment.approve', request)

    expect(accepted.status).toBe('queued')
    expect(completed.status).toBe('succeeded')
    expect(replay).toEqual(completed)
    expect(replay.json).toContain('"params":' + exact)
    expect((await api.listAsyncInvocationAttempts(request.invocationId)).data).toHaveLength(1)
  })

  it('admits concurrent same-ID submissions only once', async () => {
    const api = await import('../processes')
    const [first, replay] = await Promise.all([
      api.submitAsyncInvocation('payment.approve', request),
      api.submitAsyncInvocation('payment.approve', request),
    ])
    expect(first.status).toBe('queued')
    expect(replay.status).toBe('succeeded')
    expect((await api.listAsyncInvocationAttempts(request.invocationId)).data).toHaveLength(1)
  })

  it.each([
    [
      '{"a":[1,1.00000000000000001,1e400],"b":null}',
      '{ "b":null, "a":[1e0,1.00000000000000001,1E+400] }',
    ],
    ['{"a":0e0}', '{"a":0}'],
    ['{"a":-0.0}', '{"a":-0.00e1}'],
    ['{"a":-0}', '{"a":-0e0}'],
    ['{"a":1.0e1}', '{"a":10}'],
    [
      '{"a":"雪😀","nested":{"b":true,"a":"x"}}',
      '{"nested":{"a":"\\u0078","b":true},"\\u0061":"雪\\ud83d\\ude00"}',
    ],
    [
      '{"__proto__":{"b":2,"a":1},"constructor":true}',
      '{"constructor":true,"__proto__":{"a":1,"b":2}}',
    ],
  ])(
    'replays equivalent persisted values while retaining the first original JSON: %s',
    async (first, same) => {
      const api = await import('../processes')
      await api.submitAsyncInvocation('payment.approve', { ...request, paramsJson: first })
      const before = await api.getAsyncInvocationDocument(request.invocationId)
      const replay = await api.submitAsyncInvocation('payment.approve', {
        ...request,
        paramsJson: same,
      })
      expect(replay).toEqual(before)
      expect(replay.json).toContain('"params":' + first)
      expect((await api.listAsyncInvocationAttempts(request.invocationId)).data).toHaveLength(1)
    }
  )

  it.each([
    ['{"a":1}', '{"a":1.0}'],
    ['{"a":1.0}', '{"a":1.00}'],
    ['{"a":1e400}', '{"a":10e399}'],
    ['{"a":0.0}', '{"a":0.00}'],
    ['{"a":-0.0}', '{"a":-0.00}'],
    ['{"a":-0}', '{"a":0}'],
    ['{"a":-0.0}', '{"a":0.0}'],
    ['{"a":-0.0}', '{"a":-1e-400}'],
    ['{"a":1.00000000000000001}', '{"a":1.00000000000000002}'],
    ['{"a":9007199254740992}', '{"a":9007199254740993}'],
    ['{"a":[1,2]}', '{"a":[2,1]}'],
    ['{"a":1}', '{"a":"1"}'],
    ['{"a":null}', '{}'],
  ])(
    'rejects a different executable value without changing the prior record: %s',
    async (first, changed) => {
      const api = await import('../processes')
      await api.submitAsyncInvocation('payment.approve', { ...request, paramsJson: first })
      const before = await api.getAsyncInvocationDocument(request.invocationId)
      await expect(
        api.submitAsyncInvocation('payment.approve', {
          ...request,
          paramsJson: changed,
        })
      ).rejects.toThrow('invocationId is already bound to a different async request')
      expect(await api.getAsyncInvocationDocument(request.invocationId)).toEqual(before)
      expect((await api.listAsyncInvocationAttempts(request.invocationId)).data).toHaveLength(1)
    }
  )

  it.each([
    { code: 'another.process' },
    { routing: { version: 'v2' } },
    { routing: { alias: 'production' } },
    { maxAttempts: 2 },
    { retryDelayMs: 2000 },
  ])('binds the identity to process, route and retry policy: %j', async (change) => {
    const api = await import('../processes')
    await api.submitAsyncInvocation('payment.approve', request)
    const { code, ...changedRequest } = change
    await expect(
      api.submitAsyncInvocation(code ?? 'payment.approve', {
        ...request,
        ...changedRequest,
      })
    ).rejects.toThrow('invocationId is already bound to a different async request')
    expect((await api.listAsyncInvocationAttempts(request.invocationId)).data).toHaveLength(1)
    expect((await api.getAsyncInvocation(request.invocationId)).processCode).toBe('payment.approve')
  })

  it('uses effective defaults and ASCII-normalized route names for identity', async () => {
    const api = await import('../processes')
    await api.submitAsyncInvocation('payment.approve', {
      ...request,
      routing: { alias: ' production ' },
      paramsJson: undefined,
    })
    const before = await api.getAsyncInvocationDocument(request.invocationId)
    expect(JSON.parse(before.json).routing.requestedAlias).toBe('production')
    const replay = await api.submitAsyncInvocation('payment.approve', {
      ...request,
      routing: { alias: 'production', routingKey: request.invocationId, attributes: {} },
      paramsJson: '{}',
      maxAttempts: 1,
      retryDelayMs: 1000,
    })
    expect(replay).toEqual(before)
  })

  it.each([
    { alias: 'other' },
    { alias: 'production', routingKey: 'another-key' },
    { alias: 'production', attributes: { region: 'US' } },
  ])('retains alias routing inputs as admission identity: %j', async (routing) => {
    const api = await import('../processes')
    await api.submitAsyncInvocation('payment.approve', {
      ...request,
      routing: { alias: 'production', attributes: { region: 'CN' } },
    })
    await expect(
      api.submitAsyncInvocation('payment.approve', {
        ...request,
        routing,
      })
    ).rejects.toThrow('invocationId is already bound to a different async request')
    expect((await api.listAsyncInvocationAttempts(request.invocationId)).data).toHaveLength(1)
  })

  it('preserves the admitted alias selection instead of rebuilding it during replay', async () => {
    const api = await import('../processes')
    const aliasRequest = { ...request, routing: { alias: 'production' } }
    await api.submitAsyncInvocation('payment.approve', aliasRequest)
    // The mock has no real router: model a selection recorded by a worker, independent of request identity.
    const admitted = await api.getAsyncInvocation(request.invocationId)
    admitted.routing = {
      namespace: 'default',
      requestedAlias: 'production',
      alias: 'production',
      effectiveVersion: 'v1',
      routeRevision: '7',
      target: 'STABLE',
    }
    const before = await api.getAsyncInvocationDocument(request.invocationId)
    expect(await api.submitAsyncInvocation('payment.approve', aliasRequest)).toEqual(before)
    expect((await api.getAsyncInvocation(request.invocationId)).routing).toEqual(admitted.routing)
  })

  it.each(['queued', 'running', 'dead_letter'] as const)(
    'returns an existing %s state without redispatching it',
    async (status) => {
      const api = await import('../processes')
      await api.submitAsyncInvocation('payment.approve', request)
      // Model worker progress without adding a production-only mutation hook.
      const invocation = await api.getAsyncInvocation(request.invocationId)
      invocation.status = status
      invocation.response = undefined
      const before = await api.getAsyncInvocationDocument(request.invocationId)
      expect(await api.submitAsyncInvocation('payment.approve', request)).toEqual(before)
      expect((await api.listAsyncInvocationAttempts(request.invocationId)).data).toHaveLength(1)
    }
  )

  it('retains redrive generation and ordered attempts when the original request is replayed', async () => {
    const api = await import('../processes')
    await api.submitAsyncInvocation('payment.approve', request)
    const invocation = await api.getAsyncInvocation(request.invocationId)
    invocation.status = 'dead_letter'
    await api.requeueAsyncInvocation(request.invocationId, 0)
    const before = await api.getAsyncInvocationDocument(request.invocationId)
    expect(await api.submitAsyncInvocation('payment.approve', request)).toEqual(before)
    expect(await api.getAsyncInvocation(request.invocationId)).toMatchObject({
      redriveCount: 1,
      currentAttemptCount: 1,
      totalAttemptCount: 2,
    })
    expect(
      (await api.listAsyncInvocationAttempts(request.invocationId)).data.map(
        (item) => item.sequence
      )
    ).toEqual(['1', '2'])
  })

  it.each(['{"a":1,"a":2}', '{"a":{"x":1,"\\u0078":2}}', '{"x":"\\ud800"}', '{"\\udc00":true}'])(
    'rejects invalid identity content before creating invocation state: %s',
    async (paramsJson) => {
      const api = await import('../processes')
      await expect(
        api.submitAsyncInvocation('payment.approve', { ...request, paramsJson })
      ).rejects.toThrow()
      await expect(api.getAsyncInvocation(request.invocationId)).rejects.toThrow('not found')
    }
  )

  it.each([
    { code: 'bad/process' },
    { code: 'x'.repeat(129) },
    { invocationId: ' invocation' },
    { invocationId: 'inv\n' },
    { invocationId: 'x'.repeat(129) },
    { routing: { version: 'v1\u0000' } },
    { routing: { version: 'a/b' } },
    { routing: { alias: 'a'.repeat(65) } },
    { routing: { alias: 'production', routingKey: '😀'.repeat(513) } },
    { routing: { alias: 'production', routingKey: '\u0000' } },
    { routing: { alias: 'production', attributes: { routingKey: 'reserved' } } },
    { routing: { alias: 'production', attributes: { __cf_private: 'reserved' } } },
    { routing: { alias: 'production', attributes: { ' key': 'invalid' } } },
    { routing: { alias: 'production', attributes: { 'key\u200b': 'invalid' } } },
    { routing: { alias: 'production', attributes: { key: '\u0000' } } },
    { routing: { alias: 'production', attributes: { key: 'x'.repeat(2049) } } },
    {
      routing: {
        alias: 'production',
        attributes: Object.fromEntries(Array.from({ length: 33 }, (_, i) => ['key' + i, ''])),
      },
    },
    {
      routing: {
        alias: 'production',
        attributes: Object.fromEntries(
          Array.from({ length: 5 }, (_, i) => ['key' + i, '😀'.repeat(2048)])
        ),
      },
    },
  ])(
    'rejects Server-invalid routing or identity before creating a mock record: %j',
    async (change) => {
      const api = await import('../processes')
      const { code, ...changedRequest } = change
      const invalid = { ...request, ...changedRequest }
      await expect(api.submitAsyncInvocation(code ?? 'payment.approve', invalid)).rejects.toThrow()
      await expect(api.getAsyncInvocation(invalid.invocationId)).rejects.toThrow('not found')
    }
  )

  it('preserves exact Unicode routing values and accepts the character bounds', async () => {
    const api = await import('../processes')
    const valid = {
      ...request,
      invocationId: 'run:example@v1',
      routing: {
        alias: 'production',
        routingKey: '😀'.repeat(512),
        attributes: { 地区: '😀'.repeat(2048), empty: '' },
      },
    }
    await expect(api.submitAsyncInvocation('payment.approve', valid)).resolves.toMatchObject({
      status: 'queued',
    })
    await expect(api.submitAsyncInvocation('payment.approve', valid)).resolves.toMatchObject({
      status: 'succeeded',
    })
    await expect(
      api.submitAsyncInvocation('payment.approve', {
        ...valid,
        routing: { ...valid.routing, routingKey: valid.routing.routingKey + ' ' },
      })
    ).rejects.toThrow()
  })

  it('does not overwrite a seeded invocation whose original admission identity is unavailable', async () => {
    const api = await import('../processes')
    const before = await api.getAsyncInvocationDocument('order-async-42')
    await expect(
      api.submitAsyncInvocation('order-approval-bpmn', {
        ...request,
        invocationId: 'order-async-42',
        routing: { alias: 'PROD' },
      })
    ).rejects.toThrow('invocationId is already bound to a different async request')
    expect(await api.getAsyncInvocationDocument('order-async-42')).toEqual(before)
  })
})
