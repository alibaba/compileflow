import { expect, test } from '@playwright/test'

import type { components } from '../../src/shared/contracts/generated/workbenchServerOpenApi'

import { apiHeaders, browserUrl, serverUrl } from './support/integrationRuntime'
import { expectJson } from './support/workbenchApi'

test('bundled product home uses the server catalog and opens the selected real workflow', async ({
  page,
  request,
}) => {
  test.skip(!browserUrl, 'COMPILEFLOW_E2E_BROWSER_URL is required for browser integration')
  test.setTimeout(60_000)
  await page.setViewportSize({ width: 1440, height: 900 })
  const errors: string[] = []
  const credentials: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  page.on('request', (req) => {
    const path = new URL(req.url()).pathname
    if (path.startsWith('/api/') && req.headers()['x-api-key']) credentials.push(path)
  })

  const initial = page.waitForResponse(
    (response) => new URL(response.url()).pathname === '/api/examples/learn.tbbpm.parallel'
  )
  expect((await page.goto(`${browserUrl}/`))?.ok()).toBeTruthy()
  expect((await initial).ok()).toBeTruthy()
  await expect(page.getByRole('heading', { level: 1 })).toContainText('流程随业务而变。')
  const showcase = page.getByTestId('home-showcase')
  await expect(showcase.getByRole('link', { name: '查看示例' })).toHaveAttribute(
    'href',
    '/learn/examples/learn.tbbpm.parallel'
  )
  const preview = showcase.locator('[data-flow-preview="ready"]')
  await expect(preview.locator('[data-element-id]')).toHaveCount(6)

  const selectedId = 'learn.bpmn.branch-selection'
  const selected = await expectJson<components['schemas']['ExampleResponse']>(
    await request.get(`${serverUrl}/api/examples/${selectedId}`, { headers: apiHeaders() })
  )
  const response = page.waitForResponse(
    (result) => new URL(result.url()).pathname === `/api/examples/${selectedId}`
  )
  await showcase.getByRole('button', { name: 'BPMN', exact: true }).click()
  expect((await response).ok()).toBeTruthy()
  const inspect = showcase.getByRole('link', { name: '查看示例' })
  await expect(inspect).toHaveAttribute('href', `/learn/examples/${selectedId}`)
  await expect(preview.locator('[data-element-id]')).toHaveCount(3)
  await showcase.getByRole('button', { name: 'XML 源码', exact: true }).click()
  await expect.poll(() => showcase.locator('pre code').textContent()).toBe(selected.code)
  const learnResponses = ['/api/examples', `/api/examples/${selectedId}`].map((path) =>
    page.waitForResponse(
      (result) => result.url() === `${browserUrl}${path}` && result.request().method() === 'GET'
    )
  )
  await inspect.click()
  await expect(page).toHaveURL(`${browserUrl}/learn/examples/${selectedId}`)
  for (const learnResponse of await Promise.all(learnResponses)) {
    expect(learnResponse.ok()).toBeTruthy()
    expect(await learnResponse.finished()).toBeNull()
  }
  const actions = page.getByRole('region', { name: '快捷操作', exact: true })
  const openDesigner = actions.getByRole('button', { name: /在设计器中打开$/ })
  await expect(openDesigner).toBeEnabled()
  // A direct reload must be served by the bundled application's SPA routing.
  expect((await page.reload())?.ok()).toBeTruthy()
  await expect(openDesigner).toBeEnabled()
  await openDesigner.click()
  await expect(page).toHaveURL(/\/build\/designer\?/)
  await expect(page.locator('.x6-node')).toHaveCount(3)
  await expect(page.locator('.x6-edge')).toHaveCount(3)
  expect(credentials).toEqual([])
  expect(errors).toEqual([])
})
