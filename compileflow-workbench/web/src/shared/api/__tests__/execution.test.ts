import { AxiosError } from 'axios'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import apiClient from '@/shared/api/client'
import { executePreview, getExecutionCapabilities } from '@/shared/api/execution'

vi.mock('@/shared/api/client', () => ({ default: { get: vi.fn(), post: vi.fn() } }))

const previewRequest = {
  code: 'order-approval-bpmn',
  modelType: 'BPMN' as const,
  xml: '<definitions/>',
}

const success = {
  success: true,
  message: 'ok',
  traceId: 'trace-1',
  invocationId: 'inv-client-1',
  processCode: 'order-approval-bpmn',
  durationMs: 12,
  routing: { namespace: 'default' },
}

describe('execution', () => {
  beforeEach(() => {
    vi.resetAllMocks()
  })

  it('fails closed when capabilities are missing or contain an unknown runtime', async () => {
    vi.mocked(apiClient.get).mockResolvedValue({ target: 'NEW_ENGINE' })
    await expect(getExecutionCapabilities()).rejects.toThrow()
  })

  it('posts the exact draft request through the shared client', async () => {
    vi.mocked(apiClient.post).mockResolvedValueOnce(JSON.stringify(success))
    const request = {
      ...previewRequest,
      invocationId: 'inv-client-1',
      paramsJson: '{"amount":100}',
    }

    expect(await executePreview(request)).toEqual({ ...success, json: JSON.stringify(success) })
    expect(apiClient.post).toHaveBeenCalledExactlyOnceWith(
      '/api/executions/preview',
      JSON.stringify({ ...previewRequest, invocationId: 'inv-client-1', params: { amount: 100 } }),
      expect.objectContaining({
        responseType: 'text',
        headers: { 'Content-Type': 'application/json' },
      })
    )
  })

  it.each([{ nodeId: 'approval' }, { nodeId: 'approval', event: 'approved' }])(
    'preserves the reached trigger without inventing a continuation: %j',
    async (reachedTrigger) => {
      const body = { ...success, reachedTrigger }
      vi.mocked(apiClient.post).mockResolvedValueOnce(JSON.stringify(body))
      expect(await executePreview(previewRequest)).toEqual({ ...body, json: JSON.stringify(body) })
    }
  )

  it('rejects an execution response for a different process or caller invocation', async () => {
    const request = { ...previewRequest, invocationId: 'inv-client-1' }
    for (const body of [
      { ...success, processCode: 'other-process' },
      { ...success, invocationId: 'other-invocation' },
    ]) {
      vi.mocked(apiClient.post).mockResolvedValueOnce(JSON.stringify(body))
      await expect(executePreview(request)).rejects.toThrow('Execution response identity')
    }
    expect(apiClient.post).toHaveBeenCalledTimes(2)
  })

  it('preserves backend problem details', async () => {
    vi.mocked(apiClient.post).mockRejectedValueOnce({
      isAxiosError: true,
      message: 'Bad Request',
      response: {
        status: 400,
        data: {
          type: 'urn:compileflow:problem:invalid-argument',
          title: 'Invalid request',
          status: 400,
          detail: 'Invalid request: params must be a JSON object when provided',
          instance: '/api/executions/preview',
          code: 'INVALID_ARGUMENT',
        },
      },
    })

    await expect(executePreview(previewRequest)).rejects.toMatchObject({
      message: 'Invalid request: params must be a JSON object when provided',
      code: 'INVALID_ARGUMENT',
      context: { statusCode: 400, instance: '/api/executions/preview' },
    })
  })

  it.each([
    new AxiosError('connection reset', 'ERR_NETWORK'),
    new AxiosError('timeout', 'ECONNABORTED'),
  ])('never replays an execution after a transport failure: $code', async (failure) => {
    vi.mocked(apiClient.post).mockRejectedValue(failure)

    await expect(executePreview(previewRequest)).rejects.toMatchObject({
      code: failure.code === 'ECONNABORTED' ? 'TIMEOUT' : 'NETWORK_ERROR',
    })
    expect(apiClient.post).toHaveBeenCalledTimes(1)
  })

  it.each([
    null,
    { message: 'missing success flag' },
    { ...success, invocationId: undefined },
    { ...success, processCode: '' },
    { ...success, durationMs: Number.NaN },
    { ...success, routing: {} },
    { ...success, routing: { namespace: 'default', routeRevision: 0 } },
    { ...success, routing: { namespace: 'default', routeRevision: 1 } },
    { ...success, routing: { namespace: 'default', routeRevision: '01' } },
    { ...success, routing: { namespace: 'default', routeRevision: '9223372036854775808' } },
    { ...success, routing: { namespace: 'default', target: 'UNKNOWN' } },
    { ...success, success: false, error: 'boom' },
    { ...success, success: false, errorCode: 'invalid code', error: 'boom' },
    { ...success, errorCode: 'CF_EXEC_004', error: 'contradiction' },
    { ...success, result: [] },
    { ...success, reachedTrigger: 'approval' },
    { ...success, reachedTrigger: {} },
    { ...success, reachedTrigger: { nodeId: '' } },
    { ...success, reachedTrigger: { nodeId: 'approval', event: '' } },
    { ...success, reachedTrigger: { nodeId: 'approval', continuation: 'invented' } },
  ])('rejects an invalid execution response: %j', async (body) => {
    vi.mocked(apiClient.post).mockResolvedValueOnce(JSON.stringify(body))

    await expect(executePreview(previewRequest)).rejects.toThrow(
      'backend returned an invalid response'
    )
  })

  it('accepts a structured execution failure without treating it as a transport failure', async () => {
    const failure = { ...success, success: false, errorCode: 'CF_EXEC_004', error: 'failed' }
    vi.mocked(apiClient.post).mockResolvedValueOnce(JSON.stringify(failure))

    expect(await executePreview(previewRequest)).toEqual({
      ...failure,
      json: JSON.stringify(failure),
    })
    expect(apiClient.post).toHaveBeenCalledTimes(1)
  })
})

it.each(['9007199254740993', '9223372036854775807'])(
  'retains exact execution route revision %s beside numeric duration',
  async (routeRevision) => {
    const body = { ...success, routing: { namespace: 'default', routeRevision } }
    vi.mocked(apiClient.post).mockResolvedValueOnce(JSON.stringify(body))

    const result = await executePreview(previewRequest)

    expect(result.routing.routeRevision).toBe(routeRevision)
    expect(result.durationMs).toBe(12)
  }
)
