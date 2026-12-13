import { beforeEach, describe, expect, it, vi } from 'vitest'

const mockIsOperateMockMode = vi.fn(() => true)

vi.mock('@/shared/config/buildConfig', () => ({
  isStandaloneMode: () => false,
  isOperateMockMode: () => mockIsOperateMockMode(),
}))

describe('mock createDeployment persistence', () => {
  beforeEach(() => {
    vi.resetModules()
    mockIsOperateMockMode.mockReturnValue(true)
  })

  it('newly created mock deployment must appear in subsequent listDeployments', async () => {
    const { createDeployment, listDeployments } = await import('../deployments')

    const before = await listDeployments()
    const created = await createDeployment({
      processCode: 'order-approval-bpmn',
      version: 'v-test-persistence',
      alias: 'dev',
      strategy: 'all_at_once',
      expectedRouteRevision: '0',
      idempotencyKey: 'idem-test-1',
    })

    const after = await listDeployments()
    expect(after.deployments.some((d) => d.id === created.id)).toBe(true)
    expect(after.deployments.length).toBe(before.deployments.length + 1)
  })
})
