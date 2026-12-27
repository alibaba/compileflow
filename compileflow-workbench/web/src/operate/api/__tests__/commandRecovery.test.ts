import { describe, expect, it, vi } from 'vitest'

import {
  commandIntent,
  commitOutcome,
  publicationPreviewIntent,
  withCommandIntent,
} from '@/operate/api/commandRecovery'
import { isOperateMockMode } from '@/shared/config/buildConfig'

vi.mock('@/shared/config/buildConfig', async (original) => ({
  ...(await original<typeof import('@/shared/config/buildConfig')>()),
  isOperateMockMode: vi.fn(() => false),
}))

describe('pending command identity', () => {
  it('isolates modes, operations and revisions and ignores a late receipt for an earlier key', () => {
    const first = commandIntent(['publish', 'draft', 'r1'])
    const retry = commandIntent(['publish', 'draft', 'r1'])
    expect(retry.key).toBe(first.key)
    expect(commandIntent(['publish', 'draft', 'r2']).key).not.toBe(first.key)
    expect(commandIntent(['rollback', 'draft', 'r1']).key).not.toBe(first.key)
    vi.mocked(isOperateMockMode).mockReturnValueOnce(true)
    expect(commandIntent(['publish', 'draft', 'r1']).key).not.toBe(first.key)
    retry.release()
    const later = commandIntent(['publish', 'draft', 'r1'])
    expect(later.key).not.toBe(first.key)
    first.release()
    expect(commandIntent(['publish', 'draft', 'r1']).key).toBe(later.key)
  })

  it('promotes a preview key and protects unanswered writes from preview eviction', () => {
    const preview = publicationPreviewIntent('invoice', 'r1')
    const submitted = commandIntent(['publish', 'invoice', 'r1'])
    const deploy = commandIntent(['deploy', 'invoice', '1'])
    expect(submitted.key).toBe(preview.idempotencyKey)

    const oldest = publicationPreviewIntent('quote', 'r0')
    for (let i = 1; i <= 128; i++) publicationPreviewIntent('quote', 'r' + i)
    expect(publicationPreviewIntent('quote', 'r0')).not.toEqual(oldest)
    expect(publicationPreviewIntent('invoice', 'r1')).toEqual(preview)
    expect(commandIntent(['publish', 'invoice', 'r1']).key).toBe(submitted.key)
    expect(commandIntent(['deploy', 'invoice', '1']).key).toBe(deploy.key)

    submitted.release()
    expect(publicationPreviewIntent('invoice', 'r1')).not.toEqual(preview)
    deploy.release()
  })

  it('keeps the rollback key until a receipt arrives', async () => {
    const send = vi.fn().mockRejectedValueOnce(new Error('lost')).mockResolvedValue('ok')
    await expect(withCommandIntent(['rollback', 'deployment', '1'], send)).rejects.toThrow('lost')
    await withCommandIntent(['rollback', 'deployment', '1'], send)
    await withCommandIntent(['rollback', 'deployment', '1'], send)
    const [failed, retry, fresh] = send.mock.calls
    expect(retry).toEqual(failed)
    expect(fresh).not.toEqual(retry)
  })

  it('never infers a commitment from transport failures or unrecognized response fields', () => {
    expect(commitOutcome(new Error('connection closed'))).toBe('UNKNOWN')
    expect(
      commitOutcome({
        isAxiosError: true,
        response: {
          status: 503,
          data: { detail: 'unavailable', title: 'Error', commitOutcome: 'yes' },
        },
      })
    ).toBe('UNKNOWN')
  })
})
