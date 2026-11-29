import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'

import { apiHeaders, browserUrl, serverUrl } from './support/integrationRuntime'
import { markerProcessXml } from './support/markerProcess'
import { expectJson, postJson } from './support/workbenchApi'

type Draft = { code: string; revision: string; xml: string }
type Version = { version: string }

async function chooseOption(page: Page, value: string) {
  const option = page
    .locator('.ant-select-dropdown:visible .ant-select-item-option-content')
    .filter({ hasText: value })
  await expect(option).toHaveText(value)
  await option.click()
}

test('draft recreation rejects stale mutations and preserves publication retry identity', async ({
  request,
}) => {
  const code = `snapshot.aba.${crypto.randomUUID()}`
  const original = await postJson<Draft>(request, '/api/processes', {
    code,
    name: code,
    type: 'TBBPM',
    xml: markerProcessXml(code, 'original'),
    tags: [],
  })
  expect(original.revision).toMatch(/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/)
  const key = crypto.randomUUID()
  const publication = { expectedRevision: original.revision, changelog: 'Original' }
  const published = await postJson<Version>(
    request,
    `/api/processes/${code}/publish`,
    publication,
    { 'Idempotency-Key': key }
  )
  const deleted = await request.delete(`${serverUrl}/api/processes/${code}`, {
    headers: apiHeaders(),
    params: { expectedRevision: original.revision },
  })
  expect(deleted.status()).toBe(204)
  const replacement = await postJson<Draft>(request, '/api/processes', {
    code,
    name: code,
    type: 'TBBPM',
    xml: markerProcessXml(code, 'replacement'),
    tags: [],
  })
  expect(replacement.revision).not.toBe(original.revision)
  const staleUpdate = await request.put(`${serverUrl}/api/processes/${code}`, {
    headers: apiHeaders(),
    data: { name: code, xml: original.xml, tags: [], expectedRevision: original.revision },
  })
  expect(staleUpdate.status()).toBe(409)
  const staleDelete = await request.delete(`${serverUrl}/api/processes/${code}`, {
    headers: apiHeaders(),
    params: { expectedRevision: original.revision },
  })
  expect(staleDelete.status()).toBe(409)
  const stalePublish = await request.post(`${serverUrl}/api/processes/${code}/publish`, {
    headers: { ...apiHeaders(), 'Idempotency-Key': crypto.randomUUID() },
    data: publication,
  })
  expect(stalePublish.status()).toBe(409)
  const replay = await postJson<Version>(request, `/api/processes/${code}/publish`, publication, {
    'Idempotency-Key': key,
  })
  expect(replay.version).toBe(published.version)
  const wrongGeneration = await request.post(`${serverUrl}/api/processes/${code}/publish`, {
    headers: { ...apiHeaders(), 'Idempotency-Key': key },
    data: { ...publication, expectedRevision: replacement.revision },
  })
  expect(wrongGeneration.status()).toBe(409)
  const retained = await expectJson<Draft>(
    await request.get(`${serverUrl}/api/processes/${code}`, { headers: apiHeaders() })
  )
  expect(retained).toMatchObject({ revision: replacement.revision, xml: replacement.xml })
})

test('a published version remains discoverable and deployable in the browser after draft deletion', async ({
  page,
  request,
}) => {
  test.skip(!browserUrl, 'COMPILEFLOW_E2E_BROWSER_URL is required for browser integration')
  test.setTimeout(90_000)
  const code = `snapshot.catalog.${crypto.randomUUID()}`
  const draft = await postJson<Draft>(request, '/api/processes', {
    code,
    name: 'Draft will be deleted',
    type: 'TBBPM',
    xml: markerProcessXml(code, 'retained'),
    tags: [],
  })
  const version = await postJson<Version>(
    request,
    `/api/processes/${code}/publish`,
    { expectedRevision: draft.revision },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  expect(
    (
      await request.delete(`${serverUrl}/api/processes/${code}`, {
        headers: apiHeaders(),
        params: { expectedRevision: draft.revision },
      })
    ).status()
  ).toBe(204)
  const directory = await expectJson<{ codes: string[] }>(
    await request.get(`${serverUrl}/api/published-processes`, {
      headers: apiHeaders(),
      params: { codePrefix: code, limit: 1 },
    })
  )
  expect(directory.codes).toEqual([code])
  const versionsLoaded = page.waitForResponse(
    (response) => new URL(response.url()).pathname === `/api/processes/${code}/versions`
  )
  await page.goto(`${browserUrl}/operate/deploy-wizard?processCode=${encodeURIComponent(code)}`)
  expect((await versionsLoaded).ok()).toBeTruthy()
  await page.getByRole('combobox', { name: /版本/ }).click()
  await chooseOption(page, version.version)
  await page.getByRole('button', { name: '下一步' }).click()
  await page.getByLabel('别名').click()
  await chooseOption(page, '生产（PRODUCTION）')
  await page.getByRole('button', { name: '下一步' }).click()
  const deploymentResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === '/api/deployments'
  )
  await page
    .locator('main')
    .getByRole('button', { name: /^(rocket\s*)?(立即部署|部署|Deploy now|Deploy)$/i })
    .click()
  const deployed = await expectJson<{ status: string; version: string }>(await deploymentResponse)
  expect(deployed).toMatchObject({ status: 'completed', version: version.version })
  const result = await postJson<{ success: boolean; result: { version_marker: string } }>(
    request,
    `/api/processes/${code}/execute`,
    {
      invocationId: `snapshot.execute.${crypto.randomUUID()}`,
      params: {},
      routing: { alias: 'production' },
    }
  )
  expect(result).toMatchObject({ success: true, result: { version_marker: 'retained' } })
})
