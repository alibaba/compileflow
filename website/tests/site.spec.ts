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
