import { AxiosError, AxiosHeaders, type AxiosAdapter, type InternalAxiosRequestConfig } from 'axios'
import { expect, test } from 'vitest'

import { TIMEOUTS } from '@/shared/constants'

import apiClient from '../client'

test.each(['get', 'post', 'put', 'patch', 'delete'] as const)(
  '%s returns the JSON body through the real Axios response boundary',
  async (method) => {
    const body = { version: 'published-v1' }
    const calls: InternalAxiosRequestConfig[] = []
    const adapter: AxiosAdapter = async (config) => {
      calls.push(config)
      return {
        data: body,
        status: 200,
        statusText: 'OK',
        headers: new AxiosHeaders(),
        config,
      }
    }
    const result =
      method === 'get' || method === 'delete'
        ? await apiClient[method]<typeof body>('/api/contract', { adapter })
        : await apiClient[method]<typeof body>('/api/contract', { input: 'value' }, { adapter })

    expect(result).toBe(body)
    expect(calls).toHaveLength(1)
    expect(calls[0].method).toBe(method)
    expect(calls[0].timeout).toBe(TIMEOUTS.API_REQUEST)
    if (method !== 'get' && method !== 'delete') {
      expect(calls[0].data).toBe(JSON.stringify({ input: 'value' }))
    }
  }
)

test.each(['getBlob', 'postBlob'] as const)(
  '%s returns the Blob and keeps the required response type',
  async (method) => {
    const body = new Blob(['exported process'], { type: 'application/xml' })
    const calls: InternalAxiosRequestConfig[] = []
    const adapter: AxiosAdapter = async (config) => {
      calls.push(config)
      return {
        data: body,
        status: 200,
        statusText: 'OK',
        headers: new AxiosHeaders(),
        config,
      }
    }
    const config = { adapter, responseType: 'json' as const }
    const result =
      method === 'getBlob'
        ? await apiClient.getBlob('/api/export', config)
        : await apiClient.postBlob('/api/export', { version: 'published-v1' }, config)

    expect(result).toBe(body)
    expect(calls).toHaveLength(1)
    expect(calls[0].responseType).toBe('blob')
  }
)

test('preserves the original Axios failure without retrying the request', async () => {
  const failure = new AxiosError('Response acknowledgement is unknown', 'ECONNRESET')
  let attempts = 0
  const adapter: AxiosAdapter = async () => {
    attempts += 1
    throw failure
  }

  await expect(apiClient.post('/api/contract', { input: 'value' }, { adapter })).rejects.toBe(
    failure
  )
  expect(attempts).toBe(1)
})
