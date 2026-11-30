import { expect, test } from '@playwright/test'

test('static subpath supports learning, editing, reload and server-only route protection', async ({
  page,
}) => {
  const apiRequests: string[] = []
  const errors: string[] = []
  page.on('request', (request) => {
    if (/\/(?:api|health)(?:\/|$)/.test(new URL(request.url()).pathname)) {
      apiRequests.push(request.url())
    }
  })
  page.on('pageerror', (error) => errors.push(error.message))
  await page.goto('/workbench/#/learn/examples')
  await expect(page.getByRole('heading', { name: '示例库' })).toBeVisible()
  const cards = page.locator('main article')
  await expect(cards.first()).toBeVisible()
  expect(await cards.count()).toBeGreaterThan(0)
  await page.goto('/workbench/#/learn/examples/learn.tbbpm.greeting')
  await expect(page.getByRole('tab', { name: '浏览器模拟' })).toBeVisible()
  await page.getByRole('tab', { name: '浏览器模拟' }).click()
  await page
    .getByRole('tabpanel', { name: '浏览器模拟' })
    .getByRole('button', { name: /打开设计器|在设计器中打开/ })
    .click()
  await expect(page.locator('.x6-graph')).toBeVisible()
  await expect(page).toHaveURL(/#\/build\/designer/)
  await page.reload()
  await expect(page.locator('.x6-graph')).toBeVisible()

  await page.goto('/workbench/#/operate/processes')
  await expect(page.getByText('此功能需要 Workbench Server', { exact: true })).toBeVisible()
  await page.goto('/workbench/#/build')
  await expect(page.locator('main')).toBeVisible()
  expect(apiRequests).toEqual([])
  expect(errors).toEqual([])
})
