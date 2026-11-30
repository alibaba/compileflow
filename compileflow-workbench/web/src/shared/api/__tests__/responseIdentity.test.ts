import { beforeEach, expect, it, vi } from 'vitest'

import {
  getDeployment,
  getDeploymentRoute,
  promoteCanary,
  evaluateCanaryHealth,
} from '@/operate/api/deployments'
import { getLogById } from '@/operate/api/logs'
import apiClient from '@/shared/api/client'
import { getExample } from '@/shared/api/examples'
import {
  createProcess,
  duplicateProcess,
  getAsyncInvocation,
  getProcessByCode,
  listProcessVersions,
  listAsyncInvocationAttempts,
  publishProcess,
  requeueAsyncInvocation,
  requeueAsyncInvocationDeadLetters,
  updateProcess,
} from '@/shared/api/processes'

vi.mock('@/shared/api/client', () => ({ default: { get: vi.fn(), post: vi.fn(), put: vi.fn() } }))
vi.mock('@/shared/config/buildConfig', () => ({
  isOperateMockMode: () => false,
  APP_BUILD_CONFIG: { useBuiltInExamples: false },
}))

const revision = '00000000-0000-4000-8000-000000000000'
const draft = { code: 'flow.other', revision, name: 'Other', type: 'TBBPM' as const, xml: '<bpm/>' }

beforeEach(() => vi.resetAllMocks())

it('binds draft snapshots and publication to the requested process identity', async () => {
  vi.mocked(apiClient.get).mockResolvedValue(draft)
  await expect(getProcessByCode('flow.requested')).rejects.toThrow('Process response identity')
  vi.mocked(apiClient.post).mockResolvedValue(draft)
  await expect(createProcess({ ...draft, code: 'flow.requested' })).rejects.toThrow(
    'Process response identity'
  )
  vi.mocked(apiClient.put).mockResolvedValue(draft)
  await expect(
    updateProcess('flow.requested', {
      name: 'New',
      xml: '<bpm/>',
      tags: [],
      expectedRevision: revision,
    })
  ).rejects.toThrow('Process response identity')
  await expect(duplicateProcess('flow.original', 'flow.requested', 'New')).rejects.toThrow(
    'Process response identity'
  )
  vi.mocked(apiClient.post).mockResolvedValue({ processCode: 'flow.other', version: 'v1' })
  await expect(publishProcess('flow.requested', revision, 'intent')).rejects.toThrow(
    'Process response identity'
  )
  vi.mocked(apiClient.get).mockResolvedValue({
    data: [{ processCode: 'flow.other', version: 'v1' }],
    hasMore: false,
    nextCursor: null,
  })
  await expect(listProcessVersions('flow.requested')).rejects.toThrow('Process response identity')
})

it('binds invocation detail, attempt history and requeue acknowledgement to the requested identity', async () => {
  vi.mocked(apiClient.get).mockResolvedValue({ invocationId: 'inv-other' })
  await expect(getAsyncInvocation('inv-requested')).rejects.toThrow('Invocation response identity')
  vi.mocked(apiClient.post).mockResolvedValue({ invocationId: 'inv-other' })
  await expect(requeueAsyncInvocation('inv-requested', 0)).rejects.toThrow(
    'Invocation response identity'
  )
  vi.mocked(apiClient.get).mockResolvedValue({
    data: [{ invocationId: 'inv-other' }],
    hasMore: false,
  })
  await expect(listAsyncInvocationAttempts('inv-requested')).rejects.toThrow(
    'Invocation response identity'
  )
})

it.each([
  { requeuedInvocationIds: ['inv-1'], conflictedInvocationIds: [] },
  { requeuedInvocationIds: ['inv-1'], conflictedInvocationIds: ['inv-other'] },
  { requeuedInvocationIds: ['inv-1'], conflictedInvocationIds: ['inv-1'] },
])('rejects batch acknowledgement that is not an exact partition: %j', async (body) => {
  vi.mocked(apiClient.post).mockResolvedValue(body)
  await expect(
    requeueAsyncInvocationDeadLetters({
      invocations: [
        { invocationId: 'inv-1', expectedRedriveCount: 0 },
        { invocationId: 'inv-2', expectedRedriveCount: 0 },
      ],
    })
  ).rejects.toThrow('Invocation batch response identity')
  expect(apiClient.post).toHaveBeenCalledOnce()
})

it('binds a deployment route, record, mutation and health evaluation to the requested identity', async () => {
  vi.mocked(apiClient.get).mockResolvedValue({
    processCode: 'flow.other',
    alias: 'prod',
    revision: '2',
  })
  await expect(getDeploymentRoute('flow.requested', 'prod')).rejects.toThrow(
    'Route response identity'
  )
  vi.mocked(apiClient.get).mockResolvedValue({
    processCode: 'flow.requested',
    alias: 'other',
    revision: '2',
  })
  await expect(getDeploymentRoute('flow.requested', 'prod')).rejects.toThrow(
    'Route response identity'
  )
  vi.mocked(apiClient.get).mockResolvedValue({ id: 'dep-other' })
  await expect(getDeployment('dep-requested')).rejects.toThrow('Deployment response identity')
  vi.mocked(apiClient.post).mockResolvedValue({ id: 'dep-other' })
  await expect(promoteCanary('dep-requested', '2')).rejects.toThrow('Deployment response identity')
  vi.mocked(apiClient.post).mockResolvedValue({ deployment: { id: 'dep-other' } })
  await expect(evaluateCanaryHealth('dep-requested')).rejects.toThrow(
    'Deployment response identity'
  )
})

it('does not accept unrelated log or example detail responses', async () => {
  vi.mocked(apiClient.get).mockResolvedValue({ id: 'other' })
  await expect(getLogById('requested')).rejects.toThrow('Log response identity')
  await expect(getExample('requested')).rejects.toThrow('Example response identity')
})
