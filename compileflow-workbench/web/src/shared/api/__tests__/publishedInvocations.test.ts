import { beforeEach, describe, expect, it, vi } from 'vitest'

import { isOperateMockMode } from '@/shared/config/buildConfig'

import { readAsyncInvocationDocument } from '../asyncInvocationDocument'
import apiClient from '../client'
import { getAsyncInvocationDocument, submitAsyncInvocation } from '../processes'

vi.mock('../client', () => ({ default: { get: vi.fn(), post: vi.fn() } }))
vi.mock('@/shared/config/buildConfig', () => ({
  isOperateMockMode: vi.fn(() => false),
  isStandaloneMode: () => false,
}))

const metadata = {
  invocationId: 'inv-exact',
  processCode: 'payment.approve',
  status: 'queued',
  maxAttempts: 1,
  routing: { namespace: 'default', requestedVersion: 'v1' },
}
const response = JSON.stringify(metadata)
const exact =
  '{"amount":1.00,"large":9007199254740993,"tiny":0.12345678901234567890123456789,"zero":-0.0}'

beforeEach(() => {
  vi.resetAllMocks()
  vi.mocked(isOperateMockMode).mockReturnValue(false)
})

describe('published invocation transport', () => {
  it('sends original JSON and one exact selector, preserving the allocated identity', async () => {
    vi.mocked(apiClient.post).mockResolvedValue(response)
    const document = await submitAsyncInvocation('payment.approve', {
      invocationId: 'inv-exact',
      routing: { version: 'v1' },
      paramsJson: exact,
      maxAttempts: 1,
    })
    expect(document.json).toBe(response)
    expect(apiClient.post).toHaveBeenCalledExactlyOnceWith(
      '/api/processes/payment.approve/async-invocations',
      '{"invocationId":"inv-exact","routing":{"version":"v1"},"maxAttempts":1,"params":' +
        exact +
        '}',
      expect.objectContaining({
        responseType: 'text',
        headers: { 'Content-Type': 'application/json' },
      })
    )
  })

  it('keeps exact response numbers as original text and uses the same ID for reads', async () => {
    const json = response.slice(0, -1) + ',"response":{"result":' + exact + '}}'
    vi.mocked(apiClient.get).mockResolvedValue(json)
    const signal = new AbortController().signal
    const document = await getAsyncInvocationDocument('inv-exact', signal)
    expect(document.json).toBe(json)
    expect(document).not.toHaveProperty('response')
    expect(apiClient.get).toHaveBeenCalledExactlyOnceWith(
      '/api/async-invocations/inv-exact',
      expect.objectContaining({ responseType: 'text', signal })
    )
  })

  it.each([
    { ...metadata, invocationId: 'other-id' },
    { ...metadata, processCode: 'other-process' },
    { ...metadata, status: 'completed' },
    { ...metadata, maxAttempts: '1' },
    { ...metadata, routing: { namespace: 'other' } },
  ])('rejects an inconsistent acceptance response: %j', async (body) => {
    vi.mocked(apiClient.post).mockResolvedValue(JSON.stringify(body))
    await expect(
      submitAsyncInvocation('payment.approve', {
        invocationId: 'inv-exact',
        routing: { version: 'v1' },
        paramsJson: exact,
      })
    ).rejects.toThrow()
    expect(apiClient.post).toHaveBeenCalledOnce()
  })

  it('rejects invalid input before the network request and leaves duplicate properties for the Server', async () => {
    await expect(
      submitAsyncInvocation('payment.approve', {
        invocationId: 'inv-exact',
        routing: { version: 'v1' },
        paramsJson: '[]',
      })
    ).rejects.toThrow()
    expect(apiClient.post).not.toHaveBeenCalled()
    vi.mocked(apiClient.post).mockResolvedValue(response)
    await submitAsyncInvocation('payment.approve', {
      invocationId: 'inv-exact',
      routing: { version: 'v1' },
      paramsJson: '{"amount":1,"amount":2}',
    })
    expect(vi.mocked(apiClient.post).mock.calls[0][1]).toContain('"amount":1,"amount":2')
  })

  it('keeps mock execution usable without rounding its original parameters', async () => {
    vi.mocked(isOperateMockMode).mockReturnValue(true)
    await submitAsyncInvocation('payment.approve', {
      invocationId: 'inv-mock-exact',
      routing: { version: 'v1' },
      paramsJson: exact,
    })
    const document = await getAsyncInvocationDocument('inv-mock-exact')
    expect(document.status).toBe('succeeded')
    expect(document.json).toContain('"params":' + exact)
    expect(apiClient.post).not.toHaveBeenCalled()
    expect(apiClient.get).not.toHaveBeenCalled()
  })

  it.each([null, {}, 'not json'])('does not treat %j as an observed invocation', (source) => {
    expect(() => readAsyncInvocationDocument(source, 'inv-exact')).toThrow()
  })
})
