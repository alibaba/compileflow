import { beforeEach, describe, expect, it, vi } from 'vitest'

import apiClient from '@/shared/api/client'
import { isOperateMockMode } from '@/shared/config/buildConfig'

import {
  getPublishedProcessVersion,
  previewPublication,
  type PublicationPreview,
  type PublishedProcessVersionDetail,
} from '../publishedVersions'

vi.mock('@/shared/api/client', () => ({ default: { get: vi.fn(), post: vi.fn() } }))
vi.mock('@/shared/config/buildConfig', () => ({ isOperateMockMode: vi.fn() }))

const artifact: PublishedProcessVersionDetail = {
  processCode: 'order.flow',
  version: 'v1',
  modelType: 'TBBPM',
  xmlContent: '<bpm code="order.flow"/>',
  artifactDigest: 'a'.repeat(64),
  createdAt: '2026-09-07T00:00:00Z',
  publishedBy: 'author',
  callBindings: [],
}

describe('draft publication checks', () => {
  const revision = '00000000-0000-4000-8000-000000000001'
  const binding = {
    callSiteId: 'call',
    namespace: 'default',
    processCode: 'pricing',
    version: 'v2',
  }
  const preview: PublicationPreview = {
    processCode: artifact.processCode,
    revision,
    version: artifact.version,
    alreadyPublished: false,
    artifactDigest: artifact.artifactDigest,
    callBindings: [binding],
  }
  const signal = new AbortController().signal
  const check = () => previewPublication(preview.processCode, revision, 'draft-key', signal)

  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(isOperateMockMode).mockReturnValue(false)
  })

  it('only checks the specified revision with the reserved publication key', async () => {
    vi.mocked(apiClient.post).mockResolvedValue(preview)
    await expect(check()).resolves.toEqual(preview)
    expect(apiClient.post).toHaveBeenCalledExactlyOnceWith(
      '/api/processes/order.flow/publication-preview',
      { expectedRevision: revision },
      { headers: { 'Idempotency-Key': 'draft-key' }, signal }
    )
    expect(apiClient.get).not.toHaveBeenCalled()
  })

  it.each([
    { processCode: 'another.flow' },
    { revision: revision.replace(/1$/, '2') },
    { version: ' ' },
    { alreadyPublished: 'false' },
    { artifactDigest: 'bad' },
    { callBindings: undefined },
    { callBindings: [binding, binding] },
    { callBindings: [{ ...binding, version: '' }] },
  ])('rejects a mismatched or malformed result %j', async (changed) => {
    vi.mocked(apiClient.post).mockResolvedValue({ ...preview, ...changed })
    await expect(check()).rejects.toThrow(/identity or content mismatch/)
  })

  it('does not check an invalid revision or simulate a successful preview in demo mode', async () => {
    await expect(previewPublication('flow', 'latest', 'key', signal)).rejects.toThrow(/revision/)
    vi.mocked(isOperateMockMode).mockReturnValue(true)
    await expect(check()).rejects.toThrow(/unavailable in demo mode/)
    expect(apiClient.post).not.toHaveBeenCalled()
  })
})

describe('published version source', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(isOperateMockMode).mockReturnValue(false)
  })

  it('reads the exact immutable version without a draft request', async () => {
    vi.mocked(apiClient.get).mockResolvedValue(artifact)
    expect(await getPublishedProcessVersion('order.flow', 'v1')).toEqual(artifact)
    expect(apiClient.get).toHaveBeenCalledExactlyOnceWith(
      '/api/published-processes/order.flow/versions/v1'
    )
  })

  it.each([
    { processCode: 'another.flow' },
    { version: 'v2' },
    { modelType: 'UNKNOWN' },
    { xmlContent: undefined },
    { artifactDigest: undefined },
    { artifactDigest: '' },
    { artifactDigest: 'invalid-digest' },
    { artifactDigest: 'A'.repeat(64) },
    { xmlContent: '   ' },
    { createdAt: '' },
    { createdAt: ' ' },
    { publishedBy: ' ' },
    {
      callBindings: [
        { callSiteId: 'call', namespace: 'default', processCode: 'payment.flow', version: 'v1' },
        { callSiteId: 'call', namespace: 'default', processCode: 'payment.flow', version: 'v2' },
      ],
    },
    {
      callBindings: [
        { callSiteId: 'call', namespace: 'default', processCode: 'payment.flow', version: ' ' },
      ],
    },
    { createdAt: null },
    { publishedBy: {} },
    { sourceRevision: 42 },
    { changelog: {} },
    { callBindings: undefined },
    { callBindings: [null] },
    {
      callBindings: [{ callSiteId: 'payment', namespace: 'default', processCode: 'payment.flow' }],
    },
  ])('rejects mismatched or malformed artifact identity: %j', async (changed) => {
    vi.mocked(apiClient.get).mockResolvedValue({ ...artifact, ...changed })
    await expect(getPublishedProcessVersion('order.flow', 'v1')).rejects.toThrow(
      /identity or content mismatch/
    )
  })

  it('preserves a Java Instant outside the browser Date range', async () => {
    const createdAt = '+292278994-08-17T07:12:55.807Z'
    expect(Number.isNaN(Date.parse(createdAt))).toBe(true)
    const published = { ...artifact, createdAt }
    vi.mocked(apiClient.get).mockResolvedValue(published)
    expect(await getPublishedProcessVersion('order.flow', 'v1')).toEqual(published)
  })

  it('does not use current draft contents or send HTTP in demo mode', async () => {
    vi.mocked(isOperateMockMode).mockReturnValue(true)
    await expect(getPublishedProcessVersion('order.flow', 'v1')).rejects.toThrow(
      /unavailable in demo mode/
    )
    expect(apiClient.get).not.toHaveBeenCalled()
  })
})
