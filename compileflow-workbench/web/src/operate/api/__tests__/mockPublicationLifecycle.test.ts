import { describe, expect, it, vi } from 'vitest'

import {
  createMockProcess,
  deleteMockProcess,
  getMockDeploymentRoute,
  getMockPublishedProcess,
  listMockDeploymentRoutes,
  listMockProcesses,
  listMockProcessVersions,
  publishMockProcess,
  updateMockProcess,
} from '@/shared/api/mockProcessData'
import { importProcessXml } from '@/shared/api/processes'
import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import { TBBPM_STARTER_XML } from '@/shared/processes/tbbpmTemplates'

import {
  createDeployment,
  evaluateCanaryHealth,
  getDeployment,
  listDeploymentEvents,
  listDeployments,
  promoteCanary,
  retireDeploymentAlias,
  rollbackDeployment,
  updateCanaryWeightBps,
} from '../deployments'

vi.mock('@/shared/config/buildConfig', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/shared/config/buildConfig')>()),
  isStandaloneMode: () => true,
  isOperateMockMode: () => true,
}))
vi.mock('@/shared/api/client', () => ({ default: {} }))

describe('offline process releases', () => {
  it('rejects invalid execution codes before creating, importing or publishing a draft', async () => {
    const code = 'bad/code'
    const xml = '<bpm code="bad/code" name="Invalid"/>'
    const file = new File([xml], 'bad.xml', { type: 'application/xml' })
    Object.defineProperty(file, 'arrayBuffer', {
      value: async () => new TextEncoder().encode(xml).buffer,
    })
    await expect(importProcessXml(file)).rejects.toThrow('processCode is invalid')
    expect(() => createMockProcess({ code, name: 'Invalid', xml, type: 'TBBPM' })).toThrow(
      'processCode is invalid'
    )
    expect(() => publishMockProcess(code, 'invalid', 'intent')).toThrow('processCode is invalid')
    expect(listMockProcesses({ keyword: code }).total).toBe(0)
    expect(listMockProcessVersions(code).data).toEqual([])
  })

  it('opens every seeded release in the designer and resolves both sides of each rollout', async () => {
    for (const { code } of listMockProcesses({ pageSize: 100 }).data) {
      for (const { version } of listMockProcessVersions(code).data) {
        const release = getMockPublishedProcess(code, version)
        const parsed =
          release.type === 'BPMN' ? parseBpmnXml(release.xml) : parseTbbpmXml(release.xml)
        expect(parsed.success, code + '@' + version + ' ' + parsed.error?.message).toBe(true)
        expect(parsed.data?.code).toBe(code)
        expect(parsed.data?.nodes.length).toBeGreaterThan(2)
      }
    }
    for (const rollout of (await listDeployments()).deployments) {
      for (const version of [rollout.version, rollout.baselineVersion]) {
        if (version) expect(getMockPublishedProcess(rollout.processCode, version).xml).toBeTruthy()
      }
      expect((await listDeploymentEvents(rollout.id)).data.length).toBeGreaterThan(0)
    }
  })

  it('retains exact XML through edits and draft deletion, then promotes, rolls back and restores a retired alias', async () => {
    const code = 'sample'
    const alias = 'production'
    const draft = createMockProcess({
      code,
      name: 'sample',
      type: 'TBBPM',
      xml: TBBPM_STARTER_XML,
      tags: ['v1'],
    })
    const v1 = publishMockProcess(code, draft.revision, 'publish-1')
    const edited = updateMockProcess(code, {
      expectedRevision: draft.revision,
      name: 'Second',
      xml: draft.xml.replace('TBBPM Starter', 'Second'),
      tags: ['v2'],
    })
    const v2 = publishMockProcess(code, edited.revision, 'publish-2')
    deleteMockProcess(code, edited.revision)
    const first = getMockPublishedProcess(code, v1.version)
    first.tags.push('mutation')
    expect(getMockPublishedProcess(code, v1.version)).toEqual(draft)
    expect(getMockPublishedProcess(code, v2.version)).toEqual(edited)
    expect(() => getMockPublishedProcess(code, 'missing')).toThrow()
    const request = { processCode: code, alias }
    await expect(
      createDeployment({
        ...request,
        version: 'missing',
        expectedRouteRevision: '0',
        idempotencyKey: 'missing',
      })
    ).rejects.toThrow('Published process not found')
    expect(getMockDeploymentRoute(code, alias)).toBeUndefined()
    const baseline = await createDeployment({
      ...request,
      version: v1.version,
      expectedRouteRevision: '0',
      idempotencyKey: 'deploy',
    })
    const canary = await createDeployment({
      ...request,
      version: v2.version,
      strategy: 'canary',
      canaryWeightBps: 1000,
      expectedRouteRevision: baseline.routeRevision,
      idempotencyKey: 'canary',
    })
    expect((await evaluateCanaryHealth(canary.id)).decision).toBe('insufficient_data')
    const original = await getDeployment(canary.id)
    const weighted = await updateCanaryWeightBps(canary.id, 3000, canary.revision)
    expect(original.canaryWeightBps).toBe(1000)
    expect(getMockDeploymentRoute(code, alias)).toMatchObject({
      stableVersion: v1.version,
      candidateVersion: v2.version,
      candidateWeightBps: 3000,
    })
    const promoted = await promoteCanary(canary.id, weighted.revision)
    expect(getMockDeploymentRoute(code, alias)?.stableVersion).toEqual(v2.version)
    expect((await listDeploymentEvents(canary.id)).data.map((item) => item.type)).toEqual([
      'CANARY_STARTED',
      'CANARY_WEIGHT_UPDATED',
      'PROMOTED',
    ])
    const rollback = await rollbackDeployment(canary.id, promoted.routeRevision, 'rollback')
    expect(getMockDeploymentRoute(code, alias)?.stableVersion).toEqual(v1.version)
    const retired = await retireDeploymentAlias(code, alias, rollback.routeRevision, 'retire')
    expect(listMockDeploymentRoutes().find((item) => item.processCode === code)).toBeUndefined()
    expect(getMockDeploymentRoute(code, alias)?.revision).toBe(retired.routeRevision)
    await rollbackDeployment(retired.id, retired.routeRevision, 'restore')
    expect(getMockDeploymentRoute(code, alias)?.stableVersion).toBe(v1.version)
  })

  it('uses logged canary samples throughout a rollout instead of inflating samples to meet thresholds', async () => {
    const id = 'deploy-002'
    const health = await evaluateCanaryHealth(id)
    expect(health.decision).toBe('healthy')
    expect(health.canary.samples).toBeGreaterThanOrEqual(20)
    expect(
      (await evaluateCanaryHealth(id, { minCanarySamples: health.canary.samples + 1 })).decision
    ).toBe('insufficient_data')
    expect((await evaluateCanaryHealth(id, { maxCanaryP95Ms: 1 })).decision).toBe('unhealthy')
    await updateCanaryWeightBps(id, 3000, health.deployment.revision)
    expect((await evaluateCanaryHealth(id)).canary).toEqual(health.canary)
  })
})
