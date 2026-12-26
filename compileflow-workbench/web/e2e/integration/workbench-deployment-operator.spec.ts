import { expect, test } from '@playwright/test'

import type { components } from '../../src/shared/contracts/generated/workbenchServerOpenApi'

import { apiHeaders, browserUrl, serverUrl } from './support/integrationRuntime'
import { markerProcessXml } from './support/markerProcess'
import { expectJson, postJson } from './support/workbenchApi'

type Schemas = components['schemas']
type Deployment = Schemas['DeploymentResponse']

test('real browser changes canary weight, aborts, retires and reactivates the same Alias', async ({
  page,
  request,
}) => {
  test.setTimeout(150_000)
  page.setDefaultTimeout(15_000)
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
  const code = `workbench.release.operator.${crypto.randomUUID()}`
  const alias = 'acceptance'
  let draft = await postJson<Schemas['ProcessDefinitionResponse']>(request, '/api/processes', {
    code,
    name: 'Release operator acceptance',
    type: 'TBBPM',
    xml: markerProcessXml(code, 'baseline'),
    tags: ['integration'],
  })
  const baseline = await postJson<Schemas['ProcessVersionResponse']>(
    request,
    `/api/processes/${code}/publish`,
    { expectedRevision: draft.revision },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  const initial = await postJson<Deployment>(
    request,
    '/api/deployments',
    {
      processCode: code,
      alias,
      version: baseline.version,
      strategy: 'all_at_once',
      expectedRouteRevision: '0',
    },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  expect(initial.status).toBe('completed')
  draft = await expectJson<Schemas['ProcessDefinitionResponse']>(
    await request.put(`${serverUrl}/api/processes/${code}`, {
      headers: apiHeaders(),
      data: {
        name: 'Release operator acceptance',
        xml: markerProcessXml(code, 'candidate'),
        tags: ['integration'],
        expectedRevision: draft.revision,
      },
    })
  )
  const candidate = await postJson<Schemas['ProcessVersionResponse']>(
    request,
    `/api/processes/${code}/publish`,
    { expectedRevision: draft.revision },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  const canary = await postJson<Deployment>(
    request,
    '/api/deployments',
    {
      processCode: code,
      alias,
      version: candidate.version,
      strategy: 'canary',
      canaryWeightBps: 1000,
      expectedRouteRevision: initial.routeRevision,
    },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  expect(canary.status).toBe('in_progress')
  await test.info().attach('deployment-identity', {
    body: JSON.stringify({
      processCode: code,
      alias,
      baselineVersion: baseline.version,
      candidateVersion: candidate.version,
      initialDeploymentId: initial.id,
      canaryDeploymentId: canary.id,
    }),
    contentType: 'application/json',
  })
  const readRoute = async () =>
    expectJson<Schemas['DeploymentRouteResponse']>(
      await request.get(
        `${serverUrl}/api/deployment-routes?${new URLSearchParams({ processCode: code, alias })}`,
        { headers: apiHeaders() }
      )
    )
  await page.goto(`${browserUrl}/operate/deployments/${canary.id}`)
  const slider = page.getByRole('slider', { name: 'Canary traffic weight', exact: true })
  await slider.focus()
  await slider.press('End')
  await expect(slider).toHaveAttribute('aria-valuenow', '9999')
  const adjustmentResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'PUT' &&
      new URL(response.url()).pathname === `/api/deployments/${canary.id}/canary`
  )
  await page.getByRole('button', { name: 'Adjust weight', exact: true }).click()
  const receivedAdjustment = await adjustmentResponse
  expect(receivedAdjustment.request().postDataJSON()).toEqual({
    weightBps: 9999,
    expectedRevision: canary.revision,
  })
  const adjusted = await expectJson<Deployment>(receivedAdjustment)
  expect(adjusted.canaryWeightBps).toBe(9999)
  expect(await readRoute()).toMatchObject({
    stableVersion: baseline.version,
    candidateVersion: candidate.version,
    candidateWeightBps: 9999,
    revision: adjusted.routeRevision,
  })

  await page.getByRole('button', { name: 'Abort canary', exact: true }).click()
  const abort = page.getByRole('dialog', { name: 'Abort canary', exact: true })
  const abortResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === `/api/deployments/${canary.id}/abort`
  )
  await abort.getByRole('button', { name: 'Abort canary', exact: true }).click()
  const receivedAbort = await abortResponse
  expect(receivedAbort.request().postDataJSON()).toMatchObject({
    expectedRevision: adjusted.revision,
  })
  const aborted = await expectJson<Deployment>(receivedAbort)
  expect(aborted.status).toBe('aborted')
  await expect(abort).toBeHidden()
  const afterAbort = await readRoute()
  expect(afterAbort).toMatchObject({
    stableVersion: baseline.version,
    revision: aborted.routeRevision,
  })
  expect(afterAbort.candidateVersion ?? null).toBeNull()
  await page.screenshot({ path: test.info().outputPath('canary-aborted.png'), fullPage: true })

  await page.getByRole('button', { name: 'Retire Alias', exact: true }).click()
  const retirement = page.getByRole('dialog', { name: 'Retire this Alias?', exact: true })
  const retirementResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === '/api/deployments/retire'
  )
  await retirement.getByRole('button', { name: 'Retire Alias', exact: true }).click()
  const receivedRetirement = await retirementResponse
  expect(receivedRetirement.request().postDataJSON()).toMatchObject({
    processCode: code,
    alias,
    expectedRouteRevision: afterAbort.revision,
  })
  expect(receivedRetirement.request().headers()['idempotency-key']).toBeTruthy()
  const retired = await expectJson<Deployment>(receivedRetirement)
  expect(retired).toMatchObject({
    operation: 'retire',
    status: 'completed',
    baselineVersion: baseline.version,
  })
  expect(retired.version ?? null).toBeNull()
  await expect(page).toHaveURL(new RegExp(`/operate/deployments/${retired.id}$`))
  const retiredRoute = await readRoute()
  expect(retiredRoute.revision).toBe(retired.routeRevision)
  expect(BigInt(retiredRoute.revision)).toBeGreaterThan(0n)
  expect(retiredRoute.stableVersion ?? null).toBeNull()
  expect(retiredRoute.candidateVersion ?? null).toBeNull()
  const retainedVersion = await postJson<Schemas['ProcessExecutionResponse']>(
    request,
    `/api/processes/${code}/execute`,
    {
      invocationId: `retired-exact-${crypto.randomUUID()}`,
      params: {},
      routing: { version: baseline.version },
    }
  )
  expect(retainedVersion).toMatchObject({ success: true, result: { version_marker: 'baseline' } })
  await page.screenshot({ path: test.info().outputPath('alias-retired.png'), fullPage: true })

  await page.goto(`${browserUrl}/operate/deploy-wizard?processCode=${encodeURIComponent(code)}`)
  await page.getByRole('combobox', { name: /Version$/ }).click()
  await page
    .locator('.ant-select-dropdown:visible .ant-select-item-option-content')
    .getByText(candidate.version, { exact: true })
    .click()
  await page.getByRole('button', { name: 'Next', exact: true }).click()
  await page.getByRole('combobox', { name: /Alias$/ }).fill(alias)
  await page.getByRole('button', { name: 'Next', exact: true }).click()
  await expect(page.getByRole('main')).toContainText('Retired')
  const reactivationResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === '/api/deployments'
  )
  await page
    .getByRole('main')
    .getByRole('button', { name: /^(rocket\s*)?(Deploy now|Deploy)$/i })
    .click()
  const receivedReactivation = await reactivationResponse
  expect(receivedReactivation.request().postDataJSON()).toMatchObject({
    processCode: code,
    alias,
    version: candidate.version,
    strategy: 'all_at_once',
    expectedRouteRevision: retiredRoute.revision,
  })
  const reactivated = await expectJson<Deployment>(receivedReactivation)
  expect(reactivated.status).toBe('completed')
  await test.info().attach('alias-reactivation', {
    body: JSON.stringify({
      processCode: code,
      alias,
      retirementDeploymentId: retired.id,
      reactivatedDeploymentId: reactivated.id,
      retiredRouteRevision: retiredRoute.revision,
      activeRouteRevision: reactivated.routeRevision,
    }),
    contentType: 'application/json',
  })
  expect(await readRoute()).toMatchObject({
    stableVersion: candidate.version,
    revision: reactivated.routeRevision,
  })
  const execution = await postJson<Schemas['ProcessExecutionResponse']>(
    request,
    `/api/processes/${code}/execute`,
    {
      invocationId: `reactivated-${crypto.randomUUID()}`,
      params: {},
      routing: { alias },
    }
  )
  expect(execution).toMatchObject({
    success: true,
    result: { version_marker: 'candidate' },
    routing: { effectiveVersion: candidate.version, routeRevision: reactivated.routeRevision },
  })
  await page.screenshot({ path: test.info().outputPath('alias-reactivated.png'), fullPage: true })
})
