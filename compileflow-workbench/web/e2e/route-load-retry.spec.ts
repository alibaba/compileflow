import { expect, test } from '@playwright/test'

test('a failed route import can be retried without reloading the document', async ({ page }) => {
  let documents = 0
  let attempts = 0
  let offline = true
  page.on('request', (request) => {
    if (request.resourceType() === 'document') documents++
  })
  await page.route(
    /\/(?:src\/settings\/pages\/Settings\.tsx|assets\/js\/Settings-[\w-]+\.js)(?:\?.*)?$/,
    async (route) => {
      attempts++
      if (offline) await route.abort('internetdisconnected')
      else await route.continue()
    }
  )
  await page.goto('/settings?source=retry')
  const retry = page.getByRole('button', { name: /重试|Try again/ })
  await expect(retry).toBeVisible({ timeout: 15_000 })
  const failedRequests = attempts
  expect(failedRequests).toBeGreaterThan(0)
  offline = false
  await retry.click()
  await expect(page.getByRole('heading', { name: /Settings|设置/ }).first()).toBeVisible({
    timeout: 10_000,
  })
  await expect(page).toHaveURL(/\/settings\?source=retry$/)
  expect(attempts).toBe(failedRequests + 1)
  expect(documents).toBe(1)
})
