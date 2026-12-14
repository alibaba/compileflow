import { expect, test } from '@playwright/test'

test('website, localized documentation, and standalone Workbench share the same static origin', async ({ page }) => {
  const errors: string[] = []
  const apiRequests: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  page.on('request', (request) => {
    if (/\/(?:api|health)(?:\/|$)/.test(new URL(request.url()).pathname)) {
      apiRequests.push(request.url())
    }
  })
  await page.goto('/')
  await expect(page.locator('h1')).toBeVisible()
  await page.goto('/zh/')
  await expect(page.locator('html')).toHaveAttribute('lang', /zh/)
  await expect(page.locator('h1')).toHaveText('流程随业务而变')
  await expect(page.getByRole('link', { name: /^运维沙盒/ })).toHaveAttribute('href', '/workbench/#/operate')
  await page.goto('/docs/quick-start/')
  await expect(page.locator('h1')).toBeVisible()
  await page.goto('/zh/docs/quick-start/')
  await expect(page.locator('h1')).toBeVisible()
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'zh'))
  await page.goto('/workbench/#/learn/examples')
  await expect(page.getByRole('heading', { name: '示例库' })).toBeVisible()
  await page.reload()
  await expect(page.getByRole('heading', { name: '示例库' })).toBeVisible()
  expect(apiRequests).toEqual([])
  expect(errors).toEqual([])
})

test('mobile homepage has no horizontal viewport overflow', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  for (const path of ['/', '/zh/']) {
    await page.goto(path)
    await expect(page.locator('h1')).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(391)
  }
})

test('search returns results in the active documentation language', async ({ page }) => {
  for (const { path, button, query, resultPath } of [
    { path: '/docs/quick-start/', button: 'Search', query: 'durable', resultPath: /^\/docs\// },
    { path: '/zh/docs/quick-start/', button: '\u641c\u7d22', query: '\u6301\u4e45\u5316', resultPath: /^\/zh\/docs\// },
  ]) {
    await page.goto(path)
    await page.getByRole('button', { name: button, exact: true }).click()
    await page.locator('.pagefind-ui__search-input').fill(query)
    await expect(page.locator('.pagefind-ui__result-link').first()).toHaveAttribute('href', resultPath)
  }
})


test('standalone homepage has working assets, honest capabilities and localized documentation', async ({ page }) => {
  const failed: string[] = []
  page.on('response', response => {
    if (response.status() >= 400) failed.push(response.url())
  })
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
  await page.goto('/workbench/')
  await expect(page.getByRole('heading', { name: /Workflows that evolve with your business/ })).toBeVisible()
  await expect(page.getByTestId('home-showcase').locator('[data-element-id]')).toHaveCount(6)
  await expect(page.getByRole('link', { name: 'Start designing' })).toHaveAttribute('href', /#\/build$/)
  await page.getByRole('link', { name: 'Explore operations' }).click()
  await expect(page).toHaveURL(/#\/operate$/)
  await expect(page.getByRole('heading', { name: 'Guided scenarios' })).toBeVisible()
  await expect(page.getByRole('link', { name: 'Durable runs', exact: true })).toBeVisible()
  await page.goBack()
  await page.getByRole('link', { name: 'Explore examples' }).click()
  await expect(page.getByRole('heading', { name: 'Start with a workflow' })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Examples and tools' })).toBeVisible()
  await expect(page.getByRole('main')).not.toContainText(/QLExpress/i)
  await expect(page.getByText('Input / output mapping', { exact: true })).toBeVisible()
  // The homepage previews the real bundled flow, not a decorative product screenshot.
  const preview = page.locator('[data-flow-preview="ready"]')
  await expect(preview).toBeVisible()
  await expect(preview.locator('[data-element-id]')).toHaveCount(3)
  await expect(preview.locator('svg > path[marker-end]')).toHaveCount(2)
  await expect(page.getByRole('button', { name: /Edit greeting flow/ })).toBeVisible()
  await page.getByRole('button', { name: 'App menu' }).click()
  await expect(page.getByRole('link', { name: 'Docs', exact: true })).toHaveAttribute('href', 'https://compileflow.github.io/docs/')
  expect(failed).toEqual([])
})

test('every direct documentation entry identifies the published revision', async ({ page }) => {
  const response = await page.request.get('/release.json')
  const { version, channel } = await response.json()
  for (const path of ['/docs/', '/zh/docs/', '/docs/quick-start/', '/zh/docs/quick-start/']) {
    await page.goto(path)
    await expect(page.locator('.sl-banner')).toContainText(version)
    if (channel === 'preview') await expect(page.locator('.sl-banner')).toContainText(/preview|开发预览/i)
    await expect(page.locator('meta[name="description"]')).toHaveAttribute('content', /.+/)
  }
})


test('Learn documentation links lead to the localized published documentation', async ({ page }) => {
  await page.goto('/workbench/')
  await page.evaluate(() => localStorage.setItem('compileflow:language', 'en'))
  await page.goto('/workbench/#/learn/examples/learn.bpmn.branch-selection')
  await page.reload()
  await page.getByRole('tab', { name: 'Docs' }).click()
  const link = page.getByRole('link', { name: 'BPMN format guide' })
  await expect(link).toHaveAttribute('href', 'https://compileflow.github.io/docs/specifications/process-formats/')
  await page.evaluate(() => localStorage.setItem('compileflow:language', 'zh'))
  await page.reload()
  await page.getByRole('tab', { name: '说明' }).click()
  await expect(page.getByRole('link', { name: 'BPMN 流程格式' })).toHaveAttribute('href', 'https://compileflow.github.io/zh/docs/specifications/process-formats/')
})
