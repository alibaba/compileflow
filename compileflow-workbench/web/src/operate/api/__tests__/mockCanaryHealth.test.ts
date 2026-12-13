import { beforeEach, expect, it, vi } from 'vitest'

vi.mock('@/shared/config/buildConfig', () => ({
  isStandaloneMode: () => false,
  isOperateMockMode: () => true,
}))

beforeEach(() => vi.resetModules())

it('keeps evaluated canary evidence immutable when the mock deployment changes', async () => {
  const api = await import('../deployments')
  const baseline = await api.createDeployment({
    processCode: 'review.health-snapshot',
    alias: 'PROD',
    version: 'v1',
    expectedRouteRevision: '0',
    idempotencyKey: 'baseline-health-snapshot',
    strategy: 'all_at_once',
  })
  const canary = await api.createDeployment({
    processCode: baseline.processCode,
    alias: baseline.alias,
    version: 'v2',
    expectedRouteRevision: baseline.routeRevision,
    idempotencyKey: 'canary-health-snapshot',
    strategy: 'canary',
    canaryWeightBps: 1_000,
  })
  const evidence = await api.evaluateCanaryHealth(canary.id)
  const evaluatedDeployment = { ...evidence.deployment }

  const adjusted = await api.updateCanaryWeightBps(canary.id, 5_000, canary.revision)
  expect(adjusted.revision).not.toBe(evaluatedDeployment.revision)
  expect(adjusted.routeRevision).not.toBe(evaluatedDeployment.routeRevision)
  expect(adjusted.canaryWeightBps).toBe(5_000)
  expect(evidence.deployment).toEqual(evaluatedDeployment)

  const promoted = await api.promoteCanary(adjusted.id, adjusted.revision)
  expect(promoted.status).toBe('completed')
  expect(evidence.deployment).toEqual(evaluatedDeployment)
  expect(evidence.deployment.status).toBe('in_progress')
})
